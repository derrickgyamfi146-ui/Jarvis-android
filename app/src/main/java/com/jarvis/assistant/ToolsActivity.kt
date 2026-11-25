package com.jarvis.assistant

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.work.Data
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit
import org.json.JSONArray

class ToolsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = androidx.compose.ui.graphics.Color(0xFF00E5FF))) {
                var tab by remember { mutableStateOf("Tasks") }
                var entry by remember { mutableStateOf("") }
                var items by remember { mutableStateOf(loadList("tasks")) }
                var log by remember { mutableStateOf(loadList("log")) }
                val apps = remember {
                    @Suppress("DEPRECATION")
                    packageManager.getInstalledApplications(0)
                        .filter { packageManager.getLaunchIntentForPackage(it.packageName) != null }
                        .sortedBy { packageManager.getApplicationLabel(it).toString().lowercase() }
                }
                fun record(message: String) {
                    log = (listOf(message) + log).take(30)
                    saveList("log", log)
                }
                Surface(Modifier.fillMaxSize(), color = androidx.compose.ui.graphics.Color(0xFF07111B)) {
                    Column(Modifier.fillMaxSize().padding(18.dp)) {
                        Text("JARVIS CONTROL CENTRE", style = MaterialTheme.typography.headlineSmall, color = androidx.compose.ui.graphics.Color(0xFF00E5FF))
                        Text("Actions happen only when you tap them.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(12.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("Tasks", "Notes", "Reminders", "Apps", "Setup", "Log").forEach { name ->
                                FilterChip(selected = tab == name, onClick = { tab = name; entry = ""; items = loadList(if (name == "Notes") "notes" else "tasks") }, label = { Text(name) })
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        when (tab) {
                            "Tasks", "Notes" -> {
                                OutlinedTextField(value = entry, onValueChange = { entry = it }, modifier = Modifier.fillMaxWidth(), label = { Text(if (tab == "Tasks") "New task" else "New note") })
                                Button(onClick = {
                                    val value = entry.trim()
                                    if (value.isNotEmpty()) {
                                        val key = if (tab == "Tasks") "tasks" else "notes"
                                        items = listOf(value) + loadList(key)
                                        saveList(key, items)
                                        record("Saved " + tab.lowercase() + ": " + value)
                                        entry = ""
                                    }
                                }, modifier = Modifier.fillMaxWidth()) { Text("SAVE") }
                                LazyColumn(Modifier.weight(1f)) {
                                    items(items) { value ->
                                        ListItem(headlineContent = { Text(value) }, trailingContent = {
                                            TextButton(onClick = {
                                                val key = if (tab == "Tasks") "tasks" else "notes"
                                                items = loadList(key).filterNot { it == value }
                                                saveList(key, items)
                                                record("Removed " + tab.lowercase() + ": " + value)
                                            }) { Text("DELETE") }
                                        })
                                        HorizontalDivider()
                                    }
                                }
                            }
                            "Reminders" -> {
                                var minutes by remember { mutableStateOf("10") }
                                Text("Schedule a local reminder", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                OutlinedTextField(value = entry, onValueChange = { entry = it }, modifier = Modifier.fillMaxWidth(), label = { Text("What should Jarvis remind you?") })
                                OutlinedTextField(value = minutes, onValueChange = { minutes = it.filter { ch -> ch.isDigit() }.take(5) }, modifier = Modifier.fillMaxWidth(), label = { Text("Minutes from now (1–10080)") })
                                Button(onClick = {
                                    val message = entry.trim()
                                    val delay = minutes.toLongOrNull()
                                    if (message.isNotEmpty() && delay != null && delay in 1..10080) {
                                        val data = Data.Builder().putString(ReminderWorker.KEY_MESSAGE, message).build()
                                        val request = OneTimeWorkRequestBuilder<ReminderWorker>()
                                            .setInputData(data)
                                            .setInitialDelay(delay, TimeUnit.MINUTES)
                                            .build()
                                        WorkManager.getInstance(this@ToolsActivity).enqueue(request)
                                        record("Scheduled reminder in " + delay + " minutes")
                                        entry = ""
                                    } else {
                                        record("Reminder not scheduled: enter a message and 1–10080 minutes")
                                    }
                                }, modifier = Modifier.fillMaxWidth()) { Text("SCHEDULE REMINDER") }
                                Text("Reminders run locally through Android WorkManager. Delivery time may vary slightly because Android manages background work.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            "Apps" -> {
                                Text("Choose an app to open", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                LazyColumn(Modifier.weight(1f)) {
                                    items(apps) { app ->
                                        val label = packageManager.getApplicationLabel(app).toString()
                                        ListItem(headlineContent = { Text(label) }, supportingContent = { Text(app.packageName) }, modifier = Modifier.fillMaxWidth(), trailingContent = {
                                            TextButton(onClick = {
                                                val launch = packageManager.getLaunchIntentForPackage(app.packageName)
                                                if (launch != null) {
                                                    record("Opened app: " + label)
                                                    startActivity(launch)
                                                }
                                            }) { Text("OPEN") }
                                        })
                                    }
                                }
                            }
                            "Setup" -> {
                                Text("Optional Android permissions", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Button(onClick = { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)); record("Opened Accessibility settings") }, modifier = Modifier.fillMaxWidth()) { Text("ACCESSIBILITY SETTINGS") }
                                Button(onClick = { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)); record("Opened notification access settings") }, modifier = Modifier.fillMaxWidth()) { Text("NOTIFICATION ACCESS SETTINGS") }
                                Text("Notification event access: " + if (JarvisNotificationListener.connected) "Connected" else "Not connected", color = MaterialTheme.colorScheme.primary)
                                Text("Jarvis stores only app identifiers and event times. It does not save notification message text.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Button(onClick = { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)); record("Opened battery settings") }, modifier = Modifier.fillMaxWidth()) { Text("BATTERY SETTINGS") }
                                Spacer(Modifier.height(10.dp))
                                Text("Phone navigation (requires Jarvis accessibility access)", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text("Connection: " + if (PhoneControlService.isEnabled()) "Enabled" else "Not enabled", color = MaterialTheme.colorScheme.primary)
                                Button(onClick = { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)); record("Opened Accessibility settings for Jarvis") }, modifier = Modifier.fillMaxWidth()) { Text("ENABLE JARVIS PHONE CONTROL") }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                    OutlinedButton(onClick = { val ok = PhoneControlService.goBack(); record(if (ok) "User requested Back navigation" else "Back navigation unavailable"); }, modifier = Modifier.weight(1f)) { Text("BACK") }
                                    OutlinedButton(onClick = { val ok = PhoneControlService.goHome(); record(if (ok) "User requested Home navigation" else "Home navigation unavailable"); }, modifier = Modifier.weight(1f)) { Text("HOME") }
                                }
                                OutlinedButton(onClick = { val ok = PhoneControlService.openRecents(); record(if (ok) "User requested Recent Apps" else "Recent Apps unavailable") }, modifier = Modifier.fillMaxWidth()) { Text("RECENT APPS") }
                                Text("Jarvis currently performs only navigation actions you tap here. It does not read screen contents, type into fields, or act in the background.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text("Only enable access you understand and want. Android may restrict background activity.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            else -> {
                                LazyColumn(Modifier.weight(1f)) {
                                    items(log) { value -> ListItem(headlineContent = { Text(value) }) }
                                }
                                TextButton(onClick = { log = emptyList(); saveList("log", log) }) { Text("CLEAR ACTIVITY LOG") }
                            }
                        }
                        OutlinedButton(onClick = { finish() }, modifier = Modifier.fillMaxWidth()) { Text("BACK TO JARVIS") }
                    }
                }
            }
        }
    }

    private fun loadList(key: String): List<String> = try {
        val raw = getSharedPreferences("jarvis_local", MODE_PRIVATE).getString(key, "[]") ?: "[]"
        val array = JSONArray(raw)
        (0 until array.length()).map { array.getString(it) }
    } catch (_: Exception) { emptyList() }

    private fun saveList(key: String, values: List<String>) {
        val array = JSONArray()
        values.forEach { array.put(it) }
        getSharedPreferences("jarvis_local", MODE_PRIVATE).edit().putString(key, array.toString()).apply()
    }
}
