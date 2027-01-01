package com.androidjarvis.assistant.service

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.os.Build
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import androidx.core.app.NotificationCompat
import com.androidjarvis.assistant.MainActivity
import com.androidjarvis.assistant.R
import com.androidjarvis.assistant.data.JarvisPreferences
import com.androidjarvis.assistant.data.ConversationMemoryStore
import com.androidjarvis.assistant.data.SoulFileStore
import com.androidjarvis.assistant.data.PayalWorkspaceStore
import com.androidjarvis.assistant.data.ForgeChatStore
import com.androidjarvis.assistant.live.LiveVoiceSession
import com.androidjarvis.assistant.tools.ToolDispatcher
import com.androidjarvis.assistant.ui.orb.OrbState
import com.androidjarvis.assistant.wake.WakeWordEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.Executors
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.UUID
import java.util.Locale

data class PendingActionApproval(val id: String, val description: String)

private class ApprovalWaiter(val request: PendingActionApproval) {
    val latch = CountDownLatch(1)
    @Volatile var approved: Boolean = false
}

/**
 * Serializes all microphone transitions so only WakeWordEngine OR LiveVoiceSession owns the mic.
 */
class JarvisController private constructor(context: Context) {

    private val appContext = context.applicationContext
    val prefs = JarvisPreferences(appContext)
    val memoryStore = ConversationMemoryStore(appContext)
    val soulFileStore = SoulFileStore(appContext)
    val workspaceStore = PayalWorkspaceStore(appContext)
    val chatStore = ForgeChatStore(appContext)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val micExecutor = Executors.newSingleThreadExecutor()

    private val wakeWordEngine = WakeWordEngine(appContext)
    private val toolDispatcher = ToolDispatcher(
        context = appContext,
        prefs = prefs,
        onVoiceSwitched = {
            activeSession?.requestVoiceReconnect()
        },
        confirmRiskyAction = { description -> awaitActionApproval(description) }
    )

    private val _orbState = MutableStateFlow(OrbState.STANDBY)
    val orbState: StateFlow<OrbState> = _orbState.asStateFlow()

    private val _audioLevel = MutableStateFlow(0f)
    val audioLevel: StateFlow<Float> = _audioLevel.asStateFlow()

    private val _wakePulseToken = MutableStateFlow(0L)
    val wakePulseToken: StateFlow<Long> = _wakePulseToken.asStateFlow()

    private val _transientError = MutableStateFlow<String?>(null)
    val transientError: StateFlow<String?> = _transientError.asStateFlow()

    private val _phoneTaskRunning = MutableStateFlow(false)
    val phoneTaskRunning: StateFlow<Boolean> = _phoneTaskRunning.asStateFlow()

    private val _pendingActionApproval = MutableStateFlow<PendingActionApproval?>(null)
    val pendingActionApproval: StateFlow<PendingActionApproval?> = _pendingActionApproval.asStateFlow()
    private val approvalLock = Any()
    @Volatile private var approvalWaiter: ApprovalWaiter? = null
    @Volatile private var approvalRecognizer: SpeechRecognizer? = null

    @Volatile
    private var activeSession: LiveVoiceSession? = null
    @Volatile private var liveVisionOwnsSession = false
    private var errorClearJob: Job? = null

    fun syncWakeWordServiceState() {
        val shouldRun = prefs.isWakeWordEnabled() && hasRecordAudioPermission()
        if (shouldRun) {
            val intent = Intent(appContext, JarvisForegroundService::class.java)
            ContextCompat.startForegroundService(appContext, intent)
            ensureWakeListeningIfStandby()
        } else {
            stopWakeWordOnly()
            if (activeSession == null) {
                appContext.stopService(Intent(appContext, JarvisForegroundService::class.java))
            }
        }
    }

