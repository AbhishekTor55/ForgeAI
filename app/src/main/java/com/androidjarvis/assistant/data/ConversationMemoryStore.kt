package com.androidjarvis.assistant.data

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

data class MemoryEntry(
    val role: String,
    val text: String,
    val timestampMs: Long,
    val pinned: Boolean = false
)

/** Keeps a bounded local conversation transcript in encrypted app preferences. */
class ConversationMemoryStore(context: Context) {
    private val appContext = context.applicationContext
    private val gson = Gson()
    private val lock = Any()
    private val prefs by lazy {
        val masterKey = MasterKey.Builder(appContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            appContext,
            "payal_memory",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    fun add(role: String, text: String) = synchronized(lock) {
        val cleaned = text.replace(Regex("\\s+"), " ").trim().take(MAX_ENTRY_CHARS)
        if (cleaned.isBlank()) return@synchronized
        val entries = readAll().toMutableList()
        val normalizedRole = when (role) {
            "assistant" -> "assistant"
            "memory" -> "memory"
            else -> "you"
        }
        val last = entries.lastOrNull()
        if (last != null && last.role == normalizedRole && last.text == cleaned) return@synchronized
        entries.add(MemoryEntry(normalizedRole, cleaned, System.currentTimeMillis()))
        prefs.edit().putString(KEY_ENTRIES, gson.toJson(entries.takeLast(MAX_ENTRIES))).apply()
    }

    /** Saves an explicitly durable fact in encrypted local memory immediately. */
    fun remember(text: String): MemoryEntry? = synchronized(lock) {
        val cleaned = text.replace(Regex("\\s+"), " ").trim().take(MAX_ENTRY_CHARS)
        if (cleaned.isBlank()) return@synchronized null
        val entries = readAll().toMutableList()
        val existing = entries.lastOrNull { it.role == "memory" && it.text.equals(cleaned, ignoreCase = true) }
        if (existing != null) return@synchronized existing
        val entry = MemoryEntry("memory", cleaned, System.currentTimeMillis(), pinned = true)
        entries.add(entry)
        prefs.edit().putString(KEY_ENTRIES, gson.toJson(entries.takeLast(MAX_ENTRIES))).apply()
        entry
    }

    fun search(query: String, limit: Int = 8): List<MemoryEntry> = synchronized(lock) {
        val terms = query.lowercase().trim().split(Regex("\\s+")).filter { it.length > 1 }
        if (terms.isEmpty()) return@synchronized emptyList()
        readAll().asReversed().filter { entry ->
            val haystack = entry.text.lowercase()
            terms.any { it in haystack }
        }.take(limit).reversed()
    }

    fun recent(limit: Int = 80): List<MemoryEntry> = synchronized(lock) {
        readAll().takeLast(limit)
    }

    fun all(): List<MemoryEntry> = synchronized(lock) { readAll() }

    fun togglePinned(entry: MemoryEntry) = synchronized(lock) {
        val entries = readAll().toMutableList()
        val index = entries.indexOfLast { it.timestampMs == entry.timestampMs && it.role == entry.role && it.text == entry.text }
        if (index >= 0) {
            entries[index] = entries[index].copy(pinned = !entries[index].pinned)
            save(entries)
        }
    }

    fun delete(entry: MemoryEntry) = synchronized(lock) {
        val entries = readAll().toMutableList()
        val index = entries.indexOfLast { it.timestampMs == entry.timestampMs && it.role == entry.role && it.text == entry.text }
        if (index >= 0) {
            entries.removeAt(index)
            save(entries)
        }
    }

    fun promptContext(maxChars: Int = 12_000): String = synchronized(lock) {
        val lines = ArrayDeque<String>()
        var used = 0
        val entries = readAll()
        val selected = entries.asReversed().filter { it.pinned } + entries.asReversed().filterNot { it.pinned }
        for (entry in selected) {
            val line = "${entry.role}: ${entry.text}"
            if (used + line.length > maxChars) break
            lines.addFirst(line)
            used += line.length + 1
        }
        lines.joinToString("\n")
    }

    fun clear() = synchronized(lock) { prefs.edit().remove(KEY_ENTRIES).apply() }

    private fun save(entries: List<MemoryEntry>) {
        prefs.edit().putString(KEY_ENTRIES, gson.toJson(entries.takeLast(MAX_ENTRIES))).apply()
    }

    private fun readAll(): List<MemoryEntry> {
        val raw = prefs.getString(KEY_ENTRIES, null) ?: return emptyList()
        val type = object : TypeToken<List<MemoryEntry>>() {}.type
        return runCatching { gson.fromJson<List<MemoryEntry>>(raw, type) }.getOrNull().orEmpty()
    }

    companion object {
        private const val KEY_ENTRIES = "conversation_entries"
        private const val MAX_ENTRIES = 500
        private const val MAX_ENTRY_CHARS = 800
    }
}
