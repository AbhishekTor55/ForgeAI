package com.androidjarvis.assistant.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.androidjarvis.assistant.data.JarvisPreferences
import com.androidjarvis.assistant.data.LinuxDesktopConfig
import com.androidjarvis.assistant.tools.LinuxDesktopClient
import com.androidjarvis.assistant.ui.theme.JarvisTypography
import com.androidjarvis.assistant.ui.theme.LocalJarvisPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun LinuxDesktopSetupScreen(prefs: JarvisPreferences, onBack: () -> Unit) {
    val palette = LocalJarvisPalette.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val saved = remember { prefs.getLinuxDesktopConfig() }
    var host by remember { mutableStateOf(saved?.host.orEmpty()) }
    var port by remember { mutableStateOf((saved?.port ?: JarvisPreferences.DEFAULT_LINUX_PORT).toString()) }
    var token by remember { mutableStateOf(saved?.token.orEmpty()) }
    var fingerprint by remember { mutableStateOf(saved?.certificateSha256.orEmpty()) }
    var message by remember { mutableStateOf(if (saved == null) "not paired" else "saved pairing; test to check connection") }
    var busy by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier.fillMaxSize().background(palette.background)
            .verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 12.dp)
    ) {
        SettingsTopBar(title = "linux desktop", backLabel = "back", onBack = onBack)
        Spacer(Modifier.height(12.dp))
        Text(
            "Ubuntu Wayland control uses the desktop's RemoteDesktop and ScreenCast portals. Connect both devices to the same LAN or Tailscale network.",
            style = JarvisTypography.bodyLight,
            color = palette.secondary
        )
        Spacer(Modifier.height(18.dp))
        SetupField("Ubuntu LAN or Tailscale IP (e.g. 100.x.x.x)", host, { host = it; message = "" })
        SetupField("port", port, { port = it.filter(Char::isDigit).take(5); message = "" })
        SetupField("pairing token", token, { token = it.trim(); message = "" }, secret = true)
        SetupField("certificate SHA-256 (64 hex characters)", fingerprint, { fingerprint = it.trim(); message = "" })
        Spacer(Modifier.height(12.dp))
        Text(
            "On Ubuntu, run the included agent from this project folder. It prints the LAN/Tailscale IP, token and certificate fingerprint. For Tailscale, sign both devices into the same tailnet and start the agent with FORGE_LAN_IP set to Ubuntu's Tailscale IP. Then approve Forge in Ubuntu's screen and input permission dialog. The agent runs as your normal Ubuntu user; it does not use root, ADB or Shizuku.",
            style = JarvisTypography.bodyLight,
            color = palette.secondary
        )
        Spacer(Modifier.height(18.dp))
        Text(
            message,
            style = JarvisTypography.bodyLight,
            color = if (message.startsWith("connected")) palette.primary else palette.secondary
        )
        Spacer(Modifier.height(12.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            DesktopAction(if (busy) "testing..." else "save and test") {
                if (busy) return@DesktopAction
                val config = LinuxDesktopConfig(host.trim(), port.toIntOrNull() ?: 0, token.trim(), fingerprint.trim().replace(":", ""))
                if (!LinuxDesktopClient.isValidConfig(config)) {
                    message = "check the private LAN IP, port, token and 64-character certificate fingerprint"
                    return@DesktopAction
                }
                busy = true
                message = "connecting..."
                prefs.setLinuxDesktopConfig(config)
                scope.launch {
                    val result = withContext(Dispatchers.IO) { LinuxDesktopClient(config).health() }
                    message = if (result.get("ok")?.asBoolean == true) {
                        if (result.get("portal")?.asString == "approved") {
                            "connected — Ubuntu screen and input permission is approved"
                        } else {
                            "agent connected — approve Forge in Ubuntu's screen and input dialog, then test again"
                        }
                    } else {
                        result.get("hint")?.asString ?: result.get("error")?.asString ?: "connection failed; check Ubuntu agent and Wi-Fi"
                    }
                    busy = false
                }
            }
            DesktopAction("paste pairing line") {
                val text = clipboard.getText()?.text.orEmpty().trim()
                // The agent prints one compact JSON record; accept that record for quick pairing.
                val parsed = runCatching { com.google.gson.JsonParser.parseString(text).asJsonObject }.getOrNull()
                if (parsed != null && parsed.has("host") && parsed.has("token") && parsed.has("certificate_sha256")) {
                    host = parsed.get("host").asString
                    port = parsed.get("port")?.asString ?: parsed.get("port")?.asInt?.toString() ?: "8765"
                    token = parsed.get("token").asString
                    fingerprint = parsed.get("certificate_sha256").asString
                    message = "pairing details loaded; save and test"
                } else {
                    message = "copy the complete JSON pairing line printed by the Ubuntu agent first"
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text("Commands need a voice yes/no approval. Forge's Stop control cancels a running command.", style = JarvisTypography.bodyLight, color = palette.secondary)
        Spacer(Modifier.height(10.dp))
        DesktopAction("forget desktop pairing") {
            prefs.clearLinuxDesktopConfig()
            host = ""; port = "8765"; token = ""; fingerprint = ""
            message = "pairing removed"
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun SetupField(label: String, value: String, onValueChange: (String) -> Unit, secret: Boolean = false) {
    val palette = LocalJarvisPalette.current
    Column(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
        Text(label, style = JarvisTypography.statusMono, color = palette.secondary)
        Spacer(Modifier.height(5.dp))
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
            textStyle = JarvisTypography.bodyLight.copy(color = palette.primary),
            cursorBrush = SolidColor(palette.primary),
            modifier = Modifier.fillMaxWidth().border(1.dp, palette.divider).padding(horizontal = 12.dp, vertical = 13.dp)
        )
    }
}

@Composable
private fun DesktopAction(label: String, onClick: () -> Unit) {
    val palette = LocalJarvisPalette.current
    Text(
        label,
        style = JarvisTypography.statusMono,
        color = palette.primary,
        modifier = Modifier.clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick).padding(vertical = 8.dp)
    )
}
