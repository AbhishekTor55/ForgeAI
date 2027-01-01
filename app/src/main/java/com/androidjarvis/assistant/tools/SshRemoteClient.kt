package com.androidjarvis.assistant.tools

import com.androidjarvis.assistant.data.SshRemoteConfig
import com.google.gson.JsonObject
import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.Session
import com.jcraft.jsch.UserInfo
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** SSH command client with an explicit SHA-256 host-key pin and bounded command output. */
class SshRemoteClient(private val config: SshRemoteConfig) {

    fun testConnection(): JsonObject {
        if (!isValidConfig(config)) return failure("invalid_config", "Check the host, username, host-key fingerprint, and one authentication method.")
        val repository = PinnedHostKeyRepository(config.hostKeySha256)
        var session: Session? = null
        try {
            activeCancelled.set(false)
            session = createSession(repository)
            activeSession.set(session)
            session.connect(CONNECT_TIMEOUT_MS)
            return JsonObject().apply {
                addProperty("ok", true)
                addProperty("host", config.host)
                addProperty("username", config.username)
                addProperty("host_key_sha256", "SHA256:${repository.observedFingerprint.orEmpty()}")
                addProperty("message", "SSH host key verified and login succeeded.")
            }
        } catch (e: Exception) {
            return connectionFailure(e, repository)
        } finally {
            activeSession.compareAndSet(session, null)
            session?.disconnect()
        }
    }

    fun runCommand(command: String, requestedDirectory: String): JsonObject {
        val trimmedCommand = command.trim()
        if (!isValidConfig(config)) return failure("invalid_config", "Open Settings → SSH command line and save a valid SSH connection first.")
        if (trimmedCommand.isBlank()) return failure("empty_command", "The SSH command is empty.")
        if (trimmedCommand.length > MAX_COMMAND_CHARS || trimmedCommand.contains('\u0000')) {
            return failure("command_too_large", "SSH commands are limited to $MAX_COMMAND_CHARS characters and cannot contain NUL bytes.")
        }
        val directory = requestedDirectory.trim().ifBlank { "~" }
        if (directory.length > MAX_PATH_CHARS || directory.contains('\u0000')) {
            return failure("invalid_working_directory", "The SSH working directory is too long or contains an invalid NUL byte.")
        }

        val repository = PinnedHostKeyRepository(config.hostKeySha256)
        var session: Session? = null
        var channel: ChannelExec? = null
        val readers = Executors.newFixedThreadPool(2) { runnable ->
            Thread(runnable, "forge-ssh-output").apply { isDaemon = true }
        }
        try {
            activeCancelled.set(false)
            session = createSession(repository)
            activeSession.set(session)
            session.connect(CONNECT_TIMEOUT_MS)

            val marker = "__FORGE_SSH_CWD_${UUID.randomUUID().toString().replace("-", "")}__="
            val targetDirectory = if (directory == "~") "\"\$HOME\"" else shellQuote(directory)
            val wrapped = "cd -- $targetDirectory || exit 125; {\n$trimmedCommand\n}; " +
                "__forge_status=\$?; printf '\\n$marker%s\\n' \"\$PWD\"; exit \"\$__forge_status\""

            channel = session.openChannel("exec") as ChannelExec
            channel.setCommand(wrapped)
            channel.setInputStream(null)
            val stdoutTruncated = AtomicBoolean(false)
            val stderrTruncated = AtomicBoolean(false)
            val stdoutFuture = readers.submit<String> { readLimited(channel.inputStream, stdoutTruncated) }
            val stderrFuture = readers.submit<String> { readLimited(channel.errStream, stderrTruncated) }
            activeChannel.set(channel)
            channel.connect(CHANNEL_CONNECT_TIMEOUT_MS)

            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(COMMAND_TIMEOUT_SECONDS)
            while (!channel.isClosed) {
                if (activeCancelled.get()) {
                    closeChannel(channel)
                    break
                }
                if (System.nanoTime() >= deadline) {
                    runCatching { channel.sendSignal("INT") }
                    closeChannel(channel)
                    return failure("timeout", "SSH command stopped after $COMMAND_TIMEOUT_SECONDS seconds.")
                }
                Thread.sleep(40)
            }

            val stdoutRaw = getReaderResult(stdoutFuture)
            val stderr = getReaderResult(stderrFuture)
            if (activeCancelled.get()) {
                return JsonObject().apply {
                    addProperty("ok", false)
                    addProperty("error", "cancelled")
                    addProperty("hint", "Stopped by user.")
                    addProperty("stdout", stdoutRaw.take(MAX_OUTPUT_CHARS))
                    addProperty("stderr", stderr.take(MAX_OUTPUT_CHARS))
                }
            }

            val markerIndex = stdoutRaw.lastIndexOf(marker)
            val stdout = if (markerIndex >= 0) stdoutRaw.substring(0, markerIndex).trimEnd() else stdoutRaw
            val resultingDirectory = if (markerIndex >= 0) {
                stdoutRaw.substring(markerIndex + marker.length).lineSequence().firstOrNull()?.trim().orEmpty()
            } else ""
            return JsonObject().apply {
                addProperty("ok", true)
                addProperty("host", config.host)
                addProperty("username", config.username)
                addProperty("stdout", stdout.take(MAX_OUTPUT_CHARS))
                addProperty("stderr", stderr.take(MAX_OUTPUT_CHARS))
                addProperty("exit_code", channel.exitStatus)
                addProperty("working_directory", resultingDirectory.ifBlank { directory })
                addProperty("output_truncated", stdoutTruncated.get() || stderrTruncated.get())
            }
        } catch (e: Exception) {
            if (activeCancelled.get()) {
                return failure("cancelled", "Stopped by user.")
            }
            return connectionFailure(e, repository)
        } finally {
            activeChannel.compareAndSet(channel, null)
            activeSession.compareAndSet(session, null)
            channel?.disconnect()
            session?.disconnect()
            readers.shutdownNow()
        }
    }

