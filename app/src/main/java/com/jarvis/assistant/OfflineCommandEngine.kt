package com.jarvis.assistant

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.hardware.camera2.CameraManager
import android.os.BatteryManager
import android.os.Build
import android.provider.Settings
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Local, deterministic command engine. It does not call a server or an AI API.
 * Commands are deliberately limited to actions exposed by Android to normal apps.
 */
class OfflineCommandEngine(private val context: Context) {
    fun execute(raw: String): String {
        val input = raw.trim()
        if (input.isBlank()) return "Please enter a command."
        val text = input.lowercase(Locale.ROOT)

        return try {
            when {
                text == "help" || text == "what can you do" ->
                    "Offline commands: open [app], open settings, wifi settings, bluetooth settings, display settings, sound settings, alarm, time, date, battery, volume up, volume down, mute, torch on, torch off, remember [text], recall memory, clear memory, home, back."
                text == "time" || text.contains("what time") ->
                    "The time is " + SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date())
                text == "date" || text.contains("today's date") || text.contains("what date") ->
                    "Today is " + SimpleDateFormat("EEEE, d MMMM yyyy", Locale.getDefault()).format(Date())
                text.contains("battery") -> batteryStatus()
                text.contains("volume up") || text == "increase volume" -> volume(AudioManager.ADJUST_RAISE)
                text.contains("volume down") || text == "decrease volume" -> volume(AudioManager.ADJUST_LOWER)
                text == "mute" || text.contains("mute volume") -> volume(AudioManager.ADJUST_MUTE)
                text == "unmute" -> volume(AudioManager.ADJUST_UNMUTE)
                text == "torch on" || text == "flashlight on" || text == "turn on flashlight" -> torch(true)
                text == "torch off" || text == "flashlight off" || text == "turn off flashlight" -> torch(false)
                text.startsWith("remember ") -> remember(input.substringAfter(" ", "").trim())
                text == "recall memory" || text == "what do you remember" -> recall()
                text == "clear memory" -> clearMemory()
                text == "home" || text == "go home" -> navigation(true)
                text == "back" || text == "go back" -> navigation(false)
                text == "wifi settings" || text == "open wifi settings" -> openSystemSettings(Settings.ACTION_WIFI_SETTINGS, "Wi-Fi settings")
                text == "bluetooth settings" || text == "open bluetooth settings" -> openSystemSettings(Settings.ACTION_BLUETOOTH_SETTINGS, "Bluetooth settings")
                text == "open settings" || text == "phone settings" -> openSystemSettings(Settings.ACTION_SETTINGS, "Android settings")
                text == "display settings" -> openSystemSettings(Settings.ACTION_DISPLAY_SETTINGS, "Display settings")
                text == "sound settings" -> openSystemSettings(Settings.ACTION_SOUND_SETTINGS, "Sound settings")
                text == "alarm" || text == "set alarm" -> openAlarm()
                text.startsWith("open ") -> openApp(input.substringAfter(" ", "").trim())
                else -> "I am in offline command mode. I cannot answer that freely yet. Type 'help' to see commands I can execute without internet."
            }
        } catch (e: Exception) {
            "I couldn't complete that action: " + (e.message ?: e.javaClass.simpleName)
        }
    }

    private fun batteryStatus(): String {
        val manager = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val level = manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        return if (level in 0..100) "Battery level: $level%." else "Battery information is unavailable."
    }

    private fun volume(direction: Int): String {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
        return when (direction) {
            AudioManager.ADJUST_RAISE -> "Media volume increased."
            AudioManager.ADJUST_LOWER -> "Media volume decreased."
            AudioManager.ADJUST_MUTE -> "Media volume muted."
            else -> "Media volume unmuted."
        }
    }

    private fun torch(enabled: Boolean): String {
        val camera = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val id = camera.cameraIdList.firstOrNull { cameraId ->
            camera.getCameraCharacteristics(cameraId)
                .get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } ?: return "No flashlight was found on this device."
        camera.setTorchMode(id, enabled)
        return if (enabled) "Flashlight turned on." else "Flashlight turned off."
    }

    private fun remember(value: String): String {
        if (value.isBlank()) return "Tell me what you want me to remember."
        val prefs = context.getSharedPreferences("jarvis_offline_memory", Context.MODE_PRIVATE)
        val old = prefs.getString("items", "").orEmpty().lines().filter { it.isNotBlank() }
        prefs.edit().putString("items", (old + value).takeLast(50).joinToString("\n")).apply()
        return "Saved to this device's local memory."
    }

    private fun recall(): String {
        val items = context.getSharedPreferences("jarvis_offline_memory", Context.MODE_PRIVATE)
            .getString("items", "").orEmpty().lines().filter { it.isNotBlank() }
        return if (items.isEmpty()) "Your local memory is empty."
        else "Here is what I remember:\n" + items.takeLast(20).joinToString("\n• ", prefix = "• ")
    }

    private fun clearMemory(): String {
        context.getSharedPreferences("jarvis_offline_memory", Context.MODE_PRIVATE).edit().clear().apply()
        return "Local memory cleared."
    }

    private fun navigation(home: Boolean): String {
        val ok = if (home) PhoneControlService.goHome() else PhoneControlService.goBack()
        return if (ok) if (home) "Home screen opened." else "Went back."
        else "Enable Jarvis phone control in Android Accessibility settings first."
    }

    private fun openSystemSettings(action: String, label: String): String {\n        val intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)\n        if (intent.resolveActivity(context.packageManager) == null) return "$label is unavailable on this device."\n        context.startActivity(intent)\n        return "Opening $label. Confirm any changes in Android settings."\n    }\n\n    private fun openAlarm(): String {\n        val intent = Intent(android.provider.AlarmClock.ACTION_SHOW_ALARMS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)\n        if (intent.resolveActivity(context.packageManager) == null) return "No clock app is available."\n        context.startActivity(intent)\n        return "Opening your clock app. Set or confirm the alarm there."\n    }\n\n    private fun openApp(name: String): String {
        if (name.isBlank()) return "Tell me which app to open."
        @Suppress("DEPRECATION")
        val apps = context.packageManager.getInstalledApplications(0)
        val match = apps.firstOrNull {
            context.packageManager.getApplicationLabel(it).toString().equals(name, ignoreCase = true)
        } ?: apps.firstOrNull {
            context.packageManager.getApplicationLabel(it).toString().contains(name, ignoreCase = true)
        } ?: return "I couldn't find an app matching '$name'."
        val launch = context.packageManager.getLaunchIntentForPackage(match.packageName)
            ?: return "That app cannot be launched."
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(launch)
        return "Opening " + context.packageManager.getApplicationLabel(match) + "."
    }
}
