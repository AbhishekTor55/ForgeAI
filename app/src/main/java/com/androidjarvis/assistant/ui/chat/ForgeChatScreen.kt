package com.androidjarvis.assistant.ui.chat

import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.androidjarvis.assistant.data.ForgeChatMessage
import com.androidjarvis.assistant.data.ForgeChatSession
import com.androidjarvis.assistant.data.ForgeChatStore
import com.androidjarvis.assistant.live.GeminiChatClient
import com.androidjarvis.assistant.ui.theme.JarvisTypography
import com.androidjarvis.assistant.ui.theme.LocalJarvisPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ForgeChatScreen(
    store: ForgeChatStore,
    apiKey: String?,
    systemPrompt: String,
    isMorningGreetingDue: () -> Boolean,
    onMorningGreetingDelivered: () -> Unit,
    onBack: () -> Unit,
    onOpenLiveCamera: () -> Unit
) {
    val palette = LocalJarvisPalette.current
    val scope = rememberCoroutineScope()
    var currentSession by remember(store) { mutableStateOf(store.currentSession()) }
    val revision by store.revision.collectAsState()
    val messages = remember(store) {
        mutableStateListOf<ForgeChatMessage>().apply { addAll(store.all(currentSession.id)) }
    }
    val listState = rememberLazyListState()
    var draft by remember { mutableStateOf("") }
    var selectedImage by remember { mutableStateOf<String?>(null) }
    var sending by remember { mutableStateOf(false) }
    var sendingStatus by remember { mutableStateOf("") }
    var picking by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var showSessions by remember { mutableStateOf(false) }

    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            scope.launch {
                picking = true
                error = null
                val result = runCatching { withContext(Dispatchers.IO) { store.saveImage(uri) } }
                result.onSuccess { name ->
                    store.deleteImage(selectedImage)
                    selectedImage = name
                }.onFailure { error = it.message ?: "Could not read that photo" }
                picking = false
            }
        }
    }

    LaunchedEffect(messages.size, sending) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.lastIndex)
    }

    LaunchedEffect(revision, currentSession.id) {
        val sessionId = currentSession.id
        val latest = withContext(Dispatchers.IO) { store.all(sessionId) }
        messages.clear()
        messages.addAll(latest)
        currentSession = withContext(Dispatchers.IO) { store.session(sessionId) } ?: currentSession
    }

    fun sendMessage() {
        if (sending || picking || (draft.isBlank() && selectedImage == null)) return
        val key = apiKey?.takeIf { it.isNotBlank() }
        if (key == null) {
            error = "Add your Gemini API key in settings first."
            return
        }
        val userText = draft.trim()
        val imageName = selectedImage
        val sessionId = currentSession.id
        val firstReplyInSession = store.all(sessionId).none { it.role == "model" }
        val morningGreetingDue = firstReplyInSession && isMorningGreetingDue()
        val userMessage = store.add("user", userText, imageName, sessionId)
        messages.add(userMessage)
        currentSession = store.currentSession()
        draft = ""
        selectedImage = null
        error = null
        sendingStatus = "Forge is thinking…"
        sending = true
        scope.launch {
            try {
                val answer = withContext(Dispatchers.IO) {
                    GeminiChatClient().reply(
                        apiKey = key,
                        systemPrompt = systemPrompt,
                        history = store.all(sessionId),
                        store = store,
                        onStatus = { status -> scope.launch { sendingStatus = status } },
                        firstReplyInSession = firstReplyInSession,
                        morningGreetingDue = morningGreetingDue
                    )
                }
                if (morningGreetingDue) onMorningGreetingDelivered()
                val saved = withContext(Dispatchers.IO) { store.add("model", answer, sessionId = sessionId) }
                if (currentSession.id == sessionId) {
                    messages.add(saved)
                    currentSession = store.currentSession()
                }
            } catch (failure: Exception) {
                error = failure.message ?: "Could not reach Gemini. Check the network and try again."
            } finally {
                sending = false
                sendingStatus = ""
            }
        }
    }

    fun startNewChat() {
        if (sending || picking) return
        currentSession = store.newSession()
        messages.clear()
        messages.addAll(store.all(currentSession.id))
        draft = ""
        store.deleteImage(selectedImage)
        selectedImage = null
        error = null
    }

    fun switchChat(session: ForgeChatSession) {
        if (sending || picking) return
        currentSession = store.selectSession(session.id) ?: return
        messages.clear()
        messages.addAll(store.all(currentSession.id))
        draft = ""
        store.deleteImage(selectedImage)
        selectedImage = null
        error = null
        showSessions = false
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background)
            .imePadding()
            .padding(horizontal = 18.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            TextButton(onClick = onBack) { Text("back") }
            Text(
                text = if (currentSession.title == "New chat") "Forge chat" else currentSession.title,
                style = JarvisTypography.titleLight,
                color = palette.primary,
                maxLines = 1,
                modifier = Modifier.weight(1f).padding(horizontal = 4.dp)
            )
            TextButton(onClick = onOpenLiveCamera) { Text("live") }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            horizontalArrangement = Arrangement.End
        ) {
            TextButton(enabled = !sending && !picking, onClick = ::startNewChat) { Text("new chat") }
            TextButton(enabled = !sending && !picking, onClick = { showSessions = true }) { Text("history") }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (messages.isEmpty()) {
                item {
                    Text(
                        "Ask Forge anything, or attach a photo to ask about it. Chat history stays on this device.",
                        style = JarvisTypography.bodyLight,
                        color = palette.secondary,
                        modifier = Modifier.padding(top = 24.dp, bottom = 12.dp)
                    )
                }
            }
            items(messages, key = { it.id }) { message ->
                ChatBubble(message, store, Modifier.fillMaxWidth())
            }
            if (sending) item(key = "thinking") {
                Text(sendingStatus, color = palette.secondary, style = JarvisTypography.bodyLight)
            }
        }

        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = JarvisTypography.bodyLight) }

        val selectedPath = store.imagePath(selectedImage)
        if (selectedPath != null) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ChatPhoto(selectedPath, Modifier.size(width = 90.dp, height = 72.dp))
                Text("Photo attached", color = palette.secondary, modifier = Modifier.weight(1f).padding(horizontal = 12.dp))
                TextButton(onClick = { store.deleteImage(selectedImage); selectedImage = null }) { Text("remove") }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 10.dp),
            verticalAlignment = Alignment.Bottom
        ) {
            IconButton(
                enabled = !sending && !picking,
                onClick = {
                    photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                }
            ) { Text("＋", color = palette.primary) }
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("Message Forge") },
                maxLines = 4,
                enabled = !sending,
                shape = RoundedCornerShape(22.dp)
            )
            Spacer(Modifier.width(8.dp))
            Button(enabled = !sending && !picking, onClick = ::sendMessage) { Text("send") }
        }
    }

    if (showSessions) {
        AlertDialog(
            onDismissRequest = { showSessions = false },
            title = { Text("Chat sessions") },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    store.sessions().forEach { session ->
                        TextButton(onClick = { switchChat(session) }, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.fillMaxWidth()) {
                                Text(session.title, color = palette.primary, maxLines = 1)
                                Text(
                                    SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()).format(Date(session.updatedAt)),
                                    color = palette.secondary,
                                    style = JarvisTypography.statusMono
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showSessions = false }) { Text("close") } }
        )
    }
}

