package com.androidjarvis.assistant.ui.settings

import androidx.compose.foundation.background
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.androidjarvis.assistant.data.SoulFileStore
import com.androidjarvis.assistant.ui.theme.JarvisTypography
import com.androidjarvis.assistant.ui.theme.LocalJarvisPalette

@Composable
fun SoulEditorScreen(store: SoulFileStore, onBack: () -> Unit) {
    val palette = LocalJarvisPalette.current
    var text by remember { mutableStateOf(runCatching { store.read() }.getOrDefault("")) }
    var saved by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier.fillMaxSize().background(palette.background)
            .verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 12.dp)
    ) {
        SettingsTopBar(title = "SOUL.md", backLabel = "back", onBack = onBack)
        Text(
            "Edit Forge's personality and response style. This text is added to the assistant instructions.",
            style = JarvisTypography.bodyLight, color = palette.secondary
        )
        Spacer(Modifier.height(16.dp))
        OutlinedTextField(
            value = text,
            onValueChange = { text = it.take(12_000); saved = false },
            modifier = Modifier.fillMaxWidth().height(360.dp),
            label = { Text("SOUL.md") },
            minLines = 12
        )
        Spacer(Modifier.height(12.dp))
        Button(onClick = {
            store.write(text)
            text = store.read()
            saved = true
        }) { Text(if (saved) "saved" else "save SOUL.md") }
    }
}
