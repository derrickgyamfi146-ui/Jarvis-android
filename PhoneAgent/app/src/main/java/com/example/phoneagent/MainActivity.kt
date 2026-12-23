package com.example.phoneagent

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.provider.OpenableColumns
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.enableEdgeToEdge
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material3.AlertDialog
import androidx.compose.ui.window.Dialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale

private fun readAgentAttachment(context: android.content.Context, uri: Uri): AgentAttachment {
    val mime = context.contentResolver.getType(uri) ?: "application/octet-stream"
    val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
    } ?: "attached-file"
    val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            total += n
            require(total <= 12 * 1024 * 1024) { "File is larger than 12 MB." }
            output.write(buffer, 0, n)
        }
        output.toByteArray()
    } ?: throw IllegalStateException("Could not open this file.")
    val image = if (mime.startsWith("image/")) {
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        if (bitmap != null) {
            val jpeg = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, 88, jpeg)
            bitmap.recycle()
            Base64.encodeToString(jpeg.toByteArray(), Base64.NO_WRAP)
        } else null
    } else null
    val isText = mime.startsWith("text/") || mime in setOf("application/json", "application/xml") ||
        name.substringAfterLast('.', "").lowercase() in setOf("txt", "md", "csv", "json", "xml", "html", "log")
    val text = if (isText) bytes.toString(Charsets.UTF_8).take(24000) else null
    return AgentAttachment(uri.toString(), name, mime, image, text)
}

