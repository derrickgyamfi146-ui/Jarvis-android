package com.example.phoneagent

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore

enum class Protocol { ANTHROPIC, OPENAI }

data class Preset(
    val id: String,
    val label: String,
    val protocol: Protocol,
    val baseUrl: String,
    val model: String,
    val hint: String,
)

val PRESETS = listOf(
    Preset("openrouter-free", "OpenRouter Free", Protocol.OPENAI, "https://openrouter.ai/api/v1", "openrouter/free", "Automatically selects an available free model; provider usage limits apply"),
    Preset("sonnet-5-6", "Claude Sonnet 5.6", Protocol.ANTHROPIC, "https://api.anthropic.com", "claude-sonnet-5-6", "Best balance of speed and skill (recommended)"),
    Preset("sonnet-5-5", "Claude Sonnet 5.5", Protocol.ANTHROPIC, "https://api.anthropic.com", "claude-sonnet-5-5", "Previous generation, still strong"),
    Preset("opus-5-6", "Claude Opus 5.6", Protocol.ANTHROPIC, "https://api.anthropic.com", "claude-opus-5-6", "Most capable, slower and pricier"),
    Preset("fable-5-2", "Claude Fable 5.2", Protocol.ANTHROPIC, "https://api.anthropic.com", "claude-fable-5-2", "Advanced reasoning for demanding tasks"),
    Preset("haiku-5-5", "Claude Haiku 5.5", Protocol.ANTHROPIC, "https://api.anthropic.com", "claude-haiku-5-5", "Fast and lower-cost"),
    Preset("openai", "OpenAI", Protocol.OPENAI, "https://api.openai.com/v1", "", "Type a vision-capable model ID"),
    Preset("openrouter", "OpenRouter", Protocol.OPENAI, "https://openrouter.ai/api/v1", "", "One key, many models"),
    Preset("gemini", "Gemini", Protocol.OPENAI, "https://generativelanguage.googleapis.com/v1beta/openai", "", "Google's OpenAI-compatible endpoint"),
    Preset("custom", "Custom endpoint", Protocol.OPENAI, "", "", "HTTPS server, or http://localhost (e.g. Ollama in Termux)"),
)
val CUSTOM_PRESET = PRESETS.lastIndex

/** Encrypted on-device settings. API keys never leave the phone except in requests to your chosen provider. */
object Store {
    private lateinit var p: SharedPreferences
    lateinit var appContext: Context
    val rev = MutableStateFlow(0)
    @Volatile var resetNotice = false

    private fun open(c: Context, requestStrongBox: Boolean): SharedPreferences {
        val mk = MasterKey.Builder(c)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .setRequestStrongBoxBacked(requestStrongBox)
            .build()
        return EncryptedSharedPreferences.create(
            c, "agent_prefs", mk,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        ).also { it.all }
    }

    private fun resetEncryptedStorage(c: Context) {
        try { c.deleteSharedPreferences("agent_prefs") } catch (_: Exception) {}
        try {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
                .deleteEntry(MasterKey.DEFAULT_MASTER_KEY_ALIAS)
        } catch (_: Exception) {}
    }

    fun init(c: Context) {
        appContext = c.applicationContext
        p = try {
            try {
                open(c, requestStrongBox = true)
            } catch (strongBoxError: Exception) {
                Diag.log("StrongBox unavailable; using Android Keystore fallback (${strongBoxError.javaClass.simpleName})")
                open(c, requestStrongBox = false)
            }
        } catch (storageError: Exception) {
            Diag.log("encrypted storage could not be opened; resetting app data (${storageError.javaClass.simpleName})")
            resetEncryptedStorage(c)
            resetNotice = true
            open(c, requestStrongBox = false)
        }
    }

    private fun put(k: String, v: Any) {
        p.edit().apply {
            when (v) {
                is String -> putString(k, v)
                is Int -> putInt(k, v)
                is Boolean -> putBoolean(k, v)
            }
        }.apply()
        rev.value = rev.value + 1
    }

    fun getRaw(k: String): String? = p.getString(k, null)
    fun setRaw(k: String, v: String) { p.edit().putString(k, v).apply() }

    var preset: Int
        get() = PRESETS.indexOfFirst { it.id == p.getString("preset_id", PRESETS[0].id) }.let { if (it < 0) 0 else it }
        set(v) = put("preset_id", PRESETS[v].id)

    private val pid get() = PRESETS[preset].id
    val protocol: Protocol get() = PRESETS[preset].protocol

    var baseUrl: String
        get() = p.getString("base_$pid", PRESETS[preset].baseUrl) ?: ""
        set(v) = put("base_$pid", v)