    private fun createSession(repository: PinnedHostKeyRepository): Session {
        val jsch = JSch()
        val session = jsch.getSession(config.username, config.host, config.port)
        session.setHostKeyRepository(repository)
        session.setConfig("StrictHostKeyChecking", "yes")
        session.setConfig("PreferredAuthentications", if (config.privateKey.isNotBlank()) "publickey" else "password")
        if (config.privateKey.isNotBlank()) {
            val passphrase = config.privateKeyPassphrase.takeIf { it.isNotEmpty() }?.toByteArray(StandardCharsets.UTF_8)
            jsch.addIdentity("forge-ssh-key", config.privateKey.toByteArray(StandardCharsets.UTF_8), null, passphrase)
        } else {
            session.setPassword(config.password)
        }
        session.serverAliveInterval = 5_000
        return session
    }

    private fun connectionFailure(error: Exception, repository: PinnedHostKeyRepository): JsonObject {
        val observed = repository.observedFingerprint
        val message = when {
            observed != null && !repository.matchesPin ->
                "SSH host-key mismatch. Expected SHA256:${repository.expectedFingerprint}, received SHA256:$observed. Verify the PC fingerprint before changing the saved pin."
            error is JSchException && error.message.orEmpty().contains("Auth fail", ignoreCase = true) ->
                "SSH login failed. Check the username and password/private key, and confirm that this account can use SSH."
            else -> error.message?.take(240) ?: "Could not connect to the paired SSH host."
        }
        return failure("ssh_connection_failed", message)
    }

    private fun readLimited(input: InputStream, truncated: AtomicBoolean): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        var kept = 0
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            val remaining = MAX_OUTPUT_BYTES - kept
            if (read > remaining) truncated.set(true)
            if (remaining > 0) {
                val count = minOf(remaining, read)
                output.write(buffer, 0, count)
                kept += count
            }
            // Continue draining after the cap so the remote process cannot block on a full pipe.
        }
        return output.toString(StandardCharsets.UTF_8.name())
    }

    private fun getReaderResult(future: Future<String>): String =
        runCatching { future.get(3, TimeUnit.SECONDS) }.getOrDefault("")

    private fun shellQuote(value: String): String = "'${value.replace("'", "'\\''")}'"

    private fun closeChannel(channel: ChannelExec) {
        runCatching { channel.sendSignal("INT") }
        channel.disconnect()
    }

    private class PinnedHostKeyRepository(pin: String) : HostKeyRepository {
        val expectedFingerprint: String = normalizeFingerprint(pin)
        @Volatile var observedFingerprint: String? = null
            private set
        val matchesPin: Boolean get() = observedFingerprint == expectedFingerprint

        override fun check(host: String?, key: ByteArray?): Int {
            if (key == null) return HOST_KEY_CHANGED
            val actual = Base64.getEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(key)
            )
            observedFingerprint = actual
            return if (actual == expectedFingerprint) HOST_KEY_OK else HOST_KEY_CHANGED
        }

        override fun add(hostkey: HostKey?, ui: UserInfo?) = Unit
        override fun remove(host: String?, type: String?) = Unit
        override fun remove(host: String?, type: String?, key: ByteArray?) = Unit
        override fun getHostKey(): Array<HostKey> = emptyArray()
        override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
        override fun getKnownHostsRepositoryID(): String = "Forge pinned SSH host key"
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 8_000
        private const val CHANNEL_CONNECT_TIMEOUT_MS = 5_000
        private const val COMMAND_TIMEOUT_SECONDS = 120L
        private const val MAX_COMMAND_CHARS = 8_000
        private const val MAX_PATH_CHARS = 2_048
        private const val MAX_OUTPUT_BYTES = 64 * 1024
        private const val MAX_OUTPUT_CHARS = 64 * 1024
        private const val HOST_KEY_OK = 0
        private const val HOST_KEY_CHANGED = 2

        private val activeSession = AtomicReference<Session?>(null)
        private val activeChannel = AtomicReference<ChannelExec?>(null)
        private val activeCancelled = AtomicBoolean(false)

        fun cancelActive() {
            activeCancelled.set(true)
            activeChannel.get()?.let { channel ->
                runCatching { channel.sendSignal("INT") }
                channel.disconnect()
            }
            activeSession.get()?.disconnect()
        }

        fun isValidConfig(config: SshRemoteConfig): Boolean {
            val hostOk = config.host.length <= 253 &&
                config.host.matches(Regex("[A-Za-z0-9][A-Za-z0-9.-]*[A-Za-z0-9]|[A-Za-z0-9]"))
            val usernameOk = config.username.matches(Regex("[A-Za-z_][A-Za-z0-9_.-]{0,63}"))
            val passwordAuth = config.password.isNotBlank()
            val keyAuth = config.privateKey.isNotBlank()
            val fingerprint = normalizeFingerprint(config.hostKeySha256)
            val fingerprintOk = fingerprint.matches(Regex("[A-Za-z0-9+/]{43}"))
            return hostOk && usernameOk && config.port in 1..65535 && passwordAuth.xor(keyAuth) && fingerprintOk &&
                (!keyAuth || config.privateKey.contains("BEGIN") && config.privateKey.contains("PRIVATE KEY"))
        }

        private fun normalizeFingerprint(value: String): String =
            value.trim().removePrefix("SHA256:").replace("=", "")

        private fun failure(error: String, hint: String) = JsonObject().apply {
            addProperty("ok", false)
            addProperty("error", error)
            addProperty("hint", hint)
        }
    }
}
