package com.jarvis.assistant

import android.os.Bundle
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

class OfflineAssistantActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val engine = OfflineCommandEngine(this)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                primary = Color(0xFF00E5FF),
                background = Color(0xFF07111B),
                surface = Color(0xFF102331)
            )) {
                var command by remember { mutableStateOf("") }
                var pendingCommand by remember { mutableStateOf("") }
                val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                    if (granted && pendingCommand.isNotBlank()) {
                        response = engine.execute(pendingCommand)
                        history = (history + "YOU: $pendingCommand" + "JARVIS: $response").takeLast(40)
                    } else if (!granted) response = "Camera permission was not granted; flashlight control is unavailable."
                    pendingCommand = ""
                }
                var response by remember { mutableStateOf("Offline mode is ready. No API key or internet connection is used.") }
                var history by remember { mutableStateOf(listOf("JARVIS: Offline command engine ready.")) }
                Surface(Modifier.fillMaxSize(), color = Color(0xFF07111B)) {
                    Column(Modifier.fillMaxSize().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("J.A.R.V.I.S. / OFFLINE", style = MaterialTheme.typography.headlineSmall, color = Color(0xFF00E5FF))
                        Text("Local commands • Local memory • No network calls", color = Color.LightGray)
                        OutlinedTextField(
                            value = command,
                            onValueChange = { command = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("Enter an offline command") },
                            placeholder = { Text("Try: battery, time, open YouTube") },
                            minLines = 2
                        )
                        Button(
                            onClick = {
                                val input = command
                                if ((input.lowercase().contains("torch on") || input.lowercase().contains("torch off") || input.lowercase().contains("flashlight")) && ContextCompat.checkSelfPermission(this@OfflineAssistantActivity, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                                    pendingCommand = input
                                    cameraPermission.launch(Manifest.permission.CAMERA)
                                } else {
                                    val result = engine.execute(input)
                                    response = result
                                    history = (history + "YOU: $input" + "JARVIS: $result").takeLast(40)
                                }
                                command = ""
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("EXECUTE LOCALLY") }
                        Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color(0xFF102331))) {
                            Column(Modifier.padding(14.dp)) {
                                Text("JARVIS RESPONSE", color = Color(0xFF00E5FF), style = MaterialTheme.typography.labelLarge)
                                Spacer(Modifier.height(6.dp))
                                Text(response, color = Color.White)
                            }
                        }
                        Text("SESSION HISTORY", color = Color(0xFF80DEEA), style = MaterialTheme.typography.labelLarge)
                        LazyColumn(Modifier.weight(1f)) {
                            items(history) { line ->
                                Text(line, color = Color.LightGray, modifier = Modifier.padding(vertical = 5.dp))
                                HorizontalDivider(color = Color(0xFF263B4A))
                            }
                        }
                        OutlinedButton(onClick = { finish() }, modifier = Modifier.fillMaxWidth()) { Text("BACK") }
                    }
                }
            }
        }
    }
}