    fun ensureWakeListeningIfStandby() {
        micExecutor.execute {
            if (activeSession != null) return@execute
            if (!prefs.isWakeWordEnabled() || !hasRecordAudioPermission()) {
                wakeWordEngine.stopSync()
                return@execute
            }
            if (!wakeWordEngine.isRunning()) {
                wakeWordEngine.start(
                    wakePhrase = prefs.getWakePhrase(),
                    onWakeDetected = { onWakePhraseDetected() },
                    onError = { err -> showTransientError(err) }
                )
            }
        }
    }

    fun stopWakeWordOnly() {
        micExecutor.execute {
            wakeWordEngine.stopSync()
        }
    }

    fun restartWakeWordListener() {
        micExecutor.execute {
            wakeWordEngine.stopSync()
            if (activeSession == null && prefs.isWakeWordEnabled() && hasRecordAudioPermission()) {
                wakeWordEngine.start(
                    wakePhrase = prefs.getWakePhrase(),
                    onWakeDetected = { onWakePhraseDetected() },
                    onError = { err -> showTransientError(err) }
                )
            }
        }
    }

    fun toggleManualSession() {
        micExecutor.execute {
            val running = activeSession
            if (running != null) {
                running.stop()
                return@execute
            }
            if (!hasRecordAudioPermission()) {
                showTransientError("mic permission needed")
                return@execute
            }
            if (prefs.getApiKey().isNullOrBlank()) {
                showTransientError("add your api key in settings")
                return@execute
            }
            wakeWordEngine.stopSync()
            startLiveSessionInternal()
        }
    }

    fun startLiveVisionSession() {
        micExecutor.execute {
            if (!hasRecordAudioPermission()) {
                showTransientError("mic permission needed for live camera")
                return@execute
            }
            if (prefs.getApiKey().isNullOrBlank()) {
                showTransientError("add your api key in settings")
                return@execute
            }
            val alreadyRunning = activeSession != null
            if (!alreadyRunning) {
                wakeWordEngine.stopSync()
                liveVisionOwnsSession = true
                startLiveSessionInternal()
            } else {
                liveVisionOwnsSession = false
            }
            activeSession?.startVideoSharing()
        }
    }

    fun sendLiveVideoFrame(jpegBytes: ByteArray) {
        activeSession?.sendVideoFrame(jpegBytes)
    }

    fun stopLiveVisionSession() {
        micExecutor.execute {
            val shouldStopSession = liveVisionOwnsSession
            liveVisionOwnsSession = false
            activeSession?.stopVideoSharing()
            if (shouldStopSession) {
                activeSession?.stop()
            }
        }
    }

    fun cancelActiveTask() {
        resolveActionApproval(allow = false)
        toolDispatcher.cancel()
        _phoneTaskRunning.value = false
        JarvisForegroundService.updateNotificationState(appContext, taskRunning = false)
    }

    fun stopAll() {
        resolveActionApproval(allow = false)
        micExecutor.execute {
            activeSession?.stop()
            activeSession = null
            liveVisionOwnsSession = false
            wakeWordEngine.stopSync()
            _orbState.value = OrbState.STANDBY
            _audioLevel.value = 0f
            _phoneTaskRunning.value = false
        }
    }

    fun resolveActionApproval(id: String? = null, allow: Boolean) {
        synchronized(approvalLock) {
            val waiter = approvalWaiter ?: return
            if (id != null && waiter.request.id != id) return
            waiter.approved = allow
            waiter.latch.countDown()
        }
    }

    private fun awaitActionApproval(description: String): Boolean {
        val waiter = ApprovalWaiter(PendingActionApproval(UUID.randomUUID().toString(), description))
        synchronized(approvalLock) {
            approvalWaiter = waiter
            _pendingActionApproval.value = waiter.request
        }
        activeSession?.pauseMicForApproval()
        showApprovalNotification(waiter.request)
        scope.launch(Dispatchers.Main.immediate) { startApprovalVoiceRecognition(waiter) }
        return try {
            waiter.latch.await(60, TimeUnit.SECONDS) && waiter.approved
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        } finally {
            scope.launch(Dispatchers.Main.immediate) {
                approvalRecognizer?.let { recognizer ->
                    runCatching { recognizer.cancel() }
                    runCatching { recognizer.destroy() }
                }
                approvalRecognizer = null
                activeSession?.resumeMicAfterApproval()
            }
            synchronized(approvalLock) {
                if (approvalWaiter === waiter) {
                    approvalWaiter = null
                    _pendingActionApproval.value = null
                    notificationManager().cancel(APPROVAL_ID)
                }
            }
        }
    }

