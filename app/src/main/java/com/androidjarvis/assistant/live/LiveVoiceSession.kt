package com.androidjarvis.assistant.live

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.content.Context
import android.os.SystemClock
import android.util.Base64
import com.google.gson.JsonObject
import com.androidjarvis.assistant.audio.AudioSessionRouter
import com.androidjarvis.assistant.audio.ChimePlayer
import com.androidjarvis.assistant.audio.MicRecorder
import com.androidjarvis.assistant.audio.PcmPlayer
import com.androidjarvis.assistant.data.JarvisPreferences
import com.androidjarvis.assistant.data.ConversationMemoryStore
import com.androidjarvis.assistant.data.SoulFileStore
import com.androidjarvis.assistant.data.PayalWorkspaceStore
import com.androidjarvis.assistant.data.ForgeChatStore
import com.androidjarvis.assistant.tools.ToolDispatcher
import com.androidjarvis.assistant.ui.orb.OrbState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.io.ByteArrayOutputStream

/**
 * Manages one live Gemini voice conversation, audio routing, tool loop, 10s silence timeout,
 * voice-switch reconnection, and up to 2 transient reconnect retries.
 */
class LiveVoiceSession(
    private val context: Context,
    private val prefs: JarvisPreferences,
    private val memoryStore: ConversationMemoryStore,
    private val soulFileStore: SoulFileStore,
    private val workspaceStore: PayalWorkspaceStore,
    private val chatStore: ForgeChatStore,
    private val chatSessionId: String,
    private val toolDispatcher: ToolDispatcher,
    private val wakePhraseTriggered: Boolean = false,
    private val onStateChanged: (OrbState) -> Unit,
    private val onAudioLevel: (Float) -> Unit,
    private val onPhoneTaskRunning: (Boolean) -> Unit,
    private val onError: (String) -> Unit,
    private val onSessionFinished: () -> Unit
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val audioRouter = AudioSessionRouter(context)
    private val micRecorder = MicRecorder()
    private val pcmPlayer = PcmPlayer(
        onLevel = { level ->
            if (currentState == OrbState.SPEAKING) {
                onAudioLevel(level)
            }
        },
        onPlaybackStateChanged = { playing ->
            if (playing) {
                markActivity()
                updateState(OrbState.SPEAKING)
            } else if (currentState == OrbState.SPEAKING && !toolRunning.get()) {
                markActivity()
                updateState(OrbState.LISTENING)
            }
        }
    )

    private val active = AtomicBoolean(false)
    private val toolRunning = AtomicBoolean(false)
    private val pendingVoiceReconnect = AtomicBoolean(false)
    private val micPausedForApproval = AtomicBoolean(false)
    private val videoSharing = AtomicBoolean(false)
    private val wakeAcknowledgementSent = AtomicBoolean(false)

    @Volatile
    private var currentState: OrbState = OrbState.LISTENING
    @Volatile
    private var lastActivityMs: Long = SystemClock.elapsedRealtime()
    @Volatile
    private var reconnectCount = 0
    @Volatile
    private var setupCompleted = false

    private var client: GeminiLiveClient? = null
    private var silenceWatchJob: Job? = null
    @Volatile private var sessionResumptionHandle: String? = null
    @Volatile private var morningGreetingDue = false
    private val transcriptLock = Any()
    private val userTranscript = StringBuilder()
    private val assistantTranscript = StringBuilder()

    fun start() {
        if (!active.compareAndSet(false, true)) return
        val apiKey = prefs.getApiKey()
        if (apiKey.isNullOrBlank()) {
            onError("add your api key in settings")
            stopInternal(notify = true)
            return
        }

        toolDispatcher.resetTaskState()
        morningGreetingDue = prefs.isMorningGreetingDue()
        audioRouter.acquire()
        ChimePlayer.playConnectChime()
        pcmPlayer.start()
        updateState(OrbState.LISTENING)
        markActivity()

        if (!startMicrophone()) {
            stopInternal(notify = true)
            return
        }

        connectSocket(apiKey)
        startSilenceWatchdog()
    }

    private fun startMicrophone(): Boolean = micRecorder.start(
            onChunk = { pcm ->
                if (active.get() && setupCompleted) {
                    client?.sendAudioChunk(pcm)
                }
            },
            onLevel = { level ->
                if (level > SPEECH_ACTIVITY_THRESHOLD) {
                    markActivity()
                }
                if (currentState == OrbState.LISTENING) {
                    onAudioLevel(level)
                }
            },
            onError = { err ->
                onError(err)
                stopInternal(notify = true)
            }
        )

    fun pauseMicForApproval() {
        if (active.get() && micPausedForApproval.compareAndSet(false, true)) micRecorder.stop()
    }

    fun resumeMicAfterApproval() {
        if (active.get() && micPausedForApproval.compareAndSet(true, false) && !startMicrophone()) {
            stopInternal(notify = true)
        }
    }

    fun stop() {
        toolDispatcher.cancel()
        stopInternal(notify = true)
    }

    fun startVideoSharing() {
        videoSharing.set(true)
        markActivity()
    }

    fun stopVideoSharing() {
        videoSharing.set(false)
        markActivity()
    }

    fun sendVideoFrame(jpegBytes: ByteArray) {
        if (!active.get() || !videoSharing.get() || !setupCompleted) return
        client?.sendVideoFrame(jpegBytes)
        markActivity()
    }

    fun requestVoiceReconnect() {
        pendingVoiceReconnect.set(true)
    }

    private fun connectSocket(apiKey: String) {
        if (!active.get()) return
        setupCompleted = false
        val newClient = GeminiLiveClient()
        client = newClient
        val selectedVoice = prefs.getVoice()

        val prompt = PromptBuilder.build(
            userName = prefs.getUserName(),
            language = prefs.getLanguage(),
            soulText = runCatching { soulFileStore.read() }.getOrDefault(""),
            workspaceContext = runCatching { workspaceStore.promptContext(includeMemory = prefs.isMemoryEnabled()) }.getOrDefault(""),
            memoryContext = buildString {
                chatStore.promptContext(chatSessionId).takeIf { it.isNotBlank() }?.let {
                    append("CURRENT SHARED CHAT SESSION\n").append(it)
                }
                if (prefs.isMemoryEnabled()) {
                    memoryStore.promptContext().takeIf { it.isNotBlank() }?.let {
                        if (isNotEmpty()) append("\n\n")
                        append("SAVED MEMORY FROM PAST SESSIONS\n").append(it)
                    }
                }
            },
            answerStyle = prefs.getAnswerStyle(),
            morningGreetingDue = morningGreetingDue,
            voiceName = selectedVoice,
            wakePhraseTriggered = wakePhraseTriggered
        )
        newClient.connect(
            apiKey = apiKey,
            voiceName = selectedVoice,
            systemInstruction = prompt,
            includeTools = true,
            resumeHandle = sessionResumptionHandle,
            listener = object : GeminiLiveClient.Listener {
                override fun onSetupComplete() {
                    if (client !== newClient) return
                    setupCompleted = true
                    reconnectCount = 0
                    markActivity()
                    if (!pcmPlayer.isPlaying() && !toolRunning.get()) {
                        updateState(OrbState.LISTENING)
                    }
                    if (wakePhraseTriggered && wakeAcknowledgementSent.compareAndSet(false, true)) {
                        newClient.sendClientUserText("Hey Forge")
                    }
                }

                override fun onAudioChunk(pcmBytes: ByteArray) {
                    if (client !== newClient) return
                    if (!active.get()) return
                    markMorningGreetingHandled()
                    markActivity()
                    pcmPlayer.enqueue(pcmBytes)
                }

                override fun onInterrupted() {
                    if (client !== newClient) return
                    markActivity()
                    pcmPlayer.interrupt()
                    if (pendingVoiceReconnect.getAndSet(false)) {
                        reconnectQuietly(resumeSession = false)
                        return
                    }
                    if (!toolRunning.get()) {
                        updateState(OrbState.LISTENING)
                    }
                }

                override fun onTurnComplete() {
                    if (client !== newClient) return
                    markActivity()
                    flushTranscripts()
                    if (pendingVoiceReconnect.getAndSet(false)) {
                        scope.launch {
                            pcmPlayer.awaitDrain(6_000L)
                            if (active.get()) reconnectQuietly(resumeSession = false)
                        }
                    }
                }

                override fun onInputTranscription(text: String) {
                    if (client !== newClient) return
                    markActivity()
                    appendTranscript(userTranscript, text)
                }

                override fun onOutputTranscription(text: String) {
                    if (client !== newClient) return
                    if (text.isNotBlank()) markMorningGreetingHandled()
                    appendTranscript(assistantTranscript, text)
                }

                override fun onSessionResumptionHandle(handle: String) {
                    if (client === newClient) sessionResumptionHandle = handle
                }

                override fun onToolCalls(calls: List<GeminiLiveClient.FunctionCallItem>) {
                    if (client !== newClient) return
                    handleToolCalls(calls)
                }

                override fun onGoAway() {
                    if (active.get() && client === newClient) reconnectQuietly()
                }

                override fun onClosed(code: Int, reason: String) {
                    if (!active.get() || client !== newClient) return
                    if (code != 1000 && code != 1001) {
                        val note = if (reason.isNotBlank()) "ws $code ${reason.take(20)}" else "ws $code"
                        if (reconnectCount < MAX_RECONNECTS) {
                            reconnectCount++
                            scope.launch { delay(reconnectDelayMs()); if (active.get()) reconnectQuietly() }
                            return
                        }
                        onError(note.lowercase())
                    }
                    stopInternal(notify = true)
                }

                override fun onFailure(errorSummary: String, isTransient: Boolean) {
                    if (!active.get() || client !== newClient) return
                    if (isTransient && reconnectCount < MAX_RECONNECTS) {
                        reconnectCount++
                        scope.launch {
                            delay(350L)
                            if (active.get()) reconnectQuietly()
                        }
                    } else {
                        onError(errorSummary)
                        stopInternal(notify = true)
                    }
                }
            }
        )
    }

    private fun handleToolCalls(calls: List<GeminiLiveClient.FunctionCallItem>) {
        scope.launch {
            toolRunning.set(true)
            markActivity()
            updateState(OrbState.THINKING)

            val hasPhoneTask = calls.any { toolDispatcher.isPhoneTaskTool(it.name) }
            if (hasPhoneTask) {
                onPhoneTaskRunning(true)
            }

            val responses = ArrayList<Pair<GeminiLiveClient.FunctionCallItem, JsonObject>>(calls.size)
            try {
                for (call in calls) {
                    if (!active.get()) break
                    val result = toolDispatcher.dispatch(call.name, call.args)
                    if (call.name == "linux_desktop_screenshot" && result.has("image_base64")) {
                        val sent = sendDesktopScreenshotToModel(result.get("image_base64").asString)
                        result.remove("image_base64")
                        result.addProperty("screenshot_sent_to_model", sent)
                        if (!sent && videoSharing.get()) {
                            result.addProperty("hint", "Desktop screenshot was not sent because live camera sharing is active. Stop camera sharing before controlling the Linux desktop.")
                        }
                    }
                    responses.add(call to result)
                    markActivity()
                }
            } finally {
                toolRunning.set(false)
                if (hasPhoneTask) {
                    onPhoneTaskRunning(false)
                }
            }

            if (active.get() && responses.isNotEmpty()) {
                client?.sendToolResponses(responses)
                if (!pcmPlayer.isPlaying()) {
                    updateState(OrbState.LISTENING)
                }
            }
        }
    }

    /** Forwards a one-off desktop image to Gemini without changing the camera-sharing lifecycle. */
    private fun sendDesktopScreenshotToModel(encoded: String): Boolean {
        if (!active.get() || !setupCompleted || videoSharing.get()) return false
        return runCatching {
            val raw = Base64.decode(encoded, Base64.DEFAULT)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return false
            val sample = maxOf(1, maxOf(bounds.outWidth, bounds.outHeight) / 1280)
            val bitmap = BitmapFactory.decodeByteArray(raw, 0, raw.size, BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565
            }) ?: return false
            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, 82, out)
            bitmap.recycle()
            val jpeg = out.toByteArray()
            if (jpeg.isEmpty() || jpeg.size > 2_500_000) return false
            client?.sendVideoFrame(jpeg) ?: return false
            true
        }.getOrDefault(false)
    }

    private fun reconnectQuietly(resumeSession: Boolean = true) {
        val apiKey = prefs.getApiKey() ?: return
        if (!resumeSession) sessionResumptionHandle = null
        client?.close(1000, "reconnect")
        client = null
        if (active.get()) {
            connectSocket(apiKey)
        }
    }

    private fun reconnectDelayMs(): Long = (350L shl reconnectCount.coerceIn(0, 3)).coerceAtMost(2_800L)

    private fun startSilenceWatchdog() {
        silenceWatchJob?.cancel()
        silenceWatchJob = scope.launch {
            while (isActive && active.get()) {
                delay(500L)
                val idleMs = SystemClock.elapsedRealtime() - lastActivityMs
                val busy = pcmPlayer.isPlaying() || toolRunning.get()
                if (!busy && idleMs >= SILENCE_TIMEOUT_MS) {
                    stopInternal(notify = true)
                    break
                }
            }
        }
    }

    private fun stopInternal(notify: Boolean) {
        if (!active.getAndSet(false)) return
        flushTranscripts()
        silenceWatchJob?.cancel()
        silenceWatchJob = null
        runCatching { client?.close(1000, "session_end") }
        client = null
        micRecorder.stop()
        pcmPlayer.stop()
        audioRouter.release()
        onPhoneTaskRunning(false)
        onAudioLevel(0f)
        if (notify) {
            onSessionFinished()
        }
    }

    private fun markActivity() {
        lastActivityMs = SystemClock.elapsedRealtime()
    }

    private fun markMorningGreetingHandled() {
        if (!morningGreetingDue) return
        morningGreetingDue = false
        prefs.markMorningGreetingHandled()
    }

    private fun appendTranscript(target: StringBuilder, fragment: String) = synchronized(transcriptLock) {
        val cleaned = fragment.replace(Regex("\\s+"), " ").trim()
        if (cleaned.isBlank()) return@synchronized
        val current = target.toString().trim()
        when {
            current.isBlank() -> target.append(cleaned)
            cleaned.startsWith(current) -> {
                target.clear()
                target.append(cleaned)
            }
            current.endsWith(cleaned) -> Unit
            else -> target.append(" ").append(cleaned)
        }
    }

    private fun flushTranscripts() = synchronized(transcriptLock) {
        val userText = userTranscript.toString().trim()
        val assistantText = assistantTranscript.toString().trim()
        userText.takeIf { it.isNotBlank() }?.let {
            if (prefs.isMemoryEnabled()) memoryStore.add("you", it)
            chatStore.add("user", it, sessionId = chatSessionId)
        }
        assistantText.takeIf { it.isNotBlank() }?.let {
            if (prefs.isMemoryEnabled()) memoryStore.add("assistant", it)
            chatStore.add("model", it, sessionId = chatSessionId)
        }
        if (prefs.isMemoryEnabled()) workspaceStore.appendDailyConversation(userText, assistantText)
        userTranscript.clear()
        assistantTranscript.clear()
    }

    private fun updateState(newState: OrbState) {
        currentState = newState
        onStateChanged(newState)
    }

    companion object {
        private const val SILENCE_TIMEOUT_MS = 10_000L
        private const val SPEECH_ACTIVITY_THRESHOLD = 0.06f
        private const val MAX_RECONNECTS = 2
    }
}
