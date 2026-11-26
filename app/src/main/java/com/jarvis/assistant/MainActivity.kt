package com.jarvis.assistant

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : ComponentActivity() {
    @Suppress("DEPRECATION")
    private fun newRecorder(): MediaRecorder =
        if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else MediaRecorder()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { Screen() }
    }

    @Composable
    private fun Screen() {
        val scope = rememberCoroutineScope()
        val api = remember { VoiceApi(this) }
        var status by remember { mutableStateOf("Systems ready") }
        var answer by remember { mutableStateOf("Good day, sir. Jarvis is ready.") }
        var busy by remember { mutableStateOf(false) }
        var recording by remember { mutableStateOf(false) }
        var showSettings by remember { mutableStateOf(false) }
        var groq by remember { mutableStateOf(SecureStore.read(this, "groq")) }
        var eleven by remember { mutableStateOf(SecureStore.read(this, "eleven")) }
        var recorder by remember { mutableStateOf<MediaRecorder?>(null) }
        var audioFile by remember { mutableStateOf<File?>(null) }

        fun beginRecording() {
            try {
                val file = File(cacheDir, "jarvis-input.m4a")
                val r = newRecorder()
                r.setAudioSource(MediaRecorder.AudioSource.MIC)
                r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                r.setOutputFile(file.absolutePath)
                r.prepare()
                r.start()
                recorder = r
                audioFile = file
                recording = true
                status = "Listening… tap again to send."
            } catch (e: Exception) {
                status = "Microphone error: " + (e.message ?: "unknown")
            }
        }

        fun playAudio(bytes: ByteArray) {
            val file = File(cacheDir, "jarvis-reply.mp3")
            file.writeBytes(bytes)
            val player = MediaPlayer()
            player.setDataSource(file.absolutePath)
            player.setOnCompletionListener { it.release(); file.delete() }
            player.setOnErrorListener { p, _, _ -> p.release(); file.delete(); true }
            player.prepare()
            player.start()
        }

        val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
            if (ok) beginRecording() else status = "Allow microphone access to use voice chat."
        }
        val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

        MaterialTheme(colorScheme = darkColorScheme(
            primary = Color(0xFF00E5FF), secondary = Color(0xFF80DEEA),
            background = Color(0xFF07111B), surface = Color(0xFF102331)
        )) {
            Surface(Modifier.fillMaxSize(), color = Color(0xFF07111B)) {
                Column(
                    Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF102B3A), Color(0xFF050A12)))).padding(22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("J.A.R.V.I.S.", color = Color(0xFF00E5FF), style = MaterialTheme.typography.headlineMedium)
                            Text("PERSONAL ASSISTANT", color = Color.LightGray, style = MaterialTheme.typography.labelSmall)
                        }
                        IconButton(onClick = { showSettings = true }) {
                            Icon(Icons.Default.Settings, contentDescription = "Settings", tint = Color.White)
                        }
                    }
                    Spacer(Modifier.height(26.dp))
                    val pulse = rememberInfiniteTransition(label = "orb").animateFloat(
                        initialValue = 0.96f, targetValue = 1.04f,
                        animationSpec = infiniteRepeatable(tween(1200), RepeatMode.Reverse), label = "pulse"
                    ).value
                    Box(Modifier.size(180.dp * pulse).background(Color(0xFF075267), CircleShape), contentAlignment = Alignment.Center) {
                        Box(Modifier.size(145.dp).background(Color(0xFF087C91), CircleShape), contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.Mic, contentDescription = "Voice assistant", tint = Color.White, modifier = Modifier.size(58.dp))
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    Text(status, color = Color(0xFF80DEEA))
                    Spacer(Modifier.height(14.dp))
                    Card(Modifier.fillMaxWidth().weight(1f), colors = CardDefaults.cardColors(containerColor = Color(0xCC102331)), shape = RoundedCornerShape(18.dp)) {
                        Column(Modifier.padding(18.dp)) {
                            Text("JARVIS", color = Color(0xFF00E5FF), style = MaterialTheme.typography.labelLarge)
                            Spacer(Modifier.height(8.dp))
                            Text(answer, color = Color.White, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    Button(
                        onClick = {
                            if (busy) return@Button
                            if (!recording) {
                                if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) beginRecording()
                                else micPermission.launch(Manifest.permission.RECORD_AUDIO)
                            } else {
                                try { recorder?.stop() } catch (_: Exception) { }
                                recorder?.release()
                                recorder = null
                                recording = false
                                val file = audioFile
                                if (file == null || !file.exists() || file.length() < 900) status = "Not enough audio. Please try again."
                                else {
                                    busy = true
                                    status = "Processing…"
                                    scope.launch {
                                        try {
                                            val words = withContext(Dispatchers.IO) { api.transcribe(file) }
                                            val response = withContext(Dispatchers.IO) { api.reply(words) }
                                            answer = "You: $words\n\nJarvis: $response"
                                            status = "Response ready"
                                            val speech = withContext(Dispatchers.IO) { api.speak(response) }
                                            withContext(Dispatchers.Main) { playAudio(speech) }
                                        } catch (e: Exception) {
                                            status = e.message ?: "Something went wrong."
                                        } finally {
                                            file.delete()
                                            busy = false
                                        }
                                    }
                                }
                            }
                        },
                        enabled = !busy, modifier = Modifier.fillMaxWidth().height(56.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = if (recording) Color(0xFFB23A48) else Color(0xFF007C91))
                    ) {
                        Icon(Icons.Default.Mic, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(if (recording) "STOP & SEND" else if (busy) "WORKING…" else "TALK TO JARVIS")
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = {
                        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                        ContextCompat.startForegroundService(this@MainActivity, Intent(this@MainActivity, AssistantService::class.java))
                        status = "Status notification active. Microphone remains off until tapped."
                    }, modifier = Modifier.fillMaxWidth()) { Text("START STATUS SERVICE") }
                    OutlinedButton(onClick = { startActivity(Intent(this@MainActivity, ToolsActivity::class.java)) }, modifier = Modifier.fillMaxWidth()) { Text("OPEN CONTROL CENTRE") }
                    OutlinedButton(onClick = { startActivity(Intent(this@MainActivity, OfflineAssistantActivity::class.java)) }, modifier = Modifier.fillMaxWidth()) { Text("OFFLINE JARVIS (NO INTERNET)") }
                    TextButton(onClick = { stopService(Intent(this@MainActivity, AssistantService::class.java)); status = "Status service stopped." }) {
                        Text("STOP SERVICE", color = Color.LightGray)
                    }
                }
            }
        }

        if (showSettings) AlertDialog(
            onDismissRequest = { showSettings = false },
            title = { Text("Secure API settings") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Keys are encrypted on this device. Do not share them.")
                    OutlinedTextField(value = groq, onValueChange = { groq = it }, label = { Text("Groq API key") }, visualTransformation = PasswordVisualTransformation(), singleLine = true)
                    OutlinedTextField(value = eleven, onValueChange = { eleven = it }, label = { Text("ElevenLabs API key") }, visualTransformation = PasswordVisualTransformation(), singleLine = true)
                    TextButton(onClick = { SecureStore.clear(this@MainActivity, "groq"); SecureStore.clear(this@MainActivity, "eleven"); groq = ""; eleven = "" }) { Text("CLEAR SAVED KEYS") }
                }
            },
            confirmButton = { TextButton(onClick = {
                SecureStore.save(this@MainActivity, "groq", groq); SecureStore.save(this@MainActivity, "eleven", eleven)
                showSettings = false; status = "API settings saved."
            }) { Text("SAVE") } },
            dismissButton = { TextButton(onClick = { showSettings = false }) { Text("CANCEL") } }
        )
    }
}