    private fun startApprovalVoiceRecognition(waiter: ApprovalWaiter) {
        if (approvalWaiter !== waiter) return
        if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
            showTransientError("voice confirmation unavailable; tap confirm or cancel")
            return
        }
        if (!hasRecordAudioPermission()) {
            showTransientError("microphone permission needed for voice confirmation")
            return
        }
        val recognizer = runCatching { SpeechRecognizer.createSpeechRecognizer(appContext) }.getOrNull()
        if (recognizer == null) {
            showTransientError("could not start voice confirmation; tap confirm or cancel")
            return
        }
        approvalRecognizer = recognizer
        val localeTag = when (prefs.getLanguage()) {
            "Hindi", "Hinglish" -> "hi-IN"
            "English" -> "en-IN"
            else -> Locale.getDefault().toLanguageTag()
        }
        val listenIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, localeTag)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, localeTag)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 4)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
        }
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit

            override fun onResults(results: Bundle?) {
                val phrases = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                val decision = phrases.firstNotNullOfOrNull(::parseVoiceApproval)
                if (decision != null) {
                    resolveActionApproval(waiter.request.id, decision)
                } else {
                    restartApprovalListening(waiter, recognizer, listenIntent)
                }
            }

            override fun onPartialResults(partialResults: Bundle?) = Unit

            override fun onError(error: Int) {
                if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ||
                    error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) {
                    restartApprovalListening(waiter, recognizer, listenIntent)
                } else if (approvalWaiter === waiter) {
                    showTransientError("voice confirmation failed; tap confirm or cancel")
                }
            }
        })
        if (runCatching { recognizer.startListening(listenIntent) }.isFailure) {
            showTransientError("could not listen for confirmation; tap confirm or cancel")
        }
    }

    private fun restartApprovalListening(waiter: ApprovalWaiter, recognizer: SpeechRecognizer, intent: Intent) {
        scope.launch(Dispatchers.Main.immediate) {
            delay(300L)
            if (approvalWaiter === waiter && approvalRecognizer === recognizer) {
                runCatching { recognizer.startListening(intent) }
            }
        }
    }

    private fun parseVoiceApproval(raw: String): Boolean? {
        val phrase = raw.lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}\\s]"), " ")
            .trim().replace(Regex("\\s+"), " ")
        val positive = setOf("yes", "yeah", "yep", "okay", "ok", "confirm", "approved", "haan", "han", "हाँ", "हां", "जी", "ठीक है", "कर दो", "करो")
        val negative = setOf("no", "nope", "cancel", "reject", "nahi", "नहीं", "ना", "मत करो", "रद्द")
        if (phrase in positive || positive.any { phrase.startsWith("$it ") }) return true
        if (phrase in negative || negative.any { phrase.startsWith("$it ") }) return false
        return null
    }

    private fun showApprovalNotification(request: PendingActionApproval) {
        val manager = notificationManager()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && manager.getNotificationChannel(APPROVAL_CHANNEL) == null) {
            manager.createNotificationChannel(
                NotificationChannel(APPROVAL_CHANNEL, "Phone action confirmation", NotificationManager.IMPORTANCE_HIGH)
            )
        }
        fun pendingIntent(allow: Boolean, requestCode: Int): PendingIntent {
            val intent = Intent(appContext, MainActivity::class.java).apply {
                action = if (allow) ACTION_APPROVE else ACTION_REJECT
                putExtra(EXTRA_APPROVAL_ID, request.id)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            return PendingIntent.getActivity(
                appContext, requestCode, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
        val notification = NotificationCompat.Builder(appContext, APPROVAL_CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Forge needs your confirmation")
            .setContentText("Say yes or no, or tap Confirm / Cancel")
            .setStyle(NotificationCompat.BigTextStyle().bigText("${request.description}\n\nSay yes to confirm or no to cancel, or use the buttons."))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .addAction(0, "Confirm", pendingIntent(true, APPROVAL_ID * 2))
            .addAction(0, "Cancel", pendingIntent(false, APPROVAL_ID * 2 + 1))
            .build()
        runCatching { manager.notify(APPROVAL_ID, notification) }
    }

    private fun notificationManager() =
        appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun onWakePhraseDetected() {
        micExecutor.execute {
            wakeWordEngine.stopSync()
            if (prefs.getApiKey().isNullOrBlank()) {
                showTransientError("add your api key in settings")
                if (prefs.isWakeWordEnabled() && hasRecordAudioPermission()) {
                    wakeWordEngine.start(
                        wakePhrase = prefs.getWakePhrase(),
                        onWakeDetected = { onWakePhraseDetected() },
                        onError = { err -> showTransientError(err) }
                    )
                }
                return@execute
            }
            _wakePulseToken.value += 1L
            startLiveSessionInternal(wakePhraseTriggered = true)
        }
    }

    private fun startLiveSessionInternal(wakePhraseTriggered: Boolean = false) {
        if (activeSession != null) return
        val chatSessionId = chatStore.currentSession().id
        val session = LiveVoiceSession(
            context = appContext,
            prefs = prefs,
            memoryStore = memoryStore,
            soulFileStore = soulFileStore,
            workspaceStore = workspaceStore,
            chatStore = chatStore,
            chatSessionId = chatSessionId,
            toolDispatcher = toolDispatcher,
            wakePhraseTriggered = wakePhraseTriggered,
            onStateChanged = { state -> _orbState.value = state },
            onAudioLevel = { level -> _audioLevel.value = level },
            onPhoneTaskRunning = { running ->
                _phoneTaskRunning.value = running
                if (prefs.isWakeWordEnabled()) {
                    JarvisForegroundService.updateNotificationState(appContext, taskRunning = running)
                }
            },
            onError = { err -> showTransientError(err) },
            onSessionFinished = { handleSessionFinished() }
        )
        activeSession = session
        session.start()
    }

    private fun handleSessionFinished() {
        micExecutor.execute {
            activeSession = null
            liveVisionOwnsSession = false
            _orbState.value = OrbState.STANDBY
            _audioLevel.value = 0f
            _phoneTaskRunning.value = false
            if (prefs.isWakeWordEnabled() && hasRecordAudioPermission()) {
                JarvisForegroundService.updateNotificationState(appContext, taskRunning = false)
                wakeWordEngine.start(
                    wakePhrase = prefs.getWakePhrase(),
                    onWakeDetected = { onWakePhraseDetected() },
                    onError = { err -> showTransientError(err) }
                )
            }
        }
    }

    private fun showTransientError(message: String) {
        scope.launch {
            errorClearJob?.cancel()
            _transientError.value = message.lowercase()
            errorClearJob = launch {
                delay(4_500L)
                _transientError.value = null
            }
        }
    }

    private fun hasRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    companion object {
        const val ACTION_APPROVE = "com.androidjarvis.assistant.APPROVE_ACTION"
        const val ACTION_REJECT = "com.androidjarvis.assistant.REJECT_ACTION"
        const val EXTRA_APPROVAL_ID = "approval_id"
        private const val APPROVAL_CHANNEL = "jarvis_action_approval"
        private const val APPROVAL_ID = 1012
        @Volatile
        private var instance: JarvisController? = null

        fun getInstance(context: Context): JarvisController {
            return instance ?: synchronized(this) {
                instance ?: JarvisController(context.applicationContext).also { instance = it }
            }
        }
    }
}