private fun saveCameraImage(context: android.content.Context, bitmap: Bitmap): AgentAttachment {
    val file = File(context.cacheDir, "phone-agent-camera-${System.currentTimeMillis()}.jpg")
    file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
    val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
    val bytes = file.readBytes()
    return AgentAttachment(uri.toString(), file.name, "image/jpeg", Base64.encodeToString(bytes, Base64.NO_WRAP), null)
}
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AgentKeepAliveService.start(this)
        enableEdgeToEdge()
        setContent { AppTheme { Root() } }
    }
}

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val settingsRevision by Store.rev.collectAsState()
    val dark = when (Store.appearance) { "dark" -> true; "light" -> false; else -> isSystemInDarkTheme() }
    val ctx = LocalContext.current
    val scheme = if (dark) {
        darkColorScheme(
            primary = Color(0xFF69C18D), onPrimary = Color(0xFF082A1A), primaryContainer = Color(0xFF164B32), onPrimaryContainer = Color(0xFFDDF5E5),
            secondary = Color(0xFF8CB9F2), onSecondary = Color(0xFF142B4A), tertiary = Color(0xFFB9A0F4), onTertiary = Color(0xFF2D1D4C),
            background = Color(0xFF101A16), onBackground = Color(0xFFEAF3EC), surface = Color(0xFF17231D), onSurface = Color(0xFFEAF3EC),
            surfaceVariant = Color(0xFF26372E), onSurfaceVariant = Color(0xFFBDCEC2), error = Color(0xFFF0C66D), onError = Color(0xFF302407), errorContainer = Color(0xFF4B3A17), onErrorContainer = Color(0xFFFFE9B0),
        )
    } else {
        lightColorScheme(
            primary = Color(0xFF145C3D), onPrimary = Color.White, primaryContainer = Color(0xFFDCEFE3), onPrimaryContainer = Color(0xFF123D2A),
            secondary = Color(0xFF356BB4), onSecondary = Color.White, tertiary = Color(0xFF7253A6), onTertiary = Color.White,
            background = Color(0xFFF5F8F4), onBackground = Color(0xFF17231B), surface = Color(0xFFFBFCF9), onSurface = Color(0xFF17231B),
            surfaceVariant = Color(0xFFE7EEE7), onSurfaceVariant = Color(0xFF53645A), error = Color(0xFF916000), onError = Color.White, errorContainer = Color(0xFFFFF0C8), onErrorContainer = Color(0xFF513600),
        )
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

@Composable
fun Root() {
    var settings by remember { mutableStateOf(false) }
    BackHandler(settings) { settings = false }
    if (settings) SettingsScreen { settings = false } else ChatScreen { settings = true }
}

// ---------------------------------------------------------------- chat

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(onSettings: () -> Unit) {
    val ctx = LocalContext.current
    val msgs by Agent.messages.collectAsState()
    val running by Agent.running.collectAsState()
    val connected by AgentService.connected.collectAsState()
    val accessibilityEnabled by AgentService.accessibilityEnabled.collectAsState()
    val rev by Store.rev.collectAsState()
    val ready = remember(rev) { Store.ready() }
    val screenSharing = remember(rev) { Store.screenSharingEnabled }
    val label = remember(rev) { Store.modelLabel() }
    var input by remember { mutableStateOf("") }
    var attachment by remember { mutableStateOf<AgentAttachment?>(null) }
    var attachmentNotice by remember { mutableStateOf("") }
    var showAttachmentOptions by remember { mutableStateOf(false) }
    var attachmentPreview by remember { mutableStateOf<Bitmap?>(null) }
    val attachmentPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try {
                ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) {}
            try {
                val rawPicked = readAgentAttachment(ctx, uri)
                val selected = Store.savedModelOptions().firstOrNull { it.id == Store.model }
                val supportsImages = selected?.images ?: (Store.protocol == Protocol.ANTHROPIC || Store.model.contains("gemini", true))
                val picked = if (rawPicked.imageB64 != null && !supportsImages) rawPicked.copy(imageB64 = null) else rawPicked
                attachment = picked
                attachmentPreview = if (picked.mime.startsWith("image/")) ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) } else null
                Store.pendingAttachmentUri = picked.uri
                Store.pendingAttachmentMime = picked.mime
                Store.pendingAttachmentName = picked.name
                attachmentNotice = when {
                    rawPicked.imageB64 != null && !supportsImages -> "The selected model does not support image input. The photo will not be sent to the AI, but can be shared to WhatsApp."
                    picked.imageB64 != null -> "Image preview attached. It will be sent with your next message."
                    picked.textContent != null -> "Text file attached. Its readable text will be sent with your next message."
                    else -> "File attached. This model integration cannot read this media/document type, but the file can be shared to WhatsApp."
                }
            } catch (e: Exception) { attachmentNotice = e.message ?: "Could not attach that file." }
        }
    }
    val cameraPicker = rememberLauncherForActivityResult(ActivityResultContracts.TakePicturePreview()) { bitmap ->
        if (bitmap != null) {
            try {
                val rawPicked = saveCameraImage(ctx, bitmap)
                val selected = Store.savedModelOptions().firstOrNull { it.id == Store.model }
                val supportsImages = selected?.images ?: Store.model.contains("gemini", true)
                val picked = if (!supportsImages) rawPicked.copy(imageB64 = null) else rawPicked
                attachment = picked
                attachmentPreview = bitmap
                Store.pendingAttachmentUri = picked.uri
                Store.pendingAttachmentMime = picked.mime
                Store.pendingAttachmentName = picked.name
                attachmentNotice = if (picked.imageB64 == null) "The selected model does not advertise image input. This photo can still be shared to WhatsApp." else "Camera photo attached. It will be sent with your next message."
            } catch (e: Exception) { attachmentNotice = e.message ?: "Could not attach camera photo." }
        }
    }
    var confirmClear by remember { mutableStateOf(false) }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) cameraPicker.launch(null) else attachmentNotice = "Camera permission is needed to take a photo."
    }
    val notifyPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) { if (Build.VERSION.SDK_INT >= 33) notifyPermission.launch(Manifest.permission.POST_NOTIFICATIONS) }
    var callPermissionGranted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED)
    }
    val callPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        callPermissionGranted = it
    }
    var recordAudioGranted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
    }
    var listening by remember { mutableStateOf(false) }
    var transcript by remember { mutableStateOf("") }
    val speechRecognizer = remember(ctx) {
        if (SpeechRecognizer.isRecognitionAvailable(ctx)) SpeechRecognizer.createSpeechRecognizer(ctx) else null
    }
    DisposableEffect(speechRecognizer) {
        onDispose { speechRecognizer?.destroy() }
    }
    val speechListener = remember(speechRecognizer) {
        object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { listening = true }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { listening = false }
            override fun onError(error: Int) { listening = false; transcript = "Speech recognition failed. Try again." }
            override fun onResults(results: Bundle?) {
                listening = false
                val heard = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                if (heard.isNotBlank()) { input = heard; transcript = "Heard: $heard" }
            }
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        }
    }
    LaunchedEffect(speechRecognizer) { speechRecognizer?.setRecognitionListener(speechListener) }
    val micPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        recordAudioGranted = it
        if (it) {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            }
            speechRecognizer?.startListening(intent)
        }
    }
    val ttsReady = remember { mutableStateOf(false) }
    val tts = remember(ctx) {
        TextToSpeech(ctx) { status ->
            ttsReady.value = status == TextToSpeech.SUCCESS
        }.apply { language = Locale.US }
    }
    DisposableEffect(tts) { onDispose { tts.stop(); tts.shutdown() } }
    val speakReplies = remember(rev) { Store.speakReplies }
    LaunchedEffect(msgs.lastOrNull()?.id, speakReplies, ttsReady.value) {
        val last = msgs.lastOrNull()
        if (last?.role == Role.FINAL && speakReplies && ttsReady.value) {
            tts.setSpeechRate(Store.voiceSpeed)
            tts.speak(last.text, TextToSpeech.QUEUE_FLUSH, null, "phone-agent-reply-${last.id}")
        }
    }
    val list = rememberLazyListState()
    LaunchedEffect(ctx) {
        while (true) {
            AgentService.refreshStatus(ctx)
            delay(1000)
        }
    }
    LaunchedEffect(msgs.size) { if (msgs.isNotEmpty()) list.animateScrollToItem(msgs.lastIndex) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(Store.assistantName, fontWeight = FontWeight.SemiBold)
                        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                actions = {
                    IconButton(onClick = { Agent.stop() }, enabled = running) {
                        Icon(Icons.Filled.Stop, "Stop task")
                    }
                    if (msgs.isNotEmpty() && !running) {
                        IconButton(onClick = { confirmClear = true }) { Icon(Icons.Outlined.DeleteSweep, "Clear chat") }
                    }
                    IconButton(onClick = onSettings) { Icon(Icons.Outlined.Settings, "Settings") }
                },
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp, modifier = Modifier.navigationBarsPadding().imePadding()) {
                Column(Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
                    if (attachment != null) {
                        Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            attachmentPreview?.let { Image(bitmap = it.asImageBitmap(), contentDescription = "Attachment preview", modifier = Modifier.size(56.dp), contentScale = ContentScale.Crop) }
                            if (attachmentPreview == null) Icon(Icons.Filled.AttachFile, null, tint = MaterialTheme.colorScheme.primary)
                            Column(Modifier.weight(1f).padding(horizontal = 6.dp)) {
                                Text(attachment!!.name, style = MaterialTheme.typography.labelMedium, maxLines = 1)
                                Text(attachmentNotice, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
                            }
                            IconButton(onClick = { attachment = null; attachmentPreview = null; attachmentNotice = ""; Store.pendingAttachmentUri = ""; Store.pendingAttachmentMime = ""; Store.pendingAttachmentName = "" }) { Icon(Icons.Filled.Close, "Remove attachment") }
                        }
                    } else if (attachmentNotice.isNotBlank()) {
                        Text(attachmentNotice, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(value = input, onValueChange = { input = it }, modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("Ask your assistant…") }, shape = RoundedCornerShape(22.dp), minLines = 1, maxLines = 5, enabled = !running)
                    if (transcript.isNotBlank()) Text(transcript, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(enabled = !running, onClick = { showAttachmentOptions = true }) { Icon(Icons.Filled.Add, "Add attachment or camera") }
                    Spacer(Modifier.weight(1f))
                    FilledIconButton(
                        enabled = !running && speechRecognizer != null,
                        onClick = {
                            WakeWord.holdUntil = android.os.SystemClock.uptimeMillis() + 15_000
                            if (listening) speechRecognizer?.stopListening()
                            else if (!recordAudioGranted) micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            else {
                                transcript = "Listening…"
                                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
                                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
                                }
                                speechRecognizer?.startListening(intent)
                            }
                        },
                    ) { Icon(if (listening) Icons.Filled.MicOff else Icons.Filled.Mic, if (listening) "Stop listening" else "Speak") }
                    Spacer(Modifier.width(6.dp))
                    if (running) {
                        FilledIconButton(
                            onClick = { Agent.stop() },
                            colors = IconButtonDefaults.filledIconButtonColors(containerColor = MaterialTheme.colorScheme.error),
                        ) { Icon(Icons.Filled.Stop, "Stop") }
                    } else {
                        FilledIconButton(
                            onClick = { val t = input.trim(); if (t.isNotEmpty() || attachment != null) { input = ""; Agent.start(t.ifBlank { "Please inspect the attached file." }, attachment); attachment = null; attachmentPreview = null; attachmentNotice = "" } },
                            enabled = input.isNotBlank() || attachment != null,
                        ) { Icon(Icons.AutoMirrored.Filled.Send, "Send") }
                    }
                    }
                    }
                }
            }
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (!callPermissionGranted) {
                SetupCard(
                    "Enable direct phone calls",
                    "Android requires this one-time system permission before Phone Agent can place calls directly. Grant it here; calls will then use ACTION_CALL without opening the dialer.",
                    "Grant call permission",
                    onClick = { callPermissionLauncher.launch(Manifest.permission.CALL_PHONE) },
                )
            }
            if (!accessibilityEnabled || !connected) {
                SetupCard(
                    "Accessibility is off or disconnected",
                    "Phone Agent needs its Accessibility service to control apps. Enable it in Android settings, then return here.",
                    "Enable Accessibility",
                    onClick = { ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                )
            }
            if (!ready) {
                SetupCard("Connect an AI model", "Pick a model and paste your own API key.", "Open settings", onSettings)
            }
            if (ready && !screenSharing) {
                SetupCard(
                    "Allow screen text sharing",
                    "Screen text stays private while this is off. Direct actions that do not need screen content, such as opening an installed app, can still work.",
                    "Review privacy settings",
                    onSettings,
                )
            }
            if (msgs.isEmpty()) {
                EmptyState { input = it }
            } else {
                LazyColumn(
                    state = list,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(14.dp),
                ) { items(msgs, key = { it.id }) { MsgRow(it) } }
            }
        }
    }
    if (showAttachmentOptions) {
        AlertDialog(
            onDismissRequest = { showAttachmentOptions = false },
            title = { Text("Add to message") },
            text = { Text("Choose a file or take a new photo.") },
            confirmButton = {
                TextButton(onClick = { showAttachmentOptions = false; attachmentPicker.launch(arrayOf("*/*")) }) { Text("Choose file") }
            },
            dismissButton = {
                TextButton(onClick = { showAttachmentOptions = false; if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) cameraPicker.launch(null) else cameraPermission.launch(Manifest.permission.CAMERA) }) { Text("Camera") }
            },
        )
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear chat history?") },
            text = { Text("This permanently removes the saved conversation from this phone.") },
            confirmButton = { TextButton(onClick = { Agent.clear(); confirmClear = false }) { Text("Clear chat") } },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
        )
    }
}