    var model: String
        get() = p.getString("model_$pid", PRESETS[preset].model) ?: ""
        set(v) = put("model_$pid", v)

    var apiKey: String
        get() = p.getString("key_$pid", "") ?: ""
        set(v) = put("key_$pid", v)

    /** Screenshot consent is kept separately and tied to the selected endpoint. */
    var vision: Boolean
        get() {
            val endpoint = baseUrl.trim().trimEnd('/')
            return endpoint.isNotBlank() && p.getString("vision_endpoint", null) == endpoint
        }
        set(v) {
            val endpoint = baseUrl.trim().trimEnd('/')
            p.edit().apply {
                if (v && endpoint.isNotBlank()) putString("vision_endpoint", endpoint)
                else remove("vision_endpoint")
            }.apply()
            rev.value = rev.value + 1
        }

    /** Screen text is shared only after explicit consent for the currently configured endpoint. */
    var screenSharingEnabled: Boolean
        get() {
            val endpoint = baseUrl.trim().trimEnd('/')
            return endpoint.isNotBlank() && p.getString("screen_share_endpoint", null) == endpoint
        }
        set(v) {
            val endpoint = baseUrl.trim().trimEnd('/')
            p.edit().apply {
                if (v && endpoint.isNotBlank()) putString("screen_share_endpoint", endpoint)
                else remove("screen_share_endpoint")
            }.apply()
            rev.value = rev.value + 1
        }

    fun saveModelOptions(options: List<ModelOption>) {
        val array = JSONArray()
        options.forEach { option ->
            array.put(JSONObject()
                .put("id", option.id)
                .put("name", option.name)
                .put("free", option.free)
                .put("images", option.images))
        }
        p.edit().putString("models_$pid", array.toString()).apply()
    }

    fun savedModelOptions(): List<ModelOption> = try {
        val array = JSONArray(p.getString("models_$pid", "[]"))
        (0 until array.length()).mapNotNull { i ->
            val item = array.optJSONObject(i) ?: return@mapNotNull null
            val id = item.optString("id")
            if (id.isBlank()) null else ModelOption(
                id, item.optString("name", id), item.optBoolean("free"), item.optBoolean("images")
            )
        }
    } catch (_: Exception) { emptyList() }

    @Volatile var pendingAttachmentUri: String = ""
    @Volatile var pendingAttachmentMime: String = ""
    @Volatile var pendingAttachmentName: String = ""

    var wakeWord: Boolean
        get() = p.getBoolean("wake_word", false)
        set(v) = put("wake_word", v)
    var speakReplies: Boolean
        get() = p.getBoolean("speak_replies", false)
        set(v) = put("speak_replies", v)
    var assistantName: String
        get() = p.getString("assistant_name", "Phone Agent") ?: "Phone Agent"
        set(v) = put("assistant_name", v.trim().ifBlank { "Phone Agent" }.take(32))
    var personality: String
        get() = p.getString("personality", "friendly") ?: "friendly"
        set(v) = put("personality", v)
    var voiceSpeed: Float
        get() = p.getInt("voice_speed", 100).coerceIn(70, 140) / 100f
        set(v) = put("voice_speed", (v * 100).toInt().coerceIn(70, 140))
    var replyLength: Int
        get() = p.getInt("reply_length", 1).coerceIn(0, 2)
        set(v) = put("reply_length", v.coerceIn(0, 2))
    var appearance: String
        get() = p.getString("appearance", "system") ?: "system"
        set(v) = put("appearance", v)

    var maxSteps: Int
        get() = p.getInt("max_steps", 30)
        set(v) = put("max_steps", v)

    /** 0 = smart (ask for risky actions), 1 = ask before every tap/keystroke */
    var approval: Int
        get() = p.getInt("approval", 0)
        set(v) = put("approval", v)

    fun ready() = model.isNotBlank() && baseUrl.isNotBlank() && UrlGuard.check(baseUrl) == null &&
        (apiKey.isNotBlank() || preset == CUSTOM_PRESET)

    fun modelLabel() = PRESETS[preset].label +
        if (model.isNotBlank() && protocol == Protocol.OPENAI) " · $model" else ""

    fun clearKey() {
        Agent.stop()
        p.edit().remove("key_$pid").apply()
        rev.value = rev.value + 1
    }

    /** Removes keys, settings, memory and chat history. */
    fun wipeAll() {
        p.edit().clear().apply()
        Memory.load()
        Agent.clear(force = true)
        rev.value = rev.value + 1
    }
}