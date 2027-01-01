package com.androidjarvis.assistant.tools

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import com.google.gson.JsonObject
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/** Runs a user-approved shell command in the separately installed Termux app. */
object TermuxCommandRunner {
    private const val TERMUX_PACKAGE = "com.termux"
    private const val RUN_PERMISSION = "com.termux.permission.RUN_COMMAND"
    private const val RUN_SERVICE = "com.termux.app.RunCommandService"
    private const val ACTION_RUN = "com.termux.RUN_COMMAND"
    private const val EXTRA_PATH = "com.termux.RUN_COMMAND_PATH"
    private const val EXTRA_ARGUMENTS = "com.termux.RUN_COMMAND_ARGUMENTS"
    private const val EXTRA_WORKDIR = "com.termux.RUN_COMMAND_WORKDIR"
    private const val EXTRA_RUNNER = "com.termux.RUN_COMMAND_RUNNER"
    private const val EXTRA_BACKGROUND = "com.termux.RUN_COMMAND_BACKGROUND"
    private const val EXTRA_LABEL = "com.termux.RUN_COMMAND_COMMAND_LABEL"
    private const val EXTRA_DESCRIPTION = "com.termux.RUN_COMMAND_COMMAND_DESCRIPTION"
    private const val EXTRA_PENDING_INTENT = "com.termux.RUN_COMMAND_PENDING_INTENT"
    private const val RESULT_BUNDLE = "result"
    private const val RESULT_STDOUT = "stdout"
    private const val RESULT_STDERR = "stderr"
    private const val RESULT_EXIT_CODE = "exitCode"
    private const val RESULT_ERR = "err"
    private const val RESULT_ERRMSG = "errmsg"
    private const val RECEIVER_ID = "payal_termux_request_id"
    private const val MAX_COMMAND_LENGTH = 16_000
    private const val MAX_OUTPUT_LENGTH = 40_000
    private const val STATE_PREFS = "termux_shell_state"
    private const val KEY_CURRENT_DIRECTORY = "current_directory"
    private const val KEY_HOME_DIRECTORY = "home_directory"

    private val nextId = AtomicInteger(1)
    private val pending = ConcurrentHashMap<Int, CompletableFuture<Bundle>>()
    private val activeCancellationToken = AtomicReference<String?>(null)
    private val cancellationRequestedFor = AtomicReference<String?>(null)

    fun isCommandRunning(): Boolean = activeCancellationToken.get() != null

    /** Signal the running Termux shell from its own UID, as Ctrl+C would. */
    fun cancelActive(context: Context) {
        val token = activeCancellationToken.get() ?: return
        if (!isTermuxInstalled(context) || context.checkSelfPermission(RUN_PERMISSION) != PackageManager.PERMISSION_GRANTED) return
        cancellationRequestedFor.set(token)
        val cancelScript = "touch \"\$PREFIX/tmp/payal-cancel-$token\""
        val intent = Intent(ACTION_RUN).apply {
            setClassName(TERMUX_PACKAGE, RUN_SERVICE)
            putExtra(EXTRA_PATH, "\$PREFIX/bin/bash")
            putExtra(EXTRA_ARGUMENTS, arrayOf("-l", "-c", cancelScript))
            putExtra(EXTRA_WORKDIR, "~/")
            putExtra(EXTRA_RUNNER, "app-shell")
            putExtra(EXTRA_BACKGROUND, true)
            putExtra(EXTRA_LABEL, "Stop Forge's Termux command")
            putExtra(EXTRA_DESCRIPTION, "Send an interrupt signal to the active Forge command")
        }
        runCatching { context.startService(intent) }
    }

    fun run(context: Context, command: String, workingDirectory: String): JsonObject {
        val app = context.applicationContext
        if (command.isBlank() || command.length > MAX_COMMAND_LENGTH) {
            return failure("invalid_command", "Command must be between 1 and $MAX_COMMAND_LENGTH characters.")
        }
        if (!isTermuxInstalled(app)) {
            return failure("termux_missing", "Install Termux from F-Droid or GitHub, then try again.")
        }
        if (app.checkSelfPermission(RUN_PERMISSION) != PackageManager.PERMISSION_GRANTED) {
            return failure("termux_permission", "Allow ForgeAI's 'Run commands in Termux environment' permission in Android app settings.")
        }

        val state = app.getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE)
        val startDirectory = workingDirectory.trim().ifBlank {
            state.getString(KEY_CURRENT_DIRECTORY, null) ?: "~/"
        }
        val nonce = UUID.randomUUID().toString().replace("-", "")
        activeCancellationToken.set(nonce)
        val cancelFile = "\$PREFIX/tmp/payal-cancel-$nonce"
        val cwdMarker = "__PAYAL_CWD_${nonce}__"
        val homeMarker = "__PAYAL_HOME_${nonce}__"
        val wrappedScript = buildString {
            append("__payal_cancel_file=\"").append(cancelFile).append("\"\n")
            append("rm -f \"\$__payal_cancel_file\"\n")
            append("__payal_owner_pid=\$\$\n")
            append("( while [ ! -e \"\$__payal_cancel_file\" ]; do sleep 0.2; done; kill -INT \"\$__payal_owner_pid\" 2>/dev/null ) &\n")
            append("__payal_watcher_pid=\$!\n")
            append(command)
            append("\n__payal_exit_code=\$?\n")
            append("kill \"\$__payal_watcher_pid\" 2>/dev/null\n")
            append("rm -f \"\$__payal_cancel_file\"\n")
            append("printf '\\n$cwdMarker%s\\n' \"\$PWD\"\n")
            append("printf '$homeMarker%s\\n' \"\$HOME\"\n")
            append("exit \"\$__payal_exit_code\"\n")
        }