@Composable
fun SetupCard(
    title: String,
    body: String,
    button: String,
    onClick: () -> Unit,
    secondaryButton: String? = null,
    onSecondaryClick: (() -> Unit)? = null,
) {
    Card(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text(body, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onClick) { Text(button) }
                if (secondaryButton != null && onSecondaryClick != null) {
                    OutlinedButton(onClick = onSecondaryClick) { Text(secondaryButton) }
                }
            }
        }
    }
}

@Composable
fun EmptyState(onPick: (String) -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(Icons.Filled.AutoAwesome, null, Modifier.size(44.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(12.dp))
        Text("What should I do?", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(4.dp))
        Text(
            "I can read the screen, tap, scroll, type and switch apps. Every action is logged, and Stop is always available.",
            textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(20.dp))
        listOf(
            "Set an alarm for 7:30 tomorrow morning",
            "Turn on Do Not Disturb",
            "Navigate to the nearest pharmacy",
            "Search the web for today's weather and tell me",
            "Open my gallery and show the latest photo",
        ).forEach {
            AssistChip(onClick = { onPick(it) }, label = { Text(it) }, modifier = Modifier.padding(vertical = 2.dp))
        }
    }
}

@Composable
fun MsgRow(m: ChatMsg) {
    val cs = MaterialTheme.colorScheme
    when (m.role) {
        Role.USER -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Surface(
                color = cs.primary, contentColor = cs.onPrimary,
                shape = RoundedCornerShape(20.dp, 20.dp, 4.dp, 20.dp),
                modifier = Modifier.widthIn(max = 300.dp),
            ) { Text(m.text, Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) }
        }
        Role.STEP -> Row(Modifier.fillMaxWidth()) {
            Icon(Icons.Outlined.TouchApp, null, Modifier.padding(top = 2.dp).size(18.dp), tint = cs.primary)
            Spacer(Modifier.width(8.dp))
            Column {
                if (m.text.isNotBlank()) Text(m.text, style = MaterialTheme.typography.bodyMedium)
                Text(m.detail, style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant, fontFamily = FontFamily.Monospace)
            }
        }
        Role.PLAN -> Surface(color = cs.surfaceVariant, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp)) {
                Text("Plan", style = MaterialTheme.typography.labelMedium, color = cs.primary, fontWeight = FontWeight.Bold)
                if (m.text.isNotBlank()) Text(m.text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 2.dp))
                Text(m.detail, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
            }
        }
        Role.FINAL -> Surface(color = cs.secondaryContainer, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.padding(14.dp)) {
                Icon(Icons.Filled.CheckCircle, null, tint = cs.primary, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Text(m.text)
            }
        }
        Role.WARN -> Surface(color = cs.tertiaryContainer, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.padding(12.dp)) {
                Icon(Icons.Filled.Warning, null, tint = cs.tertiary, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Column {
                    Text(m.text, style = MaterialTheme.typography.bodyMedium)
                    if (m.detail.isNotBlank()) Text(m.detail, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        Role.ERROR -> Surface(color = cs.errorContainer, contentColor = cs.onErrorContainer, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
            var showDetails by remember(m.id) { mutableStateOf(false) }
            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.Top) {
                Icon(Icons.Filled.Error, null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(m.text)
                    if (m.detail.isNotBlank()) {
                        TextButton(onClick = { showDetails = !showDetails }, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                            Text(if (showDetails) "Hide details" else "Details")
                        }
                        if (showDetails) Text(m.detail, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                    }
                }
            }
        }
        Role.INFO -> Text(
            m.text, Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
            style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant,
        )
    }
}

@Composable
private fun PermissionStatusRow(title: String, description: String, enabled: Boolean, onOpen: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, fontWeight = FontWeight.Medium)
                Spacer(Modifier.width(8.dp))
                Text(if (enabled) "ON" else "OFF", color = if (enabled) Color(0xFF23866B) else MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
            }
            Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TextButton(onClick = onOpen) { Text(if (enabled) "Settings" else "Enable") }
    }
    HorizontalDivider()
}

