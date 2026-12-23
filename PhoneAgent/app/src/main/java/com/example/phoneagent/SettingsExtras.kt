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
import androidx.compose.material3.AssistChip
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


@Composable
fun RoutineSection() {
    var routines by remember { mutableStateOf(RoutineManager.all()) }
    var editing by remember { mutableStateOf<Routine?>(null) }
    var adding by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<Routine?>(null) }
    fun refresh() { routines = RoutineManager.all() }
    Text("Create scheduled tasks. A notification appears one minute before; choose Run now or Cancel. Android may delay alarms in battery-saving mode.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    routines.forEach { r ->
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(r.name, style = MaterialTheme.typography.titleSmall)
                Text(String.format("%02d:%02d · %s", r.hour, r.minute, if (r.days.isEmpty()) "Once" else r.days.sorted().joinToString { listOf("Sun","Mon","Tue","Wed","Thu","Fri","Sat")[it-1] }), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(r.task, style = MaterialTheme.typography.bodySmall, maxLines = 2)
            }
            TextButton(onClick = { RoutineManager.pause(r.id, r.enabled); refresh() }) { Text(if (r.enabled) "Pause" else "Resume") }
            TextButton(onClick = { editing = r }) { Text("Edit") }
            IconButton(onClick = { deleting = r }) { Icon(Icons.Outlined.Delete, "Delete routine") }
        }
        androidx.compose.material3.HorizontalDivider()
    }
    Button(onClick = { editing = null; adding = true }, modifier = Modifier.padding(top = 8.dp)) { Text("Add routine") }
    if (adding || editing != null) {
        RoutineEditDialog(initial = editing, onDismiss = { adding = false; editing = null }, onSave = { name, task, hour, minute, days ->
            val old = editing
            if (old == null) RoutineManager.add(name, task, hour, minute, days)
            else RoutineManager.update(old.copy(name = name, task = task, hour = hour, minute = minute, days = days))
            adding = false; editing = null; refresh()
        })
    }
    deleting?.let { r ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text("Delete routine?") }, text = { Text("Delete “${r.name}”? This also cancels its scheduled alarms.") },
            confirmButton = { TextButton(onClick = { RoutineManager.delete(r.id); deleting = null; refresh() }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Keep") } })
    }
}

@Composable
private fun RoutineEditDialog(initial: Routine?, onDismiss: () -> Unit, onSave: (String, String, Int, Int, Set<Int>) -> Unit) {
    var name by remember(initial?.id) { mutableStateOf(initial?.name ?: "") }
    var task by remember(initial?.id) { mutableStateOf(initial?.task ?: "") }
    var time by remember(initial?.id) { mutableStateOf(initial?.let { String.format("%02d:%02d", it.hour, it.minute) } ?: "08:00") }
    var days by remember(initial?.id) { mutableStateOf(initial?.days ?: emptySet()) }
    var error by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "Add routine" else "Edit routine") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Routine name") }, singleLine = true)
                OutlinedTextField(value = task, onValueChange = { task = it }, label = { Text("What should the assistant do?") }, minLines = 2)
                OutlinedTextField(value = time, onValueChange = { time = it }, label = { Text("Time (24-hour HH:mm)") }, singleLine = true)
                Text("Repeat days (leave all off for one time only)", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    listOf("S","M","T","W","T","F","S").forEachIndexed { i, label ->
                        AssistChip(onClick = { days = if (i+1 in days) days - (i+1) else days + (i+1) }, label = { Text(label) })
                    }
                }
                if (days.isNotEmpty()) Text("Selected: " + days.sorted().joinToString { listOf("Sun","Mon","Tue","Wed","Thu","Fri","Sat")[it-1] }, style = MaterialTheme.typography.bodySmall)
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = {
            val match = Regex("^(\\d{1,2}):(\\d{2})$").matchEntire(time.trim())
            val hour = match?.groupValues?.get(1)?.toIntOrNull()
            val minute = match?.groupValues?.get(2)?.toIntOrNull()
            if (name.isBlank() || task.isBlank()) error = "Enter a name and task."
            else if (hour == null || minute == null || hour !in 0..23 || minute !in 0..59) error = "Enter a valid time, such as 08:30."
            else onSave(name.trim(), task.trim(), hour, minute, days)
        }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
