package com.jarvis.assistant

import android.content.Context
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

class VoiceApi(context: Context) {
    private val app = context.applicationContext
    private val client = OkHttpClient.Builder().callTimeout(90, TimeUnit.SECONDS).build()
    private fun apiKey(which: String): String = SecureStore.read(app, which).ifBlank {
        error("Please add your API keys in Settings.")
    }
    fun transcribe(file: File): String {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("model", "whisper-large-v3-turbo")
            .addFormDataPart("file", file.name, file.asRequestBody("audio/mp4".toMediaType())).build()
        val req = Request.Builder().url("https://api.groq.com/openai/v1/audio/transcriptions")
            .header("Authorization", "Bearer " + apiKey("groq")).post(body).build()
        client.newCall(req).execute().use { res ->
            val text = res.body?.string().orEmpty()
            if (!res.isSuccessful) error("Speech recognition error: $text")
            return JSONObject(text).optString("text").ifBlank { error("No speech detected.") }
        }
    }
    fun reply(prompt: String): String {
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", "You are Jarvis, a concise, polite British butler-style assistant. Address the user as sir. Be honest and safety-conscious. Ask before consequential actions."))
            .put(JSONObject().put("role", "user").put("content", prompt))
        val data = JSONObject().put("model", "llama-3.3-70b-versatile").put("messages", messages).put("max_tokens", 500)
        val req = Request.Builder().url("https://api.groq.com/openai/v1/chat/completions")
            .header("Authorization", "Bearer " + apiKey("groq"))
            .post(data.toString().toRequestBody("application/json".toMediaType())).build()
        client.newCall(req).execute().use { res ->
            val text = res.body?.string().orEmpty()
            if (!res.isSuccessful) error("Assistant error: $text")
            return JSONObject(text).getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content").trim()
        }
    }
    fun speak(text: String): ByteArray {
        val data = JSONObject().put("text", text).put("model_id", "eleven_multilingual_v2")
            .put("voice_settings", JSONObject().put("stability", 0.5).put("similarity_boost", 0.75))
        val req = Request.Builder().url("https://api.elevenlabs.io/v1/text-to-speech/cBTYF7NiJbR8Bvmdeuse")
            .header("xi-api-key", apiKey("eleven")).header("Accept", "audio/mpeg")
            .post(data.toString().toRequestBody("application/json".toMediaType())).build()
        client.newCall(req).execute().use { res ->
            if (!res.isSuccessful) error("Speech output error: " + res.body?.string().orEmpty())
            return res.body?.bytes() ?: error("No audio received.")
        }
    }
}
