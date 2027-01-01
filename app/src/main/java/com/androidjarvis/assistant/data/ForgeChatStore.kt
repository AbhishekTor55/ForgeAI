package com.androidjarvis.assistant.data

import android.content.Context
import android.net.Uri
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.UUID

data class ForgeChatSession(
    val id: String,
    val title: String,
    val createdAt: Long,
    val updatedAt: Long
)

data class ForgeChatMessage(
    val id: String,
    val role: String,
    val text: String,
    val imageName: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val sessionId: String? = null
)

/** Persists chat text in encrypted preferences and selected JPEGs in app-private storage. */
class ForgeChatStore(context: Context) {
    private val appContext = context.applicationContext
    private val gson = Gson()
    private val lock = Any()
    private val _revision = MutableStateFlow(0L)
    val revision: StateFlow<Long> = _revision.asStateFlow()
    private val imageDir = File(appContext.filesDir, "forge_chat_images").apply { mkdirs() }
    private val prefs by lazy {
        val masterKey = MasterKey.Builder(appContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            appContext,
            "forge_chat_history",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    fun sessions(): List<ForgeChatSession> = synchronized(lock) { ensureSessions().sortedByDescending { it.updatedAt } }

    fun currentSession(): ForgeChatSession = synchronized(lock) {
        val sessions = ensureSessions()
        sessions.first { it.id == prefs.getString(KEY_CURRENT_SESSION, null) }
    }

    fun newSession(): ForgeChatSession = synchronized(lock) {
        val sessions = ensureSessions()
        val current = sessions.first { it.id == prefs.getString(KEY_CURRENT_SESSION, null) }
        if (readMessages(current.id).isEmpty()) return@synchronized current
        val now = System.currentTimeMillis()
        val fresh = ForgeChatSession(UUID.randomUUID().toString(), "New chat", now, now)
        val updated = (sessions + fresh).sortedByDescending { it.updatedAt }.take(MAX_SESSIONS)
        saveSessions(updated, fresh.id)
        pruneImages()
        _revision.value += 1L
        fresh
    }

    fun selectSession(sessionId: String): ForgeChatSession? = synchronized(lock) {
        val session = ensureSessions().firstOrNull { it.id == sessionId } ?: return@synchronized null
        prefs.edit().putString(KEY_CURRENT_SESSION, session.id).apply()
        _revision.value += 1L
        session
    }

    fun session(sessionId: String): ForgeChatSession? = synchronized(lock) {
        ensureSessions().firstOrNull { it.id == sessionId }
    }

    fun all(sessionId: String? = null): List<ForgeChatMessage> = synchronized(lock) {
        val id = sessionId ?: currentSession().id
        readMessages(id)
    }

    fun promptContext(sessionId: String, maxChars: Int = 8_000): String = synchronized(lock) {
        val lines = ArrayDeque<String>()
        var used = 0
        for (message in readMessages(sessionId).takeLast(MAX_CONTEXT_MESSAGES)) {
            val text = message.text.ifBlank { if (message.imageName != null) "[photo attached]" else "" }
            if (text.isBlank()) continue
            val line = "${if (message.role == "model") "Forge" else "you"}: $text"
            if (used + line.length > maxChars) break
            lines.addLast(line)
            used += line.length + 1
        }
        lines.joinToString("\n")
    }

    fun add(
        role: String,
        text: String,
        imageName: String? = null,
        sessionId: String? = null
    ): ForgeChatMessage = synchronized(lock) {
        val sessions = ensureSessions()
        val targetId = sessionId?.takeIf { id -> sessions.any { it.id == id } }
            ?: prefs.getString(KEY_CURRENT_SESSION, null)
            ?: sessions.first().id
        val safeRole = if (role == "model") "model" else "user"
        val message = ForgeChatMessage(
            id = UUID.randomUUID().toString(),
            role = safeRole,
            text = text.trim().take(MAX_MESSAGE_CHARS),
            imageName = imageName?.takeIf(::isSafeImageName),
            sessionId = targetId
        )
        val updatedMessages = (readMessages(targetId) + message).takeLast(MAX_MESSAGES)
        writeMessages(targetId, updatedMessages)
        val now = System.currentTimeMillis()
        val updatedSessions = sessions.map { session ->
            if (session.id != targetId) session else {
                val title = if (session.title == "New chat" && safeRole == "user") {
                    text.replace(Regex("\\s+"), " ").trim().take(TITLE_MAX_CHARS).ifBlank { session.title }
                } else session.title
                session.copy(title = title, updatedAt = now)
            }
        }
        saveSessions(updatedSessions, prefs.getString(KEY_CURRENT_SESSION, targetId) ?: targetId)
        pruneImages()
        _revision.value += 1L
        message
    }

    fun saveImage(uri: Uri): String {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        appContext.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            ?: error("Could not open the selected photo")
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) error("Selected item is not a readable image")

        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > MAX_IMAGE_SIDE) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = appContext.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, options)
        } ?: error("Could not decode the selected photo")

        val scale = minOf(1f, MAX_IMAGE_SIDE.toFloat() / maxOf(decoded.width, decoded.height))
        val bitmap = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                decoded,
                (decoded.width * scale).toInt().coerceAtLeast(1),
                (decoded.height * scale).toInt().coerceAtLeast(1),
                true
            ).also { if (it !== decoded) decoded.recycle() }
        } else decoded

        val name = "${UUID.randomUUID()}.jpg"
        val target = imageFile(name)
        val temporary = File(imageDir, "$name.tmp")
        try {
            temporary.outputStream().use { output ->
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, output)) {
                    error("Could not save the selected photo")
                }
            }
            if (!temporary.renameTo(target)) error("Could not finish saving the selected photo")
        } finally {
            bitmap.recycle()
            temporary.delete()
        }
        return name
    }

    fun imageBytes(name: String?): ByteArray? {
        if (name == null || !isSafeImageName(name)) return null
        val file = imageFile(name)
        if (!file.isFile || file.length() > MAX_IMAGE_BYTES) return null
        return runCatching { file.readBytes() }.getOrNull()
    }

    fun imagePath(name: String?): String? {
        if (name == null || !isSafeImageName(name)) return null
        return imageFile(name).takeIf(File::isFile)?.absolutePath
    }

    fun deleteImage(name: String?) {
        if (name != null && isSafeImageName(name)) imageFile(name).delete()
    }

    private fun imageFile(name: String) = File(imageDir, name)

    private fun isSafeImageName(name: String) =
        name.matches(Regex("[a-f0-9-]{36}\\.jpg")) && File(imageDir, name).canonicalFile.parentFile == imageDir.canonicalFile

    private fun pruneImages() {
        val keep = ensureSessions().flatMap { readMessages(it.id) }.mapNotNull { it.imageName }.toSet()
        imageDir.listFiles()?.filter { it.name.endsWith(".jpg") && it.name !in keep }?.forEach { it.delete() }
    }

    private fun readMessages(sessionId: String): List<ForgeChatMessage> {
        val raw = prefs.getString(messageKey(sessionId), null) ?: return emptyList()
        val type = object : TypeToken<List<ForgeChatMessage>>() {}.type
        return runCatching { gson.fromJson<List<ForgeChatMessage>>(raw, type) }
            .getOrNull().orEmpty()
            .filter { it.role == "user" || it.role == "model" }
            .map { if (it.sessionId == null) it.copy(sessionId = sessionId) else it }
            .takeLast(MAX_MESSAGES)
    }

    private fun writeMessages(sessionId: String, messages: List<ForgeChatMessage>) {
        prefs.edit().putString(messageKey(sessionId), gson.toJson(messages)).apply()
    }

    private fun ensureSessions(): List<ForgeChatSession> {
        val raw = prefs.getString(KEY_SESSIONS, null)
        if (!raw.isNullOrBlank()) {
            val type = object : TypeToken<List<ForgeChatSession>>() {}.type
            val saved = runCatching { gson.fromJson<List<ForgeChatSession>>(raw, type) }.getOrNull().orEmpty()
            if (saved.isNotEmpty()) {
                val currentId = prefs.getString(KEY_CURRENT_SESSION, null)
                if (saved.none { it.id == currentId }) {
                    prefs.edit().putString(KEY_CURRENT_SESSION, saved.maxBy { it.updatedAt }.id).apply()
                }
                return saved
            }
        }

        val now = System.currentTimeMillis()
        val id = UUID.randomUUID().toString()
        val legacyRaw = prefs.getString(KEY_LEGACY_MESSAGES, null)
        val migratedMessages = if (legacyRaw.isNullOrBlank()) emptyList() else {
            val type = object : TypeToken<List<ForgeChatMessage>>() {}.type
            runCatching { gson.fromJson<List<ForgeChatMessage>>(legacyRaw, type) }.getOrNull().orEmpty()
                .filter { it.role == "user" || it.role == "model" }
                .map { it.copy(sessionId = id) }.takeLast(MAX_MESSAGES)
        }
        val title = migratedMessages.firstOrNull { it.role == "user" }?.text
            ?.replace(Regex("\\s+"), " ")?.trim()?.take(TITLE_MAX_CHARS)?.ifBlank { null }
            ?: if (migratedMessages.isEmpty()) "New chat" else "Previous chat"
        val session = ForgeChatSession(id, title, now, now)
        writeMessages(id, migratedMessages)
        saveSessions(listOf(session), id)
        prefs.edit().remove(KEY_LEGACY_MESSAGES).apply()
        return listOf(session)
    }

    private fun saveSessions(sessions: List<ForgeChatSession>, currentId: String) {
        val kept = sessions.sortedByDescending { it.updatedAt }.take(MAX_SESSIONS)
        prefs.edit()
            .putString(KEY_SESSIONS, gson.toJson(kept))
            .putString(KEY_CURRENT_SESSION, currentId)
            .apply()
        val keepIds = kept.map { it.id }.toSet()
        val existingMessageKeys = prefs.all.keys.filter { it.startsWith(KEY_SESSION_MESSAGES_PREFIX) }
        prefs.edit().also { editor ->
            existingMessageKeys.forEach { key ->
                if (key.removePrefix(KEY_SESSION_MESSAGES_PREFIX) !in keepIds) editor.remove(key)
            }
        }.apply()
    }

    private fun messageKey(sessionId: String) = "$KEY_SESSION_MESSAGES_PREFIX$sessionId"

    companion object {
        private const val KEY_SESSIONS = "sessions"
        private const val KEY_CURRENT_SESSION = "current_session"
        private const val KEY_LEGACY_MESSAGES = "messages"
        private const val KEY_SESSION_MESSAGES_PREFIX = "session_messages_"
        private const val MAX_MESSAGES = 120
        private const val MAX_SESSIONS = 50
        private const val MAX_CONTEXT_MESSAGES = 24
        private const val MAX_MESSAGE_CHARS = 12_000
        private const val TITLE_MAX_CHARS = 36
        private const val MAX_IMAGE_SIDE = 1280
        private const val JPEG_QUALITY = 82
        private const val MAX_IMAGE_BYTES = 8L * 1024L * 1024L
    }
}
