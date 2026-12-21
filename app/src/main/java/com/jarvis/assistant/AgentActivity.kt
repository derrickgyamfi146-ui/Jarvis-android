package com.jarvis.assistant

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.AlarmClock
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.work.Data
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

private data class AgentLine(val role: String, val text: String)

class AgentActivity : ComponentActivity() {
    private val http = OkHttpClient.Builder().callTimeout(75, TimeUnit.SECONDS).build()
    private var taskJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { AgentScreen() }
    }

    @Composable
    private fun AgentScreen() {
        val scope = rememberCoroutineScope()
        val prefs = remember { getSharedPreferences("jarvis_agent", MODE_PRIVATE) }
        var provider by remember { mutableStateOf(prefs.getString("provider", "OpenAI") ?: "OpenAI") }
        var endpoint by remember { mutableStateOf(prefs.getString("endpoint", "https://api.openai.com/v1") ?: "https://api.openai.com/v1") }
        var model by remember { mutableStateOf(prefs.getString("model", "gpt-4.1-mini") ?: "gpt-4.1-mini") }
        var apiKey by remember { mutableStateOf(SecureStore.read(this, "agent_key")) }
        var screenConsent by remember { mutableStateOf(prefs.getBoolean("share_screen", false)) }
        var showSettings by remember { mutableStateOf(apiKey.isBlank()) }
        var draft by remember { mutableStateOf("") }
        var busy by remember { mutableStateOf(false) }
        var status by remember { mutableStateOf("Ready · phone control requires your permission") }
        var lines by remember { mutableStateOf(listOf(AgentLine("JARVIS", "Good day. Tell me what you want done on your phone."))) }
        var logs by remember { mutableStateOf(listOf<String>()) }
        var pendingAction by remember { mutableStateOf<JSONObject?>(null) }
        var pendingRest by remember { mutableStateOf<List<JSONObject>>(emptyList()) }

        fun saveSettings() {
            SecureStore.save(this@AgentActivity, "agent_key", apiKey.trim())
            prefs.edit().putString("provider", provider).putString("endpoint", endpoint.trim().trimEnd('/'))
                .putString("model", model.trim()).putBoolean("share_screen", screenConsent).apply()
            status = "Settings saved securely on this phone."
            showSettings = false
        }

        suspend fun runSteps(steps: List<JSONObject>) {
            for (index in steps.indices) {
                val action = steps[index]
                val kind = action.optString("type").lowercase()
                val value = action.optString("value")
                if (needsApproval(kind, value)) {
                    pendingAction = action
                    pendingRest = steps.drop(index + 1)
                    status = "Waiting for your approval"
                    return
                }
                val result = withContext(Dispatchers.Main) { executeAction(kind, value) }
                logs = (listOf("✓ $kind: $result") + logs).take(12)
                if (result.startsWith("FAILED:")) {
                    status = "Stopped because an action could not be completed."
                    return
                }
            }
            status = if (steps.isEmpty()) "Ready" else "Task steps completed."
        }

        fun sendCommand() {
            val command = draft.trim()
            if (command.isBlank() || busy) return
            if (SecureStore.read(this@AgentActivity, "agent_key").isBlank()) {
                showSettings = true; status = "Add an API key first."; return
            }
            draft = ""
            lines = lines + AgentLine("YOU", command)
            busy = true; status = "Preparing task…"
            taskJob = scope.launch {
                try {
                    val screen = if (screenConsent) PhoneControlService.readScreenText()
                        else "Screen sharing is disabled. Do not assume screen contents."
                    val result = withContext(Dispatchers.IO) { requestPlan(command, screen) }
                    lines = lines + AgentLine("JARVIS", result.optString("reply", "I have prepared a task plan."))
                    val actions = result.optJSONArray("actions") ?: JSONArray()
                    val parsed = (0 until actions.length()).mapNotNull { actions.optJSONObject(it) }
                    if (parsed.isEmpty()) status = "Reply received. No phone actions requested."
                    else runSteps(parsed)
                } catch (e: Exception) {
                    lines = lines + AgentLine("JARVIS", "I couldn't complete that request: ${e.message ?: "unknown error"}")
                    status = "Request failed."
                } finally { busy = false }
            }
        }

        MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFFE5485D), secondary = Color(0xFFFF8A98),
            background = Color(0xFF09090D), surface = Color(0xFF17171F))) {
            Surface(Modifier.fillMaxSize(), color = Color(0xFF09090D)) {
                Column(Modifier.fillMaxSize().padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.weight(1f)) {
                            Text("J.A.R.V.I.S. X", color = Color(0xFFFF5368), style = MaterialTheme.typography.headlineSmall)
                            Text("ANDROID AI AGENT", color = Color.LightGray, style = MaterialTheme.typography.labelSmall)
                        }
                        TextButton(onClick = { showSettings = true }) { Text("MODEL / KEY") }
                    }
                    Text(status, color = Color(0xFFFFA2AE), style = MaterialTheme.typography.labelMedium)
                    Spacer(Modifier.height(8.dp))
                    Card(Modifier.fillMaxWidth().weight(1f), colors = CardDefaults.cardColors(containerColor = Color(0xFF14141B)), shape = RoundedCornerShape(18.dp)) {
                        LazyColumn(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(lines) { line ->
                                val user = line.role == "YOU"
                                Column(Modifier.fillMaxWidth(), horizontalAlignment = if (user) Alignment.End else Alignment.Start) {
                                    Text(line.role, color = if (user) Color(0xFFFF8A98) else Color(0xFFE5485D), style = MaterialTheme.typography.labelSmall)
                                    Surface(color = if (user) Color(0xFF3A2028) else Color(0xFF24242D), shape = RoundedCornerShape(14.dp)) {
                                        Text(line.text, Modifier.padding(12.dp), color = Color.White)
                                    }
                                }
                            }
                        }
                    }
                    if (logs.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Text("LIVE ACTION LOG", color = Color(0xFFFF8A98), style = MaterialTheme.typography.labelSmall)
                        logs.take(3).forEach { Text(it, color = Color.LightGray, style = MaterialTheme.typography.bodySmall, maxLines = 2) }
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(value = draft, onValueChange = { draft = it }, modifier = Modifier.fillMaxWidth(),
                        label = { Text("Tell JARVIS what to do…") }, maxLines = 3, enabled = !busy)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(onClick = { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }, modifier = Modifier.weight(1f)) { Text("ENABLE PHONE CONTROL") }
                        Button(onClick = { sendCommand() }, enabled = !busy && draft.isNotBlank(), modifier = Modifier.weight(1f)) { Text(if (busy) "WORKING…" else "RUN") }
                    }
                    OutlinedButton(onClick = { taskJob?.cancel(); taskJob = null; pendingAction = null; pendingRest = emptyList(); busy = false; status = "Stopped by you." }, modifier = Modifier.fillMaxWidth()) { Text("STOP AGENT") }
                }
            }
        }

        if (showSettings) AlertDialog(
            onDismissRequest = { showSettings = false }, title = { Text("AI model and privacy") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Choose an OpenAI-compatible provider. Your key is encrypted with Android Keystore and sent directly from this phone to the provider.")
                    var menu by remember { mutableStateOf(false) }
                    Box {
                        OutlinedButton(onClick = { menu = true }) { Text(provider) }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            listOf("OpenAI", "OpenRouter", "Groq", "Custom").forEach { choice ->
                                DropdownMenuItem(text = { Text(choice) }, onClick = {
                                    provider = choice
                                    endpoint = when (choice) {
                                        "OpenAI" -> "https://api.openai.com/v1"
                                        "OpenRouter" -> "https://openrouter.ai/api/v1"
                                        "Groq" -> "https://api.groq.com/openai/v1"
                                        else -> endpoint
                                    }
                                    model = when (choice) {
                                        "OpenAI" -> "gpt-4.1-mini"
                                        "OpenRouter" -> "openai/gpt-4.1-mini"
                                        "Groq" -> "openai/gpt-oss-120b"
                                        else -> model
                                    }
                                    menu = false
                                })
                            }
                        }
                    }
                    OutlinedTextField(value = endpoint, onValueChange = { endpoint = it }, label = { Text("API base URL") }, singleLine = true)
                    OutlinedTextField(value = model, onValueChange = { model = it }, label = { Text("Model ID") }, singleLine = true)
                    OutlinedTextField(value = apiKey, onValueChange = { apiKey = it }, label = { Text("Your API key") }, visualTransformation = PasswordVisualTransformation(), singleLine = true)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = screenConsent, onCheckedChange = { screenConsent = it })
                        Text("Allow current screen text to be sent to my AI provider for tasks.")
                    }
                    Text("Never enter passwords, PINs, one-time codes or payment credentials. Keys can still be exposed if the phone is compromised.", style = MaterialTheme.typography.bodySmall, color = Color.LightGray)
                }
            },
            confirmButton = { TextButton(onClick = { saveSettings() }) { Text("SAVE") } },
            dismissButton = { TextButton(onClick = { showSettings = false }) { Text("CANCEL") } }
        )

        val pending = pendingAction
        if (pending != null) AlertDialog(
            onDismissRequest = { },
            title = { Text("Approval required") },
            text = { Text("JARVIS wants to interact with: ${pending.optString("value")}. This may send a message, delete data, submit a form or make a payment. Continue only if you recognize this action.") },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        val action = pendingAction ?: return@launch
                        pendingAction = null
                        val result = withContext(Dispatchers.Main) { executeAction(action.optString("type"), action.optString("value")) }
                        logs = (listOf("✓ approved action: $result") + logs).take(12)
                        runSteps(pendingRest); pendingRest = emptyList()
                    }
                }) { Text("APPROVE ACTION") }
            },
            dismissButton = { TextButton(onClick = { pendingAction = null; pendingRest = emptyList(); status = "Action cancelled by you." }) { Text("CANCEL") } }
        )
    }

    private fun requestPlan(command: String, screen: String): JSONObject {
        val key = SecureStore.read(this, "agent_key").ifBlank { error("Add an API key in Model / Key settings.") }
        val prefs = getSharedPreferences("jarvis_agent", MODE_PRIVATE)
        val base = prefs.getString("endpoint", "https://api.openai.com/v1")!!.trimEnd('/')
        val model = prefs.getString("model", "gpt-4.1-mini")!!
        val system = """You are JARVIS X, an Android phone agent. Return ONLY JSON: {"reply":"short explanation","actions":[{"type":"...","value":"..."}]}. Allowed action types: read_screen, tap, type, scroll, back, home, recents, open_app, open_url, maps_search, open_settings, alarm, reminder, photos. Never invent coordinates. For tap, value is visible button/label text. For type, value is text for the currently focused field. For scroll, value is up/down/left/right. For alarm, value is time such as 7:30 AM. For reminder, value is minutes|reminder text. For open_app, value is installed app display name. For open_url use only http or https. For maps_search value is a place/query. Sending, deleting, paying, purchasing, transferring or submitting must be represented as a tap action; the app will pause for approval before such taps. Never request passwords, PINs, OTPs or payment credentials. Keep steps short and ordered. If screen text is absent, ask user to open the relevant app or enable screen sharing."""
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", system))
            .put(JSONObject().put("role", "user").put("content", "Request: $command\n\nCurrent screen text:\n$screen"))
        val body = JSONObject().put("model", model).put("temperature", 0.1).put("messages", messages).put("max_tokens", 900)
        val request = Request.Builder().url("$base/chat/completions").header("Authorization", "Bearer $key")
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        http.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) error("Model request failed (${response.code}): $raw")
            val content = JSONObject(raw).getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content").trim()
            val start = content.indexOf('{'); val end = content.lastIndexOf('}')
            val json = if (start >= 0 && end > start) content.substring(start, end + 1) else content
            return try { JSONObject(json) } catch (_: Exception) { JSONObject().put("reply", content).put("actions", JSONArray()) }
        }
    }

    private fun needsApproval(type: String, value: String): Boolean {
        if (type in setOf("send_message", "delete", "payment", "purchase", "transfer", "submit_form")) return true
        return type == "tap" && Regex("send|delete|remove|pay|payment|transfer|buy|purchase|submit|confirm|place order", RegexOption.IGNORE_CASE).containsMatchIn(value)
    }

    private fun executeAction(type: String, value: String): String = try {
        when (type) {
            "read_screen" -> PhoneControlService.readScreenText().take(1800)
            "tap" -> if (PhoneControlService.tapText(value)) "Tapped '$value'." else "FAILED: No tappable item '$value' found."
            "type" -> {
                if (Regex("password|passcode|PIN|one.time code|OTP|verification code", RegexOption.IGNORE_CASE).containsMatchIn(value))
                    "FAILED: JARVIS will not enter passwords, PINs or verification codes."
                else if (PhoneControlService.typeText(value)) "Text entered." else "FAILED: No accessible text field is focused."
            }
            "scroll" -> if (PhoneControlService.scroll(value)) "Scrolled $value." else "FAILED: Scroll unavailable."
            "back" -> if (PhoneControlService.goBack()) "Went back." else "FAILED: Enable accessibility first."
            "home" -> if (PhoneControlService.goHome()) "Returned to Home." else "FAILED: Enable accessibility first."
            "recents" -> if (PhoneControlService.openRecents()) "Opened recent apps." else "FAILED: Enable accessibility first."
            "open_app" -> openApp(value)
            "open_url" -> openUrl(value)
            "maps_search" -> { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(value)))); "Opened Maps search for '$value'." }
            "open_settings" -> { startActivity(Intent(Settings.ACTION_SETTINGS)); "Opened Android settings." }
            "alarm" -> setAlarm(value)
            "reminder" -> scheduleReminder(value)
            "photos" -> { startActivity(Intent.createChooser(Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE), "Choose a photo")); "Opened photo picker." }
            else -> "FAILED: Unsupported action '$type'."
        }
    } catch (e: Exception) { "FAILED: ${e.message ?: "Android rejected the action."}" }

    private fun openApp(name: String): String {
        @Suppress("DEPRECATION")
        val apps = packageManager.getInstalledApplications(0)
        val app = apps.firstOrNull { packageManager.getApplicationLabel(it).toString().equals(name, true) }
            ?: apps.firstOrNull { packageManager.getApplicationLabel(it).toString().contains(name, true) }
            ?: return "FAILED: App '$name' not found."
        val intent = packageManager.getLaunchIntentForPackage(app.packageName) ?: return "FAILED: App cannot be launched."
        startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return "Opened ${packageManager.getApplicationLabel(app)}."
    }

    private fun openUrl(value: String): String {
        val uri = Uri.parse(value.trim())
        if (uri.scheme !in listOf("http", "https")) return "FAILED: Only http/https URLs are allowed."
        startActivity(Intent(Intent.ACTION_VIEW, uri)); return "Opened $value."
    }

    private fun setAlarm(value: String): String {
        val m = Regex("(\\d{1,2}):(\\d{2})\\s*(AM|PM)?", RegexOption.IGNORE_CASE).find(value)
            ?: return "FAILED: Provide a time like 7:30 AM."
        var hour = m.groupValues[1].toInt(); val minute = m.groupValues[2].toInt()
        val suffix = m.groupValues[3].uppercase()
        if (hour !in 1..12 || minute !in 0..59) return "FAILED: Invalid time."
        if (suffix == "PM" && hour < 12) hour += 12
        if (suffix == "AM" && hour == 12) hour = 0
        startActivity(Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_HOUR, hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, minute).putExtra(AlarmClock.EXTRA_SKIP_UI, false))
        return "Opened Clock to review the $value alarm."
    }

    private fun scheduleReminder(value: String): String {
        val minutes = value.substringBefore("|").toLongOrNull() ?: return "FAILED: Use minutes|reminder text."
        val message = value.substringAfter("|", "").trim()
        if (minutes !in 1..10080 || message.isBlank()) return "FAILED: Reminder needs 1–10080 minutes and a message."
        val data = Data.Builder().putString(ReminderWorker.KEY_MESSAGE, message).build()
        val request = OneTimeWorkRequestBuilder<ReminderWorker>().setInputData(data).setInitialDelay(minutes, TimeUnit.MINUTES).build()
        WorkManager.getInstance(this).enqueue(request)
        return "Scheduled a local reminder in $minutes minutes."
    }
}