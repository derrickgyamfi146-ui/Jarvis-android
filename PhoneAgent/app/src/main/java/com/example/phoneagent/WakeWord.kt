package com.example.phoneagent

import android.Manifest
import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.app.NotificationCompat

/** "Hey <name>" listener, hosted by the accessibility service. Ignores speech while the phone is locked. */
class WakeWord(private val ctx: Context) {
    private val h = Handler(Looper.getMainLooper())
    private var sr: SpeechRecognizer? = null
    private var shown = false
    private var commandUntil = 0L
    private var onDeviceFailed = false

    companion object { @Volatile var holdUntil = 0L }

    private val tick = object : Runnable {
        override fun run() {
            val on = Store.wakeWord &&
                ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED &&
                SpeechRecognizer.isRecognitionAvailable(ctx)
            notice(on)
            val locked = ctx.getSystemService(KeyguardManager::class.java).isKeyguardLocked
            if (!on || locked || Agent.running.value || SystemClock.uptimeMillis() < holdUntil) release()
            else if (sr == null) listen()
            h.postDelayed(this, 1500)
        }
    }

    fun start() { h.post(tick) }
    fun stop() { h.removeCallbacksAndMessages(null); release(); notice(false) }

    private fun release() { try { sr?.destroy() } catch (_: Exception) {}; sr = null }

    private fun listen() {
        val r = if (!onDeviceFailed && Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx))
            SpeechRecognizer.createOnDeviceSpeechRecognizer(ctx) else SpeechRecognizer.createSpeechRecognizer(ctx)
        sr = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle?) {
                heard(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty())
                release()
            }
            override fun onError(error: Int) {
                if (error == 12 || error == 13) onDeviceFailed = true // language not supported or unavailable
                release()
            }
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        r.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM))
    }

    private fun heard(text: String) {
        val names = listOf(Store.assistantName, "agent").joinToString("|") { Regex.escape(it) }
        val m = Regex("(?i)\\bhey[,]?\\s+($names)\\b").find(text)
        val command = when {
            m != null -> text.substring(m.range.last + 1).trim(' ', ',', '.')
            SystemClock.uptimeMillis() < commandUntil -> text.trim()
            else -> return
        }
        if (command.isEmpty()) {
            commandUntil = SystemClock.uptimeMillis() + 10_000
            android.widget.Toast.makeText(ctx, "Listening…", android.widget.Toast.LENGTH_SHORT).show()
        } else {
            commandUntil = 0
            Agent.start(command)
        }
    }

    private fun notice(on: Boolean) {
        if (on == shown) return
        shown = on
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (!on) { nm.cancel(4102); return }
        nm.createNotificationChannel(NotificationChannel("wake", "Wake word", NotificationManager.IMPORTANCE_LOW))
        try { nm.notify(4102, NotificationCompat.Builder(ctx, "wake").setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Wake word is on").setContentText("Say “Hey ${Store.assistantName}”. Turn off in Settings.")
            .setOngoing(true).build()) } catch (e: SecurityException) { Diag.log("wake notice blocked") }
    }
}
