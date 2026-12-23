package com.example.phoneagent

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.enableEdgeToEdge
import androidx.core.content.ContextCompat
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { AppTheme { Root() } }
    }
}

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val ctx = LocalContext.current
    val scheme = if (dark) {
        darkColorScheme(
            primary = Color(0xFFFF4057), onPrimary = Color(0xFF25070D),
            primaryContainer = Color(0xFF6E1727), onPrimaryContainer = Color(0xFFFFD9DE),
            secondary = Color(0xFFE9AAB3), onSecondary = Color(0xFF3A1018),
            background = Color(0xFF09090B), onBackground = Color(0xFFF5EEF0),
            surface = Color(0xFF111115), onSurface = Color(0xFFF5EEF0),
            surfaceVariant = Color(0xFF292328), onSurfaceVariant = Color(0xFFD3C3C8),
        )
    } else {
        lightColorScheme(
            primary = Color(0xFFB4233B), onPrimary = Color.White,
            primaryContainer = Color(0xFFFFDDE2), onPrimaryContainer = Color(0xFF40000D),
            secondary = Color(0xFF78565D), onSecondary = Color.White,
            background = Color(0xFFFFFBFA), surface = Color(0xFFFFFBFA),
            surfaceVariant = Color(0xFFF4E7E9),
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
    val rev by Store.rev.collectAsState()
    val ready = remember(rev) { Store.ready() }
    val screenSharing = remember(rev) { Store.screenSharingEnabled }
    val label = remember(rev) { Store.modelLabel() }
    var input by remember { mutableStateOf("") }
    var confirmClear by remember { mutableStateOf(false) }
    var callPermissionGranted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED)
    }
    val callPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        callPermissionGranted = it
    }
    val list = rememberLazyListState()
    LaunchedEffect(msgs.size) { if (msgs.isNotEmpty()) list.animateScrollToItem(msgs.lastIndex) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Phone Agent", fontWeight = FontWeight.SemiBold)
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
                Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.Bottom) {
                    OutlinedTextField(
                        value = input,
                        onValueChange = { input = it },
                        modifier = Modifier.weight(1f),
                        placeholder = { Text("Ask your phone to do something…") },
                        shape = RoundedCornerShape(24.dp),
                        maxLines = 4,
                        enabled = !running,
                    )
                    Spacer(Modifier.width(8.dp))
                    if (running) {
                        FilledIconButton(
                            onClick = { Agent.stop() },
                            colors = IconButtonDefaults.filledIconButtonColors(containerColor = MaterialTheme.colorScheme.error),
                        ) { Icon(Icons.Filled.Stop, "Stop") }
                    } else {
                        FilledIconButton(
                            onClick = { val t = input.trim(); if (t.isNotEmpty()) { input = ""; Agent.start(t) } },
                            enabled = input.isNotBlank(),
                        ) { Icon(Icons.AutoMirrored.Filled.Send, "Send") }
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
            if (!connected) {
                SetupCard(
                    "Enable phone-control access",
                    "Step 1: open Phone Agent app info. On Android 13+, tap ⋮ → Allow restricted settings. Step 2: return here, open Accessibility settings and switch Phone Agent on. Android requires you to approve this manually; the app cannot grant itself access. You can still ask ordinary questions without this permission.",
                    "Open app info",
                    onClick = {
                        val appInfo = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                            data = Uri.fromParts("package", ctx.packageName, null)
                        }
                        ctx.startActivity(appInfo)
                    },
                    secondaryButton = "Open accessibility settings",
                    onSecondaryClick = { ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                )
            }
            if (!ready) {
                SetupCard("Connect an AI model", "Pick a model and paste your own API key.", "Open settings", onSettings)
            }
            if (ready && !screenSharing) {
                SetupCard(
                    "Allow screen text sharing",
                    "Phone Agent needs your permission to send on-screen text to the AI endpoint selected in Settings. No phone-control task will start until you enable this.",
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
            Row(Modifier.padding(12.dp)) {
                Icon(Icons.Filled.Error, null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Text(m.text)
            }
        }
        Role.INFO -> Text(
            m.text, Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
            style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant,
        )
    }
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
    var steps by remember { mutableIntStateOf(Store.maxSteps) }
    var approval by remember { mutableIntStateOf(Store.approval) }
    var testing by remember { mutableStateOf(false) }
    var testMsg by remember { mutableStateOf("") }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text("Settings") },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
        )
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).navigationBarsPadding().imePadding()) {
            SectionTitle("AI model")
            PRESETS.forEachIndexed { i, p ->
                RadioRow(preset == i, p.label, p.hint) { Store.preset = i; preset = i; testMsg = "" }
            }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = model, onValueChange = { model = it; Store.model = it },
                label = { Text("Model ID") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                supportingText = { Text("Any model ID your provider supports. Pick one that accepts images if screenshots are on.") },
            )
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
            SectionTitle("Privacy and screen access")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Allow screen text to be sent to this AI provider")
                    Text("Required for phone control. Consent is saved for this endpoint only and can be withdrawn here.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
            Text("Maximum steps per task: $steps")
            Slider(value = steps.toFloat(), onValueChange = { steps = it.toInt(); Store.maxSteps = steps }, valueRange = 10f..60f)

            SectionTitle("Approvals")
            RadioRow(approval == 0, "Smart (recommended)", "Ask before payments, deleting, sending, sharing, calls and security changes") { approval = 0; Store.approval = 0 }
            RadioRow(approval == 1, "Ask before every tap and keystroke", "Slowest, safest") { approval = 1; Store.approval = 1 }

            MemorySection()
            DiagnosticsSection()
            DataSection { key = "" }
            SectionTitle("Permissions")
            OutlinedButton(onClick = { ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }) { Text("Accessibility settings") }
            Spacer(Modifier.height(16.dp))
            Text(
                "Privacy: Phone Agent sends screen text only after you enable sharing for the selected endpoint. Screenshots are a separate optional setting and are off by default. Password fields are blocked. Disable screen sharing here to stop new tasks from sending screen content.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(32.dp))
        }
    }
}