@Composable
private fun ChatBubble(message: ForgeChatMessage, store: ForgeChatStore, modifier: Modifier = Modifier) {
    val palette = LocalJarvisPalette.current
    val path = store.imagePath(message.imageName)
    val isUser = message.role == "user"
    Column(
        modifier = modifier,
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .background(if (isUser) palette.divider else palette.background, RoundedCornerShape(18.dp))
                .padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            if (path != null) ChatPhoto(path, Modifier.fillMaxWidth().height(190.dp))
            if (message.text.isNotBlank()) {
                if (path != null) Spacer(Modifier.height(8.dp))
                Text(message.text, style = JarvisTypography.bodyLight, color = palette.primary)
            }
        }
    }
}

@Composable
private fun ChatPhoto(path: String, modifier: Modifier = Modifier) {
    val bitmap = remember(path) { BitmapFactory.decodeFile(path)?.asImageBitmap() }
    if (bitmap != null) {
        Image(bitmap = bitmap, contentDescription = "Attached photo", contentScale = ContentScale.Crop, modifier = modifier)
    } else {
        Box(modifier.background(LocalJarvisPalette.current.divider), contentAlignment = Alignment.Center) {
            Text("photo unavailable", color = LocalJarvisPalette.current.secondary)
        }
    }
}
