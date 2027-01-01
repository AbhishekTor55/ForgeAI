package com.androidjarvis.assistant.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.androidjarvis.assistant.data.PayalWorkspaceStore
import com.androidjarvis.assistant.ui.theme.JarvisTypography
import com.androidjarvis.assistant.ui.theme.LocalJarvisPalette

@Composable
fun WorkspaceFilesScreen(store: PayalWorkspaceStore, onBack: () -> Unit) {
    val palette = LocalJarvisPalette.current
    var selectedFile by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier.fillMaxSize().background(palette.background)
            .verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 12.dp)
    ) {
        SettingsTopBar(
            title = selectedFile ?: "agent workspace",
            backLabel = if (selectedFile == null) "back" else "files",
            onBack = { if (selectedFile == null) onBack() else selectedFile = null }
        )
        if (selectedFile == null) {
            Text(
                "These private Markdown files shape Forge's identity, rules and memory. Daily notes are saved automatically when memory is on.",
                style = JarvisTypography.bodyLight, color = palette.secondary
            )
            Spacer(Modifier.height(16.dp))
            store.files().forEach { name ->
                HairlineDivider()
                Column(
                    Modifier.fillMaxWidth().clickable { selectedFile = name }
                        .padding(vertical = 14.dp)
                ) {
                    Text(name, style = JarvisTypography.bodyLight, color = palette.primary)
                    Text(
                        if (name.startsWith("memory/")) "automatic daily notes · view only" else "tap to edit",
                        style = JarvisTypography.statusMono, color = palette.secondary
                    )
                }
            }
        } else {
            key(selectedFile) {
                WorkspaceFileEditor(store, selectedFile!!)
            }
        }
    }
}

@Composable
private fun WorkspaceFileEditor(store: PayalWorkspaceStore, name: String) {
    val palette = LocalJarvisPalette.current
    val isDailyNote = name.startsWith("memory/")
    var text by remember(name) { mutableStateOf(runCatching { store.read(name) }.getOrDefault("")) }
    var saved by remember(name) { mutableStateOf(false) }
    Text(
        if (isDailyNote) "Automatically captured conversation notes." else "Changes are loaded when the next voice session starts.",
        style = JarvisTypography.bodyLight, color = palette.secondary
    )
    Spacer(Modifier.height(14.dp))
    OutlinedTextField(
        value = text,
        onValueChange = { text = it.take(20_000); saved = false },
        modifier = Modifier.fillMaxWidth().height(380.dp),
        label = { Text(name) },
        minLines = 12,
        readOnly = isDailyNote
    )
    if (!isDailyNote) {
        Spacer(Modifier.height(12.dp))
        Button(onClick = { store.write(name, text); saved = true }) {
            Text(if (saved) "saved" else "save $name")
        }
    }
}
