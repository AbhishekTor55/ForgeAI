package com.androidjarvis.assistant.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.ZonedDateTime

/**
 * Manages user settings and stores the Gemini API key exclusively in EncryptedSharedPreferences.
 */
class JarvisPreferences(context: Context) {

    private val appContext = context.applicationContext

    private val securePrefs: SharedPreferences by lazy {
        val masterKey = MasterKey.Builder(appContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            appContext,
            SECURE_PREFS_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(SETTINGS_PREFS_NAME, Context.MODE_PRIVATE)

    private val _maskedApiKeyFlow = MutableStateFlow(computeMaskedKey())
    val maskedApiKeyFlow: StateFlow<String> = _maskedApiKeyFlow.asStateFlow()

    private val _hasApiKeyFlow = MutableStateFlow(!getApiKey().isNullOrBlank())
    val hasApiKeyFlow: StateFlow<Boolean> = _hasApiKeyFlow.asStateFlow()

    private val _voiceFlow = MutableStateFlow(getVoice())
    val voiceFlow: StateFlow<String> = _voiceFlow.asStateFlow()

    private val _wakeWordEnabledFlow = MutableStateFlow(isWakeWordEnabled())
    val wakeWordEnabledFlow: StateFlow<Boolean> = _wakeWordEnabledFlow.asStateFlow()

    private val _wakePhraseFlow = MutableStateFlow(getWakePhrase())
    val wakePhraseFlow: StateFlow<String> = _wakePhraseFlow.asStateFlow()

    private val _memoryEnabledFlow = MutableStateFlow(isMemoryEnabled())
    val memoryEnabledFlow: StateFlow<Boolean> = _memoryEnabledFlow.asStateFlow()

    private val _languageFlow = MutableStateFlow(getLanguage())
    val languageFlow: StateFlow<String> = _languageFlow.asStateFlow()
    private val _answerStyleFlow = MutableStateFlow(getAnswerStyle())
    val answerStyleFlow: StateFlow<String> = _answerStyleFlow.asStateFlow()

    private val _isDarkThemeFlow = MutableStateFlow(isDarkTheme())
    val isDarkThemeFlow: StateFlow<Boolean> = _isDarkThemeFlow.asStateFlow()

    fun getApiKey(): String? = securePrefs.getString(KEY_API_KEY, null)?.trim()?.ifBlank { null }

    fun setApiKey(rawKey: String) {
        val cleaned = rawKey.trim()
        if (cleaned.isEmpty()) {
            clearApiKey()
            return
        }
        securePrefs.edit().putString(KEY_API_KEY, cleaned).apply()
        refreshKeyFlows()
    }

    fun clearApiKey() {
        securePrefs.edit().remove(KEY_API_KEY).apply()
        refreshKeyFlows()
    }

    fun getLinuxDesktopConfig(): LinuxDesktopConfig? {
        val host = securePrefs.getString(KEY_LINUX_HOST, null)?.trim().orEmpty()
        val token = securePrefs.getString(KEY_LINUX_TOKEN, null).orEmpty()
        val fingerprint = securePrefs.getString(KEY_LINUX_CERT_SHA256, null).orEmpty()
        val port = securePrefs.getInt(KEY_LINUX_PORT, DEFAULT_LINUX_PORT)
        if (host.isBlank() || token.isBlank() || fingerprint.isBlank()) return null
        return LinuxDesktopConfig(host, port, token, fingerprint)
    }

    fun setLinuxDesktopConfig(config: LinuxDesktopConfig) {
        securePrefs.edit()
            .putString(KEY_LINUX_HOST, config.host.trim())
            .putInt(KEY_LINUX_PORT, config.port.coerceIn(1, 65535))
            .putString(KEY_LINUX_TOKEN, config.token.trim())
            .putString(KEY_LINUX_CERT_SHA256, config.certificateSha256.trim())
            .apply()
    }

    fun clearLinuxDesktopConfig() {
        securePrefs.edit()
            .remove(KEY_LINUX_HOST)
            .remove(KEY_LINUX_PORT)
            .remove(KEY_LINUX_TOKEN)
            .remove(KEY_LINUX_CERT_SHA256)
            .apply()
    }

    fun getSshConfig(): SshRemoteConfig? {
        val host = securePrefs.getString(KEY_SSH_HOST, null)?.trim().orEmpty()
        val username = securePrefs.getString(KEY_SSH_USERNAME, null)?.trim().orEmpty()
        val fingerprint = securePrefs.getString(KEY_SSH_HOST_KEY_SHA256, null)?.trim().orEmpty()
        val password = securePrefs.getString(KEY_SSH_PASSWORD, null).orEmpty()
        val privateKey = securePrefs.getString(KEY_SSH_PRIVATE_KEY, null).orEmpty()
        if (host.isBlank() || username.isBlank() || fingerprint.isBlank()) return null
        return SshRemoteConfig(
            host = host,
            port = securePrefs.getInt(KEY_SSH_PORT, DEFAULT_SSH_PORT),
            username = username,
            password = password,
            privateKey = privateKey,
            privateKeyPassphrase = securePrefs.getString(KEY_SSH_KEY_PASSPHRASE, null).orEmpty(),
            hostKeySha256 = fingerprint
        )
    }

    fun setSshConfig(config: SshRemoteConfig) {
        securePrefs.edit()
            .putString(KEY_SSH_HOST, config.host.trim())
            .putInt(KEY_SSH_PORT, config.port.coerceIn(1, 65535))
            .putString(KEY_SSH_USERNAME, config.username.trim())
            .putString(KEY_SSH_PASSWORD, config.password)
            .putString(KEY_SSH_PRIVATE_KEY, config.privateKey)
            .putString(KEY_SSH_KEY_PASSPHRASE, config.privateKeyPassphrase)
            .putString(KEY_SSH_HOST_KEY_SHA256, config.hostKeySha256.trim())
            .apply()
    }

    fun clearSshConfig() {
        securePrefs.edit()
            .remove(KEY_SSH_HOST)
            .remove(KEY_SSH_PORT)
            .remove(KEY_SSH_USERNAME)
            .remove(KEY_SSH_PASSWORD)
            .remove(KEY_SSH_PRIVATE_KEY)
            .remove(KEY_SSH_KEY_PASSPHRASE)
            .remove(KEY_SSH_HOST_KEY_SHA256)
            .remove(KEY_SSH_WORKING_DIRECTORY)
            .apply()
    }

    fun getSshWorkingDirectory(): String =
        securePrefs.getString(KEY_SSH_WORKING_DIRECTORY, "")?.trim().orEmpty()

    fun setSshWorkingDirectory(path: String) {
        if (path.startsWith("/") && path.length <= 2048) {
            securePrefs.edit().putString(KEY_SSH_WORKING_DIRECTORY, path).apply()
        }
    }

    @Synchronized
    fun isMorningGreetingDue(now: ZonedDateTime = LocalClock.now()): Boolean {
        if (now.hour !in 6..7) return false
        return securePrefs.getString(KEY_MORNING_GREETING_DATE, null) != now.toLocalDate().toString()
    }

    @Synchronized
    fun markMorningGreetingHandled(now: ZonedDateTime = LocalClock.now()) {
        securePrefs.edit().putString(KEY_MORNING_GREETING_DATE, now.toLocalDate().toString()).commit()
    }

    fun getVoice(): String {
        val saved = prefs.getString(KEY_VOICE, JarvisConstants.DEFAULT_VOICE)
        return if (saved != null && saved in JarvisConstants.ALL_VOICES) {
            saved
        } else {
            JarvisConstants.DEFAULT_VOICE
        }
    }

    fun setVoice(voiceName: String) {
        if (voiceName !in JarvisConstants.ALL_VOICES) return
        prefs.edit().putString(KEY_VOICE, voiceName).apply()
        _voiceFlow.value = voiceName
    }

    fun isWakeWordEnabled(): Boolean = prefs.getBoolean(KEY_WAKE_WORD, true)

    fun setWakeWordEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_WAKE_WORD, enabled).apply()
        _wakeWordEnabledFlow.value = enabled
    }