private fun openAppPermissionSettings(ctx: android.content.Context) {
    try { ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + ctx.packageName))) }
    catch (_: Exception) { ctx.startActivity(Intent(Settings.ACTION_SETTINGS)) }
}

// ---------------------------------------------------------------- settings

@Composable
private fun RadioRow(selected: Boolean, title: String, sub: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = onClick)
        Column {
            Text(title)
            if (sub.isNotBlank()) Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun SectionTitle(t: String) {
    Text(t, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 20.dp, bottom = 6.dp))
}

@Composable
private fun ModelPickerDialog(options: List<ModelOption>, query: String, onQuery: (String) -> Unit, onChoose: (ModelOption) -> Unit, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                Text("Choose a model", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(value = query, onValueChange = onQuery, singleLine = true, modifier = Modifier.fillMaxWidth(), label = { Text("Search models") })
                Spacer(Modifier.height(8.dp))
                LazyColumn(Modifier.fillMaxWidth().height(390.dp)) {
                    items(options.filter { it.id.contains(query, true) || it.name.contains(query, true) }, key = { it.id }) { option ->
                        Column(Modifier.fillMaxWidth().clickable { onChoose(option) }.padding(vertical = 10.dp, horizontal = 4.dp)) {
                            Text(option.name, fontWeight = FontWeight.Medium)
                            Text(option.id, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (option.free) AssistChip(onClick = { onChoose(option) }, label = { Text("FREE") })
                                if (option.images) AssistChip(onClick = { onChoose(option) }, label = { Text("IMAGES") })
                            }
                        }
                        HorizontalDivider()
                    }
                }
                TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) { Text("Close") }
            }
        }
    }
}
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var preset by remember { mutableIntStateOf(Store.preset) }
    var base by remember(preset) { mutableStateOf(Store.baseUrl) }
    var model by remember(preset) { mutableStateOf(Store.model) }
    var key by remember(preset) { mutableStateOf(Store.apiKey) }
    var showKey by remember { mutableStateOf(false) }
    var vision by remember(preset, base) { mutableStateOf(Store.vision) }
    var screenSharing by remember(preset, base) { mutableStateOf(Store.screenSharingEnabled) }
    var testing by remember { mutableStateOf(false) }
    var testMsg by remember { mutableStateOf("") }
    var modelOptions by remember(preset) { mutableStateOf(Store.savedModelOptions()) }
    var modelPickerOpen by remember { mutableStateOf(false) }
    var modelSearch by remember { mutableStateOf("") }
    var modelsLoading by remember { mutableStateOf(false) }
    var modelListStatus by remember { mutableStateOf("Saved models available") }
    var assistantName by remember { mutableStateOf(Store.assistantName) }
    var personality by remember { mutableStateOf(Store.personality) }
    var replyLength by remember { mutableStateOf(Store.replyLength.toFloat()) }
    var voiceSpeed by remember { mutableStateOf(Store.voiceSpeed) }
    var appearance by remember { mutableStateOf(Store.appearance) }
    var wakeOn by remember { mutableStateOf(Store.wakeWord) }
    val wakeMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { wakeOn = it; Store.wakeWord = it }
    LaunchedEffect(preset) {
        modelsLoading = true
        modelListStatus = "Loading provider models…" 
        try {
            val loaded = ModelCatalog.load()
            modelOptions = loaded
            modelListStatus = if (loaded.isEmpty()) "No compatible models found." else "Showing compatible models · " + loaded.size
        } catch (_: Exception) {
            modelOptions = Store.savedModelOptions()
            modelListStatus = "Could not load models. Showing saved list."
        } finally { modelsLoading = false }
    }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text("Settings") },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
        )
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).navigationBarsPadding().imePadding()) {
            SectionTitle("Assistant")
            OutlinedTextField(value = assistantName, onValueChange = { assistantName = it; Store.assistantName = it }, label = { Text("Assistant name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Text("Personality", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp))
            listOf("professional", "casual", "friendly").forEach { tone -> RadioRow(personality == tone, tone.replaceFirstChar { it.uppercase() }, "", onClick = { personality = tone; Store.personality = tone }) }
            Text("Reply length", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp))
            Slider(value = replyLength, onValueChange = { replyLength = it; Store.replyLength = it.toInt() }, valueRange = 0f..2f, steps = 1)
            Text(listOf("Brief", "Balanced", "Detailed")[replyLength.toInt().coerceIn(0,2)], style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SectionTitle("AI model")
            PRESETS.forEachIndexed { i, p ->
                RadioRow(preset == i, p.label, p.hint) { Store.preset = i; preset = i; testMsg = "" }
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Selected model", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(model.ifBlank { "Choose a model" }, style = MaterialTheme.typography.bodyLarge)
                    Text(modelListStatus, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                OutlinedButton(onClick = { modelSearch = ""; modelPickerOpen = true }) { Text("Browse") }
                Spacer(Modifier.width(6.dp))
                OutlinedButton(enabled = !modelsLoading, onClick = {
                    modelsLoading = true
                    scope.launch {
                        try {
                            val loaded = ModelCatalog.load()
                            modelOptions = loaded
                            modelListStatus = if (loaded.isEmpty()) "No compatible models found." else "Updated · " + loaded.size + " compatible models"
                        } catch (_: Exception) {
                            modelOptions = Store.savedModelOptions()
                            modelListStatus = "Could not load models. Showing saved list."
                        } finally { modelsLoading = false }
                    }
                }) { Text(if (modelsLoading) "…" else "Refresh") }
            }
            Text("The list filters for agent-compatible models. FREE and IMAGES labels describe provider metadata.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(
                value = base, onValueChange = { base = it; Store.baseUrl = it },
                label = { Text("Base URL") }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                isError = UrlGuard.check(base) != null,
                supportingText = { UrlGuard.check(base)?.let { Text(it) } },
            )
            OutlinedTextField(
                value = key, onValueChange = { key = it; Store.apiKey = it },
                label = { Text(if (preset == CUSTOM_PRESET) "API key (optional)" else "Your API key") },
                singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showKey = !showKey }) {
                        Icon(if (showKey) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, "Show or hide key")
                    }
                },
                supportingText = { Text("Stored encrypted on this phone. Sent only to the provider above.") },
            )
            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(enabled = !testing && Store.ready(), onClick = {
                    testing = true; testMsg = ""
                    scope.launch {
                        testMsg = try {
                            "✓ Connected: " + Llm.complete("Reply with exactly: OK", "ping").take(40)
                        } catch (e: Exception) { "✗ " + (e.message ?: "failed") }
                        testing = false
                    }
                }) { Text(if (testing) "Testing…" else "Test connection") }
                Spacer(Modifier.width(12.dp))
                Text(testMsg, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            }

            HorizontalDivider(Modifier.padding(top = 16.dp))
            SectionTitle("Voice")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Read replies aloud")
                    Text("Use Android text-to-speech for Phone Agent's final replies.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = Store.speakReplies, onCheckedChange = { Store.speakReplies = it })
            }
            Text("Voice speed", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp))
            Slider(value = voiceSpeed, onValueChange = { voiceSpeed = it; Store.voiceSpeed = it }, valueRange = 0.7f..1.4f)
            Text("${(voiceSpeed * 100).toInt()}% speed", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Wake word")
                    Text("Say “Hey ${assistantName}” while the phone is unlocked. Uses more battery; some phones beep.", style = MaterialTheme.typography.bodySmall)
                }
                Switch(checked = wakeOn, onCheckedChange = {
                    if (it && ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) wakeMic.launch(Manifest.permission.RECORD_AUDIO)
                    else { wakeOn = it; Store.wakeWord = it }
                })
            }
            SectionTitle("Routines")
            RoutineSection()
            SectionTitle("Permissions")
            SectionTitle("Privacy and screen access")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Allow screen text to be sent to this AI provider")
                    Text("Optional for screen-aware tasks. Consent is saved for this endpoint only and can be withdrawn here.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = screenSharing, onCheckedChange = { screenSharing = it; Store.screenSharingEnabled = it })
            }
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Also send screenshots")
                    Text("Optional. Off by default; screenshots can contain private information.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = vision, enabled = screenSharing, onCheckedChange = { vision = it; Store.vision = it })
            }
            Spacer(Modifier.height(12.dp))
            SectionTitle("Task limits")
            Text("Maximum 25 actions per task. Stops after 2 identical failures.")
            Spacer(Modifier.height(8.dp))

            SectionTitle("Appearance")
            listOf("system" to "Follow phone", "light" to "Light", "dark" to "Dark").forEach { (value, label) -> RadioRow(appearance == value, label, "", onClick = { appearance = value; Store.appearance = value }) }
            MemorySection()
            DiagnosticsSection()
            DataSection { key = "" }
            SectionTitle("Permissions and setup")
            Text("Phone Agent uses these Android permissions only for the features described below. Tap Enable to open the relevant Android settings.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            var permissionRevision by remember { mutableIntStateOf(0) }
            LaunchedEffect(Unit) {
                while (true) {
                    delay(1200)
                    AgentService.refreshStatus(ctx)
                    permissionRevision++
                }
            }
            val currentPermissionRevision = permissionRevision
            val mediaGranted = if (Build.VERSION.SDK_INT >= 33) {
                ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_MEDIA_AUDIO) == PackageManager.PERMISSION_GRANTED
            } else ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
            val notificationGranted = Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            val appDetails = { openAppPermissionSettings(ctx) }
            PermissionStatusRow("Accessibility", "Lets the agent read visible controls and tap or type in apps.", AgentService.isAccessibilityEnabled(ctx)) { ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            PermissionStatusRow("Display over other apps", "Optional Android overlay access for apps that use standard system overlays. Phone Agent's accessibility-layer Stop control does not require this permission.", Settings.canDrawOverlays(ctx)) { ctx.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + ctx.packageName))) }
            PermissionStatusRow("Microphone", "Used when you press the microphone button or enable voice features.", ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED, appDetails)
            PermissionStatusRow("Camera", "Allows the app to capture a photo when you use the camera button.", ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED, appDetails)
            PermissionStatusRow("Photos, videos and audio", "Allows access to media on Android versions that require media permissions.", mediaGranted, appDetails)
            PermissionStatusRow("Notifications", "Allows visible task and listening notifications.", notificationGranted, appDetails)
            PermissionStatusRow("Notification access", "Required to reply to WhatsApp directly from a chat notification using Android's inline reply action. Enable Phone Agent on the next screen.", WhatsAppNotificationService.hasAccess(ctx)) {
                try { ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
                catch (_: Exception) { ctx.startActivity(Intent(Settings.ACTION_SETTINGS)) }
            }
            val batteryPower = ctx.getSystemService(android.os.PowerManager::class.java)
            val batteryExempt = batteryPower?.isIgnoringBatteryOptimizations(ctx.packageName) == true
            PermissionStatusRow("Battery optimisation exemption", "Allows Android to keep the background assistant and scheduled work running more reliably. Android may still limit work in some conditions.", batteryExempt) {
                try { ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + ctx.packageName))) }
                catch (_: Exception) { ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
            }
            PermissionStatusRow("Contacts", "Allows contact lookup when a feature needs the address book.", ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED, appDetails)
            PermissionStatusRow("Phone", "Allows direct calls when you explicitly ask the agent to call.", ContextCompat.checkSelfPermission(ctx, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED, appDetails)
            Spacer(Modifier.height(16.dp))
            Text(
                "Privacy: Phone Agent sends screen text only after you enable sharing for the selected endpoint. Screenshots are a separate optional setting and are off by default. Password fields are blocked. Disable screen sharing here to stop new tasks from sending screen content.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(32.dp))
        }
    }
    if (modelPickerOpen) {
        ModelPickerDialog(modelOptions, modelSearch, { modelSearch = it }, { chosen -> model = chosen.id; Store.model = chosen.id; modelPickerOpen = false }, { modelPickerOpen = false })
    }
}
