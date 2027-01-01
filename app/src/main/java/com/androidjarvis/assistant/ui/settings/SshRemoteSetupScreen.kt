package com.androidjarvis.assistant.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.androidjarvis.assistant.data.JarvisPreferences
import com.androidjarvis.assistant.data.SshRemoteConfig
import com.androidjarvis.assistant.tools.SshRemoteClient
import com.androidjarvis.assistant.ui.theme.JarvisTypography
import com.androidjarvis.assistant.ui.theme.LocalJarvisPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SshRemoteSetupScreen(prefs: JarvisPreferences, onBack: () -> Unit) {
    val palette = LocalJarvisPalette.current
    val scope = rememberCoroutineScope()
    val saved = remember { prefs.getSshConfig() }
    var host by remember { mutableStateOf(saved?.host.orEmpty()) }
    var port by remember { mutableStateOf((saved?.port ?: JarvisPreferences.DEFAULT_SSH_PORT).toString()) }
    var username by remember { mutableStateOf(saved?.username.orEmpty()) }
    var password by remember { mutableStateOf(saved?.password.orEmpty()) }
    var privateKey by remember { mutableStateOf(saved?.privateKey.orEmpty()) }
    var passphrase by remember { mutableStateOf(saved?.privateKeyPassphrase.orEmpty()) }
    var fingerprint by remember { mutableStateOf(saved?.hostKeySha256.orEmpty()) }
    var message by remember { mutableStateOf(if (saved == null) "not paired" else "saved SSH connection; test before using") }
    var busy by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier.fillMaxSize().background(palette.background)
            .verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 12.dp)
    ) {
        SettingsTopBar(title = "SSH command line", backLabel = "back", onBack = onBack)
        Spacer(Modifier.height(12.dp))
        Text(
            "Connect directly to your PC's SSH server. This is for terminal commands; the existing Linux desktop feature remains for screen and mouse control.",
            style = JarvisTypography.bodyLight,
            color = palette.secondary
        )
        Spacer(Modifier.height(16.dp))
        SshField("PC IP or hostname", host, { host = it.trim(); message = "" })
        SshField("SSH port", port, { port = it.filter(Char::isDigit).take(5); message = "" })
        SshField("Linux username", username, { username = it.trim(); message = "" })
        SshField("password (use this OR a private key)", password, { password = it; if (it.isNotEmpty()) privateKey = ""; message = "" }, secret = true)
        SshField("private key (use this OR a password)", privateKey, { privateKey = it; if (it.isNotEmpty()) password = ""; message = "" }, secret = true, multiline = true)
        SshField("private-key passphrase (if needed)", passphrase, { passphrase = it; message = "" }, secret = true)
        SshField("host-key fingerprint (SHA256)", fingerprint, { fingerprint = it.trim(); message = "" })

        Spacer(Modifier.height(8.dp))
        Text(
            "Ubuntu setup: sudo apt install openssh-server, then sudo systemctl enable --now ssh. For the host fingerprint, run: ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub -E sha256. Compare that fingerprint carefully and paste it here; Forge rejects a host whose key does not match. Use your PC's LAN IP and keep both devices on the same trusted network.",
            style = JarvisTypography.bodyLight,
            color = palette.secondary
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "Password or private-key material is stored in Android encrypted preferences. Prefer a dedicated SSH key with limited account access. Never send your private key or password in chat.",
            style = JarvisTypography.bodyLight,
            color = palette.secondary
        )
        Spacer(Modifier.height(16.dp))
        Text(message, style = JarvisTypography.bodyLight, color = if (message.startsWith("connected")) palette.primary else palette.secondary)
        Spacer(Modifier.height(10.dp))
        SshAction(if (busy) "testing..." else "save and test connection") {
            if (busy) return@SshAction
            val config = SshRemoteConfig(
                host = host.trim(),
                port = port.toIntOrNull() ?: 0,
                username = username.trim(),
                password = password,
                privateKey = privateKey,
                privateKeyPassphrase = passphrase,
                hostKeySha256 = fingerprint.trim()
            )
            if (!SshRemoteClient.isValidConfig(config)) {
                message = "check host, port, username, SHA256 host-key fingerprint, and provide exactly one login method"
                return@SshAction
            }
            busy = true
            message = "verifying host key and SSH login..."
            scope.launch {
                val result = withContext(Dispatchers.IO) { SshRemoteClient(config).testConnection() }
                if (result.get("ok")?.asBoolean == true) {
                    prefs.setSshConfig(config)
                    message = "connected — SSH host key verified and login succeeded"
                } else {
                    message = result.get("hint")?.asString ?: "SSH connection failed"
                }
                busy = false
            }
        }
        SshAction("forget SSH connection") {
            prefs.clearSshConfig()
            host = ""; port = "22"; username = ""; password = ""; privateKey = ""; passphrase = ""; fingerprint = ""
            message = "SSH pairing removed"
        }
        Spacer(Modifier.height(20.dp))
        Text("Every command requires exact voice or button approval. Forge's Stop control sends an interrupt and closes the active SSH channel. Command output is limited to 64 KiB per stream; commands time out after 120 seconds.", style = JarvisTypography.bodyLight, color = palette.secondary)
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun SshField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    secret: Boolean = false,
    multiline: Boolean = false
) {
    val palette = LocalJarvisPalette.current
    Column(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
        Text(label, style = JarvisTypography.statusMono, color = palette.secondary)
        Spacer(Modifier.height(5.dp))
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = !multiline,
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
            textStyle = JarvisTypography.bodyLight.copy(color = palette.primary),
            cursorBrush = SolidColor(palette.primary),
            modifier = Modifier.fillMaxWidth().then(if (multiline) Modifier.height(150.dp) else Modifier)
                .border(1.dp, palette.divider).padding(horizontal = 12.dp, vertical = 13.dp)
        )
    }
}

@Composable
private fun SshAction(label: String, onClick: () -> Unit) {
    val palette = LocalJarvisPalette.current
    Text(
        label,
        style = JarvisTypography.statusMono,
        color = palette.primary,
        modifier = Modifier.clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick).padding(vertical = 10.dp)
    )
}
