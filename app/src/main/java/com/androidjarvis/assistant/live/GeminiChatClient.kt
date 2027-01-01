package com.androidjarvis.assistant.live

import com.androidjarvis.assistant.data.ForgeChatMessage
import com.androidjarvis.assistant.data.ForgeChatStore
import com.androidjarvis.assistant.data.JarvisConstants
import com.androidjarvis.assistant.data.LocalClock
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

class GeminiChatClient(
    private val http: OkHttpClient = OkHttpClient.Builder()
        .callTimeout(90, TimeUnit.SECONDS)
        .build()
) {
    fun reply(
        apiKey: String,
        systemPrompt: String,
        history: List<ForgeChatMessage>,
        store: ForgeChatStore,
        onStatus: (String) -> Unit = {},
        firstReplyInSession: Boolean = false,
        morningGreetingDue: Boolean = false
    ): String {
        val contents = JsonArray()
        history.takeLast(MAX_CONTEXT_MESSAGES).forEach { message ->
            val parts = JsonArray()
            if (message.text.isNotBlank()) {
                parts.add(JsonObject().apply { addProperty("text", message.text) })
            }
            store.imageBytes(message.imageName)?.let { bytes ->
                parts.add(JsonObject().apply {
                    add("inline_data", JsonObject().apply {
                        addProperty("mime_type", "image/jpeg")
                        addProperty("data", android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP))
                    })
                })
            }
            contents.add(JsonObject().apply {
                addProperty("role", if (message.role == "model") "model" else "user")
                add("parts", parts)
            })
        }

        val promptWithClock = buildString {
            append(systemPrompt)
            append("\n\nCURRENT DEVICE CLOCK (authoritative for this request)\n")
            append(LocalClock.promptContext())
            append("\nUse these local device values for time and date questions. Do not guess or use a stale date from chat history.")
            if (firstReplyInSession) {
                append("\nThis is the first reply in this typed chat session. Do not add an opening greeting: the app will prepend 'Forge online.'")
                if (morningGreetingDue) append(" The app will also prepend the once-daily 'Morning, sir.' greeting; do not repeat it.")
            }
        }
        val payload = JsonObject().apply {
            add("system_instruction", JsonObject().apply {
                add("parts", JsonArray().apply { add(JsonObject().apply { addProperty("text", promptWithClock) }) })
            })
            add("contents", contents)
            add("generationConfig", JsonObject().apply { addProperty("maxOutputTokens", 1024) })
        }
        val models = listOf(JarvisConstants.GEMINI_CHAT_MODEL, FALLBACK_MODEL)
        var lastFailure: Exception? = null
        for ((modelIndex, model) in models.withIndex()) {
            for (attempt in 0 until MAX_ATTEMPTS) {
                try {
                    val answer = requestModel(apiKey, model, payload)
                    if (!firstReplyInSession) return answer
                    val body = answer.replace(
                        Regex("(?i)^(?:morning[, ]+sir[.!]?\\s*|forge online[.!]?\\s*)+"),
                        ""
                    ).trimStart()
                    val opener = if (morningGreetingDue) "Morning, sir. Forge online. " else "Forge online. "
                    return opener + body
                } catch (failure: Exception) {
                    lastFailure = failure
                    val apiFailure = failure as? ApiFailure
                    val shouldRetry = apiFailure?.retryable ?: (failure is IOException)
                    if (shouldRetry && attempt < MAX_ATTEMPTS - 1) {
                        val waitMs = apiFailure?.retryAfterMs ?: RETRY_DELAYS_MS[attempt]
                        onStatus("Gemini is busy; retrying in ${((waitMs + 999) / 1000).coerceAtLeast(1)} sec…")
                        Thread.sleep(waitMs)
                        continue
                    }
                    if (modelIndex == 0 && apiFailure?.isCapacityOverload == true) {
                        onStatus("Main model is still busy; trying the alternate model…")
                        break
                    }
                    throw failure
                }
            }
        }
        throw lastFailure ?: IOException("Gemini is busy. Please try again shortly.")
    }

    private fun requestModel(apiKey: String, model: String, payload: JsonObject): String {
        val request = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
            .header("x-goog-api-key", apiKey)
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        http.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val error = runCatching { JsonParser.parseString(body).asJsonObject.getAsJsonObject("error") }.getOrNull()
                val message = error?.get("message")?.takeUnless { it.isJsonNull }?.asString
                    ?.take(180) ?: "Gemini request failed (HTTP ${response.code})"
                val overload = response.code == 503 || message.contains("high demand", true) ||
                    message.contains("overload", true) || message.contains("temporarily unavailable", true)
                val retryable = overload || response.code in setOf(500, 502, 504)
                val retryAfter = response.header("Retry-After")?.toLongOrNull()
                    ?.coerceIn(1L, 10L)?.times(1_000L)
                throw ApiFailure(message, response.code, retryable, overload, retryAfter)
            }
            val root = runCatching { JsonParser.parseString(body).asJsonObject }.getOrElse {
                throw IOException("Gemini returned an unreadable response")
            }
            val candidates = root.getAsJsonArray("candidates")
            val parts = candidates?.firstOrNull()?.asJsonObject?.getAsJsonObject("content")?.getAsJsonArray("parts")
            val answer = parts?.mapNotNull { part ->
                part.asJsonObject.get("text")?.takeUnless { it.isJsonNull }?.asString
            }?.joinToString("")?.trim().orEmpty()
            if (answer.isBlank()) throw IOException("Gemini returned no text. Try sending the message again.")
            return answer.take(MAX_REPLY_CHARS)
        }
    }

    private class ApiFailure(
        message: String,
        val statusCode: Int,
        val retryable: Boolean,
        val isCapacityOverload: Boolean,
        val retryAfterMs: Long?
    ) : IOException(message)

    companion object {
        private const val MAX_CONTEXT_MESSAGES = 24
        private const val MAX_REPLY_CHARS = 16_000
        private const val FALLBACK_MODEL = "gemini-3.5-flash-lite"
        private const val MAX_ATTEMPTS = 3
        private val RETRY_DELAYS_MS = longArrayOf(1_000L, 2_000L)
    }
}
