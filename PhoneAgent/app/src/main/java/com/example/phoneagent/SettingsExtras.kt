package com.example.phoneagent

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

object Diagnostics {
    /** On-device self-test. Shows what works on THIS phone, since Android behaviour varies by version and maker. */
    suspend fun run(ctx: Context): String {
        val sb = StringBuilder()
        fun line(ok: Boolean?, s: String) {
            sb.append(if (ok == true) "✓ " else if (ok == false) "✗ " else "• ").append(s).append('\n')
        }
        line(null, "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}")
        val svc = AgentService.instance
        line(svc != null, "Accessibility service " + if (svc != null) "is running" else "is NOT running")
        line(Store.ready(), "Model configured: ${Store.modelLabel()}")
        val urlProblem = UrlGuard.check(Store.baseUrl)
        line(urlProblem == null, urlProblem ?: "Endpoint URL is secure")
        line(Llm.isOnline(), "Internet connection")
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        line(pm.isIgnoringBatteryOptimizations(ctx.packageName), "Exempt from battery optimization (recommended for long tasks)")
        if (svc != null) {
            svc.overlayStatus("Overlay test: you should see this bar", false)
            svc.overlayHide(3000)
            val snap = svc.snapshot()
            line(snap.elements.isNotEmpty(), "Screen readable: ${snap.elements.size} elements in ${snap.appLabel}")
            svc.shotW = 0
            val shot = svc.screenshotB64(snap)
            line(shot != null, "Screenshot capture" + if (shot != null) " (${svc.shotW}x${svc.shotH})" else "")
            kotlinx.coroutines.delay(300)
            line(!svc.overlayFailed(), "Floating bar and approval dialog can be drawn")
        }
        return sb.toString()
    }
}

@Composable
fun MemorySection() {
    var notes by remember { mutableStateOf(Memory.all()) }
    var draft by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    var pendingDelete by remember { mutableStateOf<Note?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    SectionTitle("Memory")
    Text(
        "Short notes the agent can use (saved only when you ask it to remember something, or add one here). Stored encrypted on this phone and sent to your AI provider when relevant. Never store passwords or codes.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    notes.forEach { n ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(n.text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            IconButton(onClick = { pendingDelete = n }) { Icon(Icons.Outlined.Delete, "Delete note") }
        }
    }
    Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = draft, onValueChange = { draft = it }, modifier = Modifier.weight(1f),
            singleLine = true, label = { Text("Add a note") },
        )
        Spacer(Modifier.width(8.dp))
        Button(onClick = { msg = Memory.add(draft); if (msg.startsWith("Saved")) draft = ""; notes = Memory.all() }, enabled = draft.isNotBlank()) { Text("Add") }
    }
    if (msg.isNotBlank() && !msg.startsWith("Saved")) Text(msg, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    if (notes.isNotEmpty()) TextButton(onClick = { confirmClear = true }) { Text("Clear all notes") }
    pendingDelete?.let { note ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Delete this note?") },
            text = { Text("This permanently removes: ${note.text}") },
            confirmButton = {
                TextButton(onClick = {
                    Memory.removeById(note.id)
                    notes = Memory.all()
                    pendingDelete = null
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("Cancel") } },
        )
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear all memory notes?") },
            text = { Text("This permanently removes every saved note from this phone.") },
            confirmButton = {
                TextButton(onClick = { Memory.clear(); notes = Memory.all(); confirmClear = false }) { Text("Clear all") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
        )
    }
}

@Composable
fun DiagnosticsSection() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val clip = LocalClipboardManager.current
    var out by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    SectionTitle("Diagnostics")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(enabled = !busy, onClick = {
            busy = true
            scope.launch {
                out = try { Diagnostics.run(ctx) } catch (e: Exception) { "✗ Check failed: ${e.javaClass.simpleName}" }
                busy = false
            }
        }) { Text(if (busy) "Checking…" else "Run checks") }
        OutlinedButton(onClick = { clip.setText(AnnotatedString(Diag.dump())) }) { Text("Copy log") }
    }
    if (out.isNotBlank()) Text(out, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
    OutlinedButton(
        modifier = Modifier.padding(top = 8.dp),
        onClick = { ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) },
    ) { Text("Battery optimization settings") }
}

@Composable
fun DataSection(onKeyCleared: () -> Unit) {
    var confirmWipe by remember { mutableStateOf(false) }
    SectionTitle("Your data")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { Store.clearKey(); onKeyCleared() }) { Text("Remove this API key") }
        OutlinedButton(onClick = { confirmWipe = true }) { Text("Erase everything") }
    }
    if (confirmWipe) {
        AlertDialog(
            onDismissRequest = { confirmWipe = false },
            title = { Text("Erase everything?") },
            text = { Text("This removes your API keys, settings, memory notes and chat history from this phone.") },
            confirmButton = { TextButton(onClick = { Store.wipeAll(); onKeyCleared(); confirmWipe = false }) { Text("Erase") } },
            dismissButton = { TextButton(onClick = { confirmWipe = false }) { Text("Cancel") } },
        )
    }
}