    fun getWakePhrase(): String {
        val saved = prefs.getString(KEY_WAKE_PHRASE, JarvisConstants.WAKE_PHRASES.first())
        return JarvisConstants.WAKE_PHRASES.firstOrNull { it.equals(saved, ignoreCase = true) }
            ?: JarvisConstants.WAKE_PHRASES.first()
    }

    fun setWakePhrase(phrase: String) {
        val selected = JarvisConstants.WAKE_PHRASES.firstOrNull { it.equals(phrase.trim(), ignoreCase = true) }
            ?: return
        prefs.edit().putString(KEY_WAKE_PHRASE, selected).apply()
        _wakePhraseFlow.value = selected
    }

    fun isMemoryEnabled(): Boolean = prefs.getBoolean(KEY_MEMORY_ENABLED, true)

    fun setMemoryEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_MEMORY_ENABLED, enabled).apply()
        _memoryEnabledFlow.value = enabled
    }

    fun isDarkTheme(): Boolean = prefs.getBoolean(KEY_DARK_THEME, true)

    fun setDarkTheme(isDark: Boolean) {
        prefs.edit().putBoolean(KEY_DARK_THEME, isDark).apply()
        _isDarkThemeFlow.value = isDark
    }

    fun getUserName(): String = prefs.getString(KEY_USER_NAME, "")?.trim().orEmpty()

    fun getLanguage(): String = prefs.getString(KEY_LANGUAGE, "auto")?.trim().orEmpty().ifBlank { "auto" }

    fun setLanguage(language: String) {
        if (language !in SUPPORTED_LANGUAGES) return
        prefs.edit().putString(KEY_LANGUAGE, language).apply()
        _languageFlow.value = language
    }

    fun getAnswerStyle(): String = prefs.getString(KEY_ANSWER_STYLE, "short") ?: "short"

    fun setAnswerStyle(style: String) {
        if (style !in setOf("short", "detailed")) return
        prefs.edit().putString(KEY_ANSWER_STYLE, style).apply()
        _answerStyleFlow.value = style
    }

    fun hasShownBatteryPrompt(): Boolean = prefs.getBoolean(KEY_BATTERY_PROMPT_SHOWN, false)

    fun markBatteryPromptShown() {
        prefs.edit().putBoolean(KEY_BATTERY_PROMPT_SHOWN, true).apply()
    }

    private fun refreshKeyFlows() {
        _maskedApiKeyFlow.value = computeMaskedKey()
        _hasApiKeyFlow.value = !getApiKey().isNullOrBlank()
    }

    private fun computeMaskedKey(): String {
        val key = getApiKey() ?: return "not set"
        return if (key.length <= 4) {
            "........"
        } else {
            "........" + key.takeLast(4)
        }
    }

    companion object {
        private const val SECURE_PREFS_NAME = "jarvis_secure_prefs"
        private const val SETTINGS_PREFS_NAME = "jarvis_settings"
        private const val KEY_API_KEY = "gemini_api_key"
        private const val KEY_LINUX_HOST = "linux_desktop_host"
        private const val KEY_LINUX_PORT = "linux_desktop_port"
        private const val KEY_LINUX_TOKEN = "linux_desktop_pairing_token"
        private const val KEY_LINUX_CERT_SHA256 = "linux_desktop_certificate_sha256"
        private const val KEY_SSH_HOST = "ssh_remote_host"
        private const val KEY_SSH_PORT = "ssh_remote_port"
        private const val KEY_SSH_USERNAME = "ssh_remote_username"
        private const val KEY_SSH_PASSWORD = "ssh_remote_password"
        private const val KEY_SSH_PRIVATE_KEY = "ssh_remote_private_key"
        private const val KEY_SSH_KEY_PASSPHRASE = "ssh_remote_key_passphrase"
        private const val KEY_SSH_HOST_KEY_SHA256 = "ssh_remote_host_key_sha256"
        private const val KEY_SSH_WORKING_DIRECTORY = "ssh_remote_working_directory"
        private const val KEY_MORNING_GREETING_DATE = "morning_greeting_local_date"
        const val DEFAULT_LINUX_PORT = 8765
        const val DEFAULT_SSH_PORT = 22
        private const val KEY_VOICE = "selected_voice"
        private const val KEY_WAKE_WORD = "wake_word_enabled"
        private const val KEY_WAKE_PHRASE = "wake_phrase"
        private const val KEY_MEMORY_ENABLED = "memory_enabled"
        private const val KEY_DARK_THEME = "dark_theme"
        private const val KEY_USER_NAME = "user_name"
        private const val KEY_LANGUAGE = "language"
        private const val KEY_ANSWER_STYLE = "answer_style"
        private const val KEY_BATTERY_PROMPT_SHOWN = "battery_prompt_shown"
        val SUPPORTED_LANGUAGES = setOf("auto", "Hindi", "English", "Hinglish")
    }
}

data class LinuxDesktopConfig(
    val host: String,
    val port: Int,
    val token: String,
    val certificateSha256: String
)

data class SshRemoteConfig(
    val host: String,
    val port: Int,
    val username: String,
    val password: String,
    val privateKey: String,
    val privateKeyPassphrase: String,
    val hostKeySha256: String
)