        val requestId = nextId.getAndIncrement()
        val future = CompletableFuture<Bundle>()
        pending[requestId] = future
        val resultIntent = Intent(app, TermuxCommandResultReceiver::class.java).apply {
            putExtra(RECEIVER_ID, requestId)
        }
        val mutableFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val resultPendingIntent = PendingIntent.getBroadcast(
            app,
            requestId,
            resultIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_ONE_SHOT or mutableFlag
        )

        val runIntent = Intent(ACTION_RUN).apply {
            setClassName(TERMUX_PACKAGE, RUN_SERVICE)
            putExtra(EXTRA_PATH, "\$PREFIX/bin/bash")
            putExtra(EXTRA_ARGUMENTS, arrayOf("-l", "-c", wrappedScript))
            putExtra(EXTRA_WORKDIR, startDirectory)
            putExtra(EXTRA_RUNNER, "app-shell")
            putExtra(EXTRA_LABEL, "Forge requested Termux command")
            putExtra(EXTRA_DESCRIPTION, command.take(2_000))
            putExtra(EXTRA_PENDING_INTENT, resultPendingIntent)
        }

        try {
            app.startService(runIntent)
            val result = future.get(55, TimeUnit.SECONDS)
            val termuxError = result.getInt(RESULT_ERR, Activity.RESULT_OK)
            if (termuxError != Activity.RESULT_OK) {
                return failure("termux_error", result.getString(RESULT_ERRMSG).orEmpty().ifBlank { "Termux could not start the command." })
            }
            val rawStdout = result.getString(RESULT_STDOUT).orEmpty()
            val currentDirectory = markerValue(rawStdout, cwdMarker) ?: startDirectory
            val homeDirectory = markerValue(rawStdout, homeMarker)
                ?: state.getString(KEY_HOME_DIRECTORY, null)
                ?: "~"
            if (currentDirectory.startsWith("/")) state.edit().putString(KEY_CURRENT_DIRECTORY, currentDirectory).apply()
            if (homeDirectory.startsWith("/")) state.edit().putString(KEY_HOME_DIRECTORY, homeDirectory).apply()
            return JsonObject().apply {
                addProperty("ok", true)
                addProperty("command", command)
                addProperty("working_directory", currentDirectory)
                addProperty("termux_home", homeDirectory)
                addProperty("exit_code", result.getInt(RESULT_EXIT_CODE, -1))
                addProperty("cancelled", cancellationRequestedFor.get() == nonce)
                addProperty("stdout", stripMarkers(rawStdout, cwdMarker, homeMarker).take(MAX_OUTPUT_LENGTH))
                addProperty("stderr", result.getString(RESULT_STDERR).orEmpty().take(MAX_OUTPUT_LENGTH))
                addProperty("output_truncated", (result.getString(RESULT_STDOUT)?.length ?: 0) > MAX_OUTPUT_LENGTH ||
                    (result.getString(RESULT_STDERR)?.length ?: 0) > MAX_OUTPUT_LENGTH)
            }
        } catch (_: SecurityException) {
            return failure("termux_not_authorized", "Termux rejected the request. Enable allow-external-apps in Termux and grant ForgeAI the RUN_COMMAND permission in Android settings.")
        } catch (_: IllegalStateException) {
            return failure("termux_unavailable", "Termux could not be started. Open Termux once and allow it to finish setup.")
        } catch (_: TimeoutException) {
            return failure("termux_timeout", "No command result arrived from Termux within 55 seconds. The command may still be running there.")
        } catch (error: Exception) {
            return failure("termux_error", error.message ?: "Could not execute the Termux command.")
        } finally {
            activeCancellationToken.compareAndSet(nonce, null)
            cancellationRequestedFor.compareAndSet(nonce, null)
            pending.remove(requestId)
            runCatching { resultPendingIntent.cancel() }
        }
    }

    internal fun complete(requestId: Int, result: Bundle?) {
        val future = pending[requestId] ?: return
        if (result == null) {
            future.complete(Bundle().apply {
                putInt(RESULT_ERR, Activity.RESULT_CANCELED)
                putString(RESULT_ERRMSG, "Termux returned no result bundle.")
            })
        } else {
            future.complete(Bundle(result))
        }
    }

    fun isTermuxInstalled(context: Context): Boolean = runCatching {
        context.packageManager.getPackageInfo(TERMUX_PACKAGE, 0)
        true
    }.getOrDefault(false)

    private fun markerValue(output: String, marker: String): String? = output.lineSequence()
        .firstOrNull { it.startsWith(marker) }
        ?.removePrefix(marker)
        ?.trim()
        ?.takeIf { it.isNotBlank() }

    private fun stripMarkers(output: String, cwdMarker: String, homeMarker: String): String =
        output.lineSequence()
            .filterNot { it.startsWith(cwdMarker) || it.startsWith(homeMarker) }
            .joinToString("\n")

    private fun failure(code: String, message: String) = JsonObject().apply {
        addProperty("ok", false)
        addProperty("error", code)
        addProperty("hint", message)
    }
}

class TermuxCommandResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val requestId = intent.getIntExtra("payal_termux_request_id", -1)
        if (requestId < 0) return
        TermuxCommandRunner.complete(requestId, intent.getBundleExtra("result"))
    }
}
