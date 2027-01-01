package com.androidjarvis.assistant.ui.settings

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.androidjarvis.assistant.service.JarvisAccessibilityService
import com.androidjarvis.assistant.ui.theme.JarvisTypography
import com.androidjarvis.assistant.ui.theme.LocalJarvisPalette

/**
 * Full-screen left-aligned monochrome settings with exactly 5 rows separated by 1 px hairlines.
 */
@Composable
fun SettingsScreen(
    maskedApiKey: String,
    selectedVoice: String,
    selectedWakePhrase: String,
    wakeWordEnabled: Boolean,
    memoryEnabled: Boolean,
    selectedLanguage: String,
    answerStyle: String,
    isDarkTheme: Boolean,
    onBack: () -> Unit,
    onOpenApiKey: () -> Unit,
    onOpenVoicePicker: () -> Unit,
    onToggleWakeWord: (Boolean) -> Unit,
    onSelectWakePhrase: (String) -> Unit,
    onOpenMemory: () -> Unit,
    onOpenSoul: () -> Unit,
    onOpenWorkspace: () -> Unit,
    onOpenTermux: () -> Unit,
    onOpenLinuxDesktop: () -> Unit,
    onOpenSshRemote: () -> Unit,
    onSelectLanguage: (String) -> Unit,
    onSelectAnswerStyle: (String) -> Unit,
    onToggleTheme: (Boolean) -> Unit,
    onOpenPhoneControlExplainer: () -> Unit
) {
    val palette = LocalJarvisPalette.current
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var accessibilityOn by remember {
        mutableStateOf(JarvisAccessibilityService.isEnabled(context))
    }
    var showWakePhrasePicker by remember { mutableStateOf(false) }
    var showLanguagePicker by remember { mutableStateOf(false) }
    var showAnswerPicker by remember { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                accessibilityOn = JarvisAccessibilityService.isEnabled(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background)
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 12.dp)
    ) {
        SettingsTopBar(title = "settings", backLabel = "done", onBack = onBack)

        Spacer(modifier = Modifier.height(24.dp))

        HairlineDivider()

        // Row 1 - api key
        SettingsActionRow(
            label = "api key",
            value = maskedApiKey,
            onClick = onOpenApiKey
        )
        HairlineDivider()

        // Row 2 - voice
        SettingsActionRow(
            label = "voice",
            value = selectedVoice.lowercase(),
            onClick = onOpenVoicePicker
        )
        HairlineDivider()

        // Row 3 - wake word
        SettingsActionRow(
            label = "wake phrase",
            value = selectedWakePhrase.lowercase(),
            onClick = { showWakePhrasePicker = true }
        )
        HairlineDivider()

        SettingsActionRow(
            label = "memory",
            value = if (memoryEnabled) "on" else "off",
            onClick = onOpenMemory
        )
        HairlineDivider()

        SettingsActionRow(
            label = "SOUL.md",
            value = "edit",
            onClick = onOpenSoul
        )
        HairlineDivider()
        SettingsActionRow("agent workspace", "files") { onOpenWorkspace() }
        HairlineDivider()

        SettingsActionRow("language", selectedLanguage.lowercase()) { showLanguagePicker = true }
        HairlineDivider()
        SettingsActionRow("answer length", answerStyle) { showAnswerPicker = true }
        HairlineDivider()
        SettingsActionRow("Termux shell", "setup") { onOpenTermux() }
        HairlineDivider()
        SettingsActionRow("Linux desktop", "pair") { onOpenLinuxDesktop() }
        HairlineDivider()
        SettingsActionRow("SSH command line", "pair") { onOpenSshRemote() }
        HairlineDivider()

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) { onToggleWakeWord(!wakeWordEnabled) }
                .padding(vertical = 22.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "wake word",
                style = JarvisTypography.bodyLight,
                color = palette.primary
            )
            MonochromeSwitch(
                checked = wakeWordEnabled,
                onCheckedChange = onToggleWakeWord
            )
        }
        HairlineDivider()

        // Row 4 - theme
        SettingsActionRow(
            label = "theme",
            value = if (isDarkTheme) "black" else "white",
            onClick = { onToggleTheme(!isDarkTheme) }
        )
        HairlineDivider()

        // Row 5 - phone control
        SettingsActionRow(
            label = "phone control",
            value = if (accessibilityOn) "on" else "off",
            onClick = onOpenPhoneControlExplainer
        )
        HairlineDivider()
    }

    if (showWakePhrasePicker) {
        AlertDialog(
            onDismissRequest = { showWakePhrasePicker = false },
            title = { Text("choose wake phrase") },
            text = {
                Column {
                    listOf("Hey Forge").forEach { phrase ->
                        TextButton(
                            onClick = {
                                onSelectWakePhrase(phrase)
                                showWakePhrasePicker = false
                            }
                        ) {
                            Text(
                                text = if (phrase == selectedWakePhrase) "$phrase  ✓" else phrase,
                                color = palette.primary
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showWakePhrasePicker = false }) {
                    Text("close", color = palette.secondary)
                }
            }
        )
    }

    if (showLanguagePicker) {
        ChoiceDialog(
            title = "reply language",
            choices = listOf("auto", "Hindi", "English", "Hinglish"),
            selected = selectedLanguage,
            onChoose = { onSelectLanguage(it); showLanguagePicker = false },
            onDismiss = { showLanguagePicker = false }
        )
    }
    if (showAnswerPicker) {
        ChoiceDialog(
            title = "answer length",
            choices = listOf("short", "detailed"),
            selected = answerStyle,
            onChoose = { onSelectAnswerStyle(it); showAnswerPicker = false },
            onDismiss = { showAnswerPicker = false }
        )
    }
}

@Composable
private fun ChoiceDialog(
    title: String,
    choices: List<String>,
    selected: String,
    onChoose: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val palette = LocalJarvisPalette.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                choices.forEach { choice ->
                    TextButton(onClick = { onChoose(choice) }) {
                        Text(if (choice.equals(selected, true)) "$choice  ✓" else choice, color = palette.primary)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("close", color = palette.secondary) } }
    )
}

@Composable
private fun SettingsActionRow(
    label: String,
    value: String,
    onClick: () -> Unit
) {
    val palette = LocalJarvisPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            )
            .padding(vertical = 22.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = JarvisTypography.bodyLight,
            color = palette.primary
        )
        Text(
            text = value,
            style = JarvisTypography.statusMono,
            color = palette.secondary
        )
    }
}
