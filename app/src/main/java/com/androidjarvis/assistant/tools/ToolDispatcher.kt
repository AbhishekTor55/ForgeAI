package com.androidjarvis.assistant.tools

import android.content.Context
import com.google.gson.JsonObject
import com.androidjarvis.assistant.data.JarvisConstants
import com.androidjarvis.assistant.data.JarvisPreferences
import com.androidjarvis.assistant.data.LocalClock
import com.androidjarvis.assistant.data.ConversationMemoryStore
import com.androidjarvis.assistant.data.PayalWorkspaceStore
import java.util.ArrayDeque
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Dispatches all 16 tools with safety guards, 25-step budget, 3-repeat stuck check,
 * 5s timeout, cancel flag, and a 50-entry in-memory audit log (never logging typed text or keys).
 */
class ToolDispatcher(
    context: Context,
    private val prefs: JarvisPreferences,
    private val onVoiceSwitched: (String) -> Unit,
    private val confirmRiskyAction: (String) -> Boolean
) {

    data class AuditEntry(val timestampMs: Long, val tool: String, val ok: Boolean)

    private val appContext = context.applicationContext
    private val screenInspector = ScreenInspector(appContext)
    private val directTools = DirectTools(appContext)
    private val memoryStore = ConversationMemoryStore(appContext)
    private val workspaceStore = PayalWorkspaceStore(appContext)
    private val executor = Executors.newSingleThreadExecutor()

    private val cancelled = AtomicBoolean(false)
    private var stepsUsed = 0
    private var lastActionSignature = ""
    private var repeatCount = 0

    private val auditLog = ArrayDeque<AuditEntry>(MAX_AUDIT_ENTRIES)

    fun resetTaskState() {
        cancelled.set(false)
        stepsUsed = 0
        lastActionSignature = ""
        repeatCount = 0
    }

    fun cancel() {
        cancelled.set(true)
        TermuxCommandRunner.cancelActive(appContext)
        // A desktop command can be in a blocking HTTP call on the tool executor.
        // Send cancellation independently so the remote process receives the stop request.
        prefs.getLinuxDesktopConfig()?.let { config ->
            Thread({ runCatching { LinuxDesktopClient(config).cancelCommand() } }, "forge-linux-cancel").start()
        }
        SshRemoteClient.cancelActive()
    }

    fun isPhoneTaskTool(name: String): Boolean {
        return name in setOf(
            "inspect_screen", "tap", "type_text", "scroll", "press_key", "wait",
            "open_app", "open_url", "call_contact", "linux_desktop_status",
            "linux_desktop_screenshot", "linux_desktop_click", "linux_desktop_type",
            "linux_desktop_key", "linux_desktop_scroll", "linux_desktop_run_command", "ssh_run_command",
            "get_local_time"
        ) || name == "termux_run_command"
    }

    fun dispatch(name: String, args: JsonObject): JsonObject {
        if (cancelled.get()) {
            return recordAndReturn(name, fail("cancelled", "Stopped by user."))
        }

        if (name != "task_done" && stepsUsed >= MAX_STEPS) {
            return recordAndReturn(
                name,
                fail("step_limit", "Reached the 25-step task budget. Tell the user where you stopped.")
            )
        }

        val actionSig = buildRepeatSignature(name, args)
        if (actionSig == lastActionSignature && name != "wait" && name != "inspect_screen") {
            repeatCount++
            if (repeatCount >= 3) {
                return recordAndReturn(
                    name,
                    fail("stuck", "Repeated the same action 3 times. Try something else or ask the user.")
                )
            }
        } else {
            lastActionSignature = actionSig
            repeatCount = 1
        }

        if (name != "task_done") {
            stepsUsed++
        }

        val confirmationDescription = confirmationDescription(name, args)
        if (name == "linux_desktop_run_command" && args.str("expected_effect").isBlank()) {
            return recordAndReturn(name, fail("missing_expected_effect", "Describe the expected effect before asking for command approval."))
        }
        if (name == "ssh_run_command") {
            if (args.str("expected_effect").isBlank()) {
                return recordAndReturn(name, fail("missing_expected_effect", "Describe the expected effect before asking for command approval."))
            }
            if (prefs.getSshConfig() == null) {
                return recordAndReturn(name, fail("ssh_not_paired", "Open Settings → SSH command line and save a verified connection first."))
            }
        }
        if (confirmationDescription != null && !confirmRiskyAction(confirmationDescription)) {
            return recordAndReturn(name, fail("cancelled", "The action was not approved by the user."))
        }

        val future = executor.submit(Callable { executeTool(name, args) })
        val timeoutSeconds = if (name in setOf("linux_desktop_run_command", "ssh_run_command")) LINUX_COMMAND_TIMEOUT_SECONDS else TOOL_TIMEOUT_SECONDS
        val result = try {
            future.get(timeoutSeconds, TimeUnit.SECONDS)
        } catch (_: TimeoutException) {
            future.cancel(true)
            fail("timeout", "Tool '$name' timed out after $timeoutSeconds seconds.")
        } catch (t: Throwable) {
            fail("tool_error", t.message ?: "Tool execution failed.")
        }

        return recordAndReturn(name, result)
    }

    fun getAuditSnapshot(): List<AuditEntry> = synchronized(auditLog) { auditLog.toList() }

    private fun executeTool(name: String, args: JsonObject): JsonObject {
        return when (name) {
            "inspect_screen" -> screenInspector.inspect()
            "tap" -> screenInspector.tap(
                number = args.int("number"),
                label = args.str("label"),
                mode = args.str("mode", "tap"),
                userConfirmed = args.bool("user_confirmed", false)
            )
            "type_text" -> screenInspector.typeText(
                number = args.int("number"),
                label = args.str("label"),
                text = args.str("text"),
                submit = args.bool("submit", false),
                clearFirst = args.bool("clear_first", false)
            )
            else -> executeDirectOrUnknown(name, args)
        }
    }

    private fun executeDirectOrUnknown(name: String, args: JsonObject): JsonObject {
        return when (name) {
            "scroll" -> screenInspector.scroll(
                direction = args.str("direction", "down"),
                amount = args.str("amount", "step")
            )
            "press_key" -> screenInspector.pressKey(args.str("key"))
            "wait" -> screenInspector.waitAndInspect(args.long("ms", 800L))

            "open_app" -> directTools.openApp(args.str("app_name"))
            "open_url" -> directTools.openUrl(args.str("url"))
            "media_control" -> directTools.mediaControl(args.str("action"))
            "set_volume" -> directTools.setVolume(
                percent = if (args.has("percent") && !args.get("percent").isJsonNull) args.int("percent") else null,
                direction = if (args.has("direction") && !args.get("direction").isJsonNull) args.str("direction") else null
            )
            "set_flashlight" -> directTools.setFlashlight(args.bool("on", false))
            "set_alarm" -> directTools.setAlarm(
                hour = args.int("hour", -1),
                minute = args.int("minute", -1),
                label = args.str("label").ifBlank { null }
            )
            "set_timer" -> directTools.setTimer(
                seconds = args.int("seconds", -1),
                label = args.str("label").ifBlank { null }
            )
            "call_contact" -> directTools.callContact(
                name = args.str("name"),
                userConfirmed = args.bool("user_confirmed", false)
            )
            "get_local_time" -> LocalClock.toolResult()
            "set_voice" -> handleSetVoice(args.str("name"))
            "task_done" -> {
                val summary = args.str("summary")
                resetTaskState()
                JsonObject().apply {
                    addProperty("ok", true)
                    addProperty("summary", summary)
                }
            }
            "termux_run_command" -> TermuxCommandRunner.run(
                context = appContext,
                command = args.str("command"),
                workingDirectory = args.str("working_directory")
            )
            "linux_desktop_status" -> withLinuxDesktop { it.status() }
            "linux_desktop_screenshot" -> withLinuxDesktop { it.screenshot() }
            "linux_desktop_click" -> withLinuxDesktop { client ->
                client.action("click", JsonObject().apply {
                    addProperty("x", args.int("x"))
                    addProperty("y", args.int("y"))
                    addProperty("button", args.str("button", "left"))
                })
            }
            "linux_desktop_type" -> withLinuxDesktop { client ->
                val text = args.str("text")
                if (text.length > 2_000) fail("text_too_long", "Desktop typing is limited to 2,000 characters per action.")
                else client.action("type", JsonObject().apply { addProperty("text", text) })
            }
            "linux_desktop_key" -> withLinuxDesktop { client ->
                client.action("key", JsonObject().apply { addProperty("key", args.str("key")) })
            }
            "linux_desktop_scroll" -> withLinuxDesktop { client ->
                client.action("scroll", JsonObject().apply {
                    addProperty("direction", args.str("direction", "down"))
                    addProperty("amount", args.int("amount", 480))
                })
            }
            "linux_desktop_run_command" -> withLinuxDesktop {
                it.runCommand(args.str("command"), args.str("working_directory"))
            }
            "ssh_run_command" -> runSshCommand(args)
            "remember_fact" -> rememberFact(args.str("fact"))
            "recall_memory" -> recallMemory(args.str("query"))
            else -> fail("unknown_tool", "Unknown tool: $name")
        }
    }

    private fun rememberFact(rawFact: String): JsonObject {
        val fact = rawFact.replace(Regex("\\s+"), " ").trim().take(800)
        if (fact.isBlank()) return fail("empty_memory", "There is no fact to save.")
        if (Regex("(?i)\\b(password|passcode|pin|cvv|api[ _-]?key|secret|access token)\\b\\s*[:=]?").containsMatchIn(fact)) {
            return fail("sensitive_memory_blocked", "I won't save a password, PIN, API key, token, or secret.")
        }
        val encryptedEntry = memoryStore.remember(fact)
            ?: return fail("memory_save_failed", "The fact could not be saved.")
        workspaceStore.rememberFact(fact)
        return JsonObject().apply {
            addProperty("ok", true)
            addProperty("saved", encryptedEntry.text)
            addProperty("message", "Saved to Forge's permanent memory.")
        }
    }

    private fun recallMemory(query: String): JsonObject {
        val cleaned = query.trim().take(300)
        if (cleaned.isBlank()) return fail("empty_query", "Give me a word or short question to search for.")
        val results = (memoryStore.search(cleaned).map { "${it.role}: ${it.text}" } +
            workspaceStore.searchMemory(cleaned).map { (file, line) -> "$file: $line" })
            .distinct().takeLast(12)
        return JsonObject().apply {
            addProperty("ok", true)
            add("matches", com.google.gson.JsonArray().apply { results.forEach { add(it) } })
            addProperty("found", results.isNotEmpty())
        }
    }

    private fun handleSetVoice(rawName: String): JsonObject {
        val matched = JarvisConstants.ALL_VOICES.firstOrNull {
            it.equals(rawName.trim(), ignoreCase = true)
        } ?: return fail(
            "invalid_voice",
            "Voice must be one of: ${JarvisConstants.ALL_VOICES.joinToString(", ")}"
        )

        prefs.setVoice(matched)
        onVoiceSwitched(matched)
        return JsonObject().apply {
            addProperty("ok", true)
            addProperty("voice", matched)
            addProperty("message", "Voice switched to $matched.")
        }
    }

    private fun confirmationDescription(name: String, args: JsonObject): String? {
        return when (name) {
            "tap" -> {
                val label = args.str("label")
                if (args.bool("user_confirmed", false) && BlockedApps.isRiskyTapLabel(label)) {
                    "Tap the '$label' button?"
                } else null
            }
            "call_contact" -> if (args.bool("user_confirmed", false)) {
                "Place a call to '${args.str("name")}'?"
            } else null
            "type_text" -> if (args.bool("submit", false)) {
                "Submit text in '${args.str("label")}'?"
            } else null
            "termux_run_command" -> {
                buildString {
                    append("Run this command in Termux?")
                    append("\nCommand: ").append(args.str("command"))
                    val requestedDirectory = args.str("working_directory").take(512)
                    append("\nWorking directory: ").append(
                        requestedDirectory.ifBlank { "Forge's remembered Termux directory (Termux home on first run)" }
                    )
                }
            }
            "linux_desktop_run_command" -> buildString {
                append("Run this command on the paired Ubuntu desktop?")
                append("\nCommand: ").append(args.str("command"))
                append("\nWorking directory: ").append(
                    args.str("working_directory").ifBlank { "Ubuntu user's remembered current directory (home on first use)" }
                )
                append("\nExpected effect: ").append(args.str("expected_effect").take(400))
                append("\nRuns as the logged-in Ubuntu user. Any sudo request must be written in this exact command and approved.")
            }
            "ssh_run_command" -> buildString {
                val config = prefs.getSshConfig()
                val requestedDirectory = args.str("working_directory").ifBlank {
                    prefs.getSshWorkingDirectory().ifBlank { "remote user's home directory" }
                }
                append("Run this exact command over SSH?")
                append("\nTarget: ").append(config?.username ?: "unpaired user").append("@")
                    .append(config?.host ?: "unpaired PC").append(":").append(config?.port ?: JarvisPreferences.DEFAULT_SSH_PORT)
                append("\nCommand: ").append(args.str("command"))
                append("\nWorking directory: ").append(requestedDirectory)
                append("\nExpected effect: ").append(args.str("expected_effect").take(400))
                append("\nRuns as the configured SSH account. Forge will not add sudo or alter the command.")
            }
            else -> null
        }
    }

    private fun runSshCommand(args: JsonObject): JsonObject {
        val config = prefs.getSshConfig()
            ?: return fail("ssh_not_paired", "Open Settings → SSH command line and save a verified connection first.")
        val requestedDirectory = args.str("working_directory").ifBlank { prefs.getSshWorkingDirectory() }
        val result = SshRemoteClient(config).runCommand(args.str("command"), requestedDirectory)
        if (result.get("ok")?.asBoolean == true) {
            result.get("working_directory")?.asString?.let(prefs::setSshWorkingDirectory)
        }
        return result
    }

    private inline fun withLinuxDesktop(block: (LinuxDesktopClient) -> JsonObject): JsonObject {
        val config = prefs.getLinuxDesktopConfig()
            ?: return fail("desktop_not_paired", "Open Settings → Linux desktop and pair the Ubuntu agent first.")
        return block(LinuxDesktopClient(config))
    }

    private fun recordAndReturn(tool: String, result: JsonObject): JsonObject {
        val ok = result.get("ok")?.asBoolean ?: false
        synchronized(auditLog) {
            if (auditLog.size >= MAX_AUDIT_ENTRIES) {
                auditLog.removeFirst()
            }
            auditLog.addLast(AuditEntry(System.currentTimeMillis(), tool, ok))
        }
        return result
    }

    private fun buildRepeatSignature(name: String, args: JsonObject): String {
        // Never include typed text in any diagnostic or signature log.
        return when (name) {
            "type_text" -> "$name:${args.int("number")}:${args.str("label")}"
            else -> "$name:$args"
        }
    }

    private fun fail(error: String, hint: String): JsonObject {
        return JsonObject().apply {
            addProperty("ok", false)
            addProperty("error", error)
            addProperty("hint", hint)
        }
    }

    private fun JsonObject.str(key: String, default: String = ""): String {
        val el = get(key) ?: return default
        return if (el.isJsonNull) default else el.asString
    }

    private fun JsonObject.int(key: String, default: Int = 0): Int {
        val el = get(key) ?: return default
        return if (el.isJsonNull) default else runCatching { el.asInt }.getOrDefault(default)
    }

    private fun JsonObject.long(key: String, default: Long = 0L): Long {
        val el = get(key) ?: return default
        return if (el.isJsonNull) default else runCatching { el.asLong }.getOrDefault(default)
    }

    private fun JsonObject.bool(key: String, default: Boolean = false): Boolean {
        val el = get(key) ?: return default
        return if (el.isJsonNull) default else runCatching { el.asBoolean }.getOrDefault(default)
    }

    companion object {
        private const val MAX_STEPS = 25
        private const val TOOL_TIMEOUT_SECONDS = 60L
        private const val LINUX_COMMAND_TIMEOUT_SECONDS = 130L
        private const val MAX_AUDIT_ENTRIES = 50
    }
}
