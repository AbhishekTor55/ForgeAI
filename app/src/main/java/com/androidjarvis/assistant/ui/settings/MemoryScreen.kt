package com.androidjarvis.assistant.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.androidjarvis.assistant.data.MemoryEntry
import com.androidjarvis.assistant.ui.theme.JarvisTypography
import com.androidjarvis.assistant.ui.theme.LocalJarvisPalette

@Composable
fun MemoryScreen(
    enabled: Boolean,
    entries: List<MemoryEntry>,
    onEnabledChanged: (Boolean) -> Unit,
    onTogglePinned: (MemoryEntry) -> Unit,
    onDelete: (MemoryEntry) -> Unit,
    onClear: () -> Unit,
    onBack: () -> Unit
) {
    val palette = LocalJarvisPalette.current
    var visibleEntries by remember(entries) { mutableStateOf(entries) }
    var query by remember { mutableStateOf("") }

    Column(
        modifier = Modifier.fillMaxSize().background(palette.background)
            .verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 12.dp)
    ) {
        SettingsTopBar(title = "memory", backLabel = "back", onBack = onBack)
        Spacer(Modifier.height(12.dp))
        Text(
            "Keep your conversation history between sessions. Forge can use it to continue where you left off.",
            style = JarvisTypography.bodyLight, color = palette.secondary
        )
        Spacer(Modifier.height(18.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("permanent memory", style = JarvisTypography.bodyLight, color = palette.primary)
            MonochromeSwitch(checked = enabled, onCheckedChange = onEnabledChanged)
        }
        Text(
            "Saved locally in encrypted app storage. Recent transcript is sent to Gemini as context when memory is on.",
            style = JarvisTypography.bodyLight, color = palette.secondary
        )
        Spacer(Modifier.height(20.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("transcript and memory", style = JarvisTypography.statusMono, color = palette.primary)
            TextButton(onClick = {
                onClear()
                visibleEntries = emptyList()
            }) { Text("clear", color = palette.secondary) }
        }
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("search transcript and memory") }
        )
        val filteredEntries = visibleEntries.filter {
            query.isBlank() || it.text.contains(query.trim(), ignoreCase = true) || it.role.contains(query.trim(), ignoreCase = true)
        }
        if (filteredEntries.isEmpty()) {
            Text("Nothing saved yet.", style = JarvisTypography.bodyLight, color = palette.secondary)
        } else {
            filteredEntries.asReversed().forEach { entry ->
                HairlineDivider()
                Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                    Text("${entry.role}: ${entry.text}", style = JarvisTypography.bodyLight, color = palette.primary)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = {
                            onTogglePinned(entry)
                            visibleEntries = visibleEntries.map {
                                if (it.timestampMs == entry.timestampMs && it.role == entry.role && it.text == entry.text) it.copy(pinned = !it.pinned) else it
                            }
                        }) { Text(if (entry.pinned) "unpin" else "pin", color = palette.secondary) }
                        TextButton(onClick = {
                            onDelete(entry)
                            visibleEntries = visibleEntries.filterNot {
                                it.timestampMs == entry.timestampMs && it.role == entry.role && it.text == entry.text
                            }
                        }) { Text("delete", color = palette.secondary) }
                    }
                }
            }
        }
    }
}
