package com.androidjarvis.assistant.tools

import com.androidjarvis.assistant.data.LinuxDesktopConfig
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import java.util.concurrent.TimeUnit

/** HTTPS client for the user's paired Ubuntu desktop. Trust is limited to one pinned certificate. */
class LinuxDesktopClient(private val config: LinuxDesktopConfig) {
    private val client: OkHttpClient by lazy { createClient() }

    fun health(): JsonObject = request("GET", "/health")
    fun status(): JsonObject = request("GET", "/v1/status")
    fun screenshot(): JsonObject = request("GET", "/v1/screenshot")

    fun action(action: String, args: JsonObject): JsonObject = JsonObject().apply {
        addProperty("action", action)
        add("args", args)
    }.let { request("POST", "/v1/action", it) }

    fun runCommand(command: String, workingDirectory: String): JsonObject = JsonObject().apply {
        addProperty("command", command)
        addProperty("working_directory", workingDirectory)
        addProperty("timeout_seconds", 120)
    }.let { request("POST", "/v1/command", it) }

    fun cancelCommand(): JsonObject = request("POST", "/v1/cancel", JsonObject())

    private fun request(method: String, path: String, json: JsonObject? = null): JsonObject {
        return try {
            val url = "https://${config.host}:${config.port}$path"
            val builder = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer ${config.token}")
                .header("Accept", "application/json")
            if (method == "POST") {
                builder.post((json?.toString() ?: "{}").toRequestBody(JSON_MEDIA_TYPE))
            } else {
                builder.get()
            }
            client.newCall(builder.build()).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (body.length > MAX_RESPONSE_CHARS) {
                    return failure("response_too_large", "Ubuntu agent returned more than 8 MB.")
                }
                val parsed = runCatching { JsonParser.parseString(body).asJsonObject }.getOrNull()
                    ?: return failure("invalid_response", "Ubuntu agent returned invalid JSON (HTTP ${response.code}).")
                if (!response.isSuccessful) {
                    return failure(
                        parsed.get("error")?.asString ?: "http_${response.code}",
                        parsed.get("hint")?.asString ?: "Ubuntu agent request failed (HTTP ${response.code})."
                    )
                }
                parsed
            }
        } catch (e: Exception) {
            failure("connection_failed", e.message?.take(240) ?: "Could not connect to the paired Ubuntu desktop.")
        }
    }

    private fun createClient(): OkHttpClient {
        val expected = config.certificateSha256.replace(":", "").trim().lowercase()
        val pinningTrust = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                throw CertificateException("Client certificates are not accepted")
            }

            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                val leaf = chain?.firstOrNull() ?: throw CertificateException("Server did not provide a certificate")
                val actual = MessageDigest.getInstance("SHA-256")
                    .digest(leaf.encoded)
                    .joinToString("") { "%02x".format(it) }
                if (actual != expected) throw CertificateException("Ubuntu desktop certificate fingerprint does not match the paired value")
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val sslContext = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(pinningTrust), SecureRandom())
        }
        return OkHttpClient.Builder()
            .sslSocketFactory(sslContext.socketFactory, pinningTrust)
            // The agent's self-signed certificate is authenticated by the exact SHA-256 pin above.
            .hostnameVerifier { _, _ -> true }
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(130, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .callTimeout(135, TimeUnit.SECONDS)
            .build()
    }

    companion object {
        private const val MAX_RESPONSE_CHARS = 8 * 1024 * 1024
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun isValidConfig(config: LinuxDesktopConfig): Boolean {
            val hostOk = config.host.matches(Regex("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}")) ||
                config.host.matches(Regex("[a-zA-Z0-9.-]+\\.local"))
            val ip = config.host.split('.').mapNotNull { it.toIntOrNull() }
            val privateIp = ip.size == 4 && ip.all { it in 0..255 } && (
                ip[0] == 10 || ip[0] == 192 && ip[1] == 168 ||
                    ip[0] == 172 && ip[1] in 16..31 || ip[0] == 169 && ip[1] == 254
                )
            val tailnetIp = ip.size == 4 && ip.all { it in 0..255 } && ip[0] == 100 && ip[1] in 64..127
            val tokenOk = config.token.length >= 32 && config.token.matches(Regex("[A-Za-z0-9_-]+"))
            val pinOk = config.certificateSha256.replace(":", "").matches(Regex("(?i)[0-9a-f]{64}"))
            return (privateIp || tailnetIp || config.host.endsWith(".local", ignoreCase = true) && hostOk) &&
                config.port in 1..65535 && tokenOk && pinOk
        }

        private fun failure(error: String, hint: String) = JsonObject().apply {
            addProperty("ok", false)
            addProperty("error", error)
            addProperty("hint", hint)
        }
    }
}
