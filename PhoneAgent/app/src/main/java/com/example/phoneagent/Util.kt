package com.example.phoneagent

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

object Util {
    /** Extracts one complete JSON object, tolerating Markdown fences and surrounding text. */
    fun parseJson(raw: String): JSONObject? {
        val source = raw.trim().removePrefix("```json").removePrefix("```")
            .removeSuffix("```").trim()
        var start = source.indexOf('{')
        while (start >= 0) {
            var depth = 0
            var quoted = false
            var escaped = false
            for (i in start until source.length) {
                val ch = source[i]
                if (quoted) {
                    if (escaped) escaped = false
                    else if (ch == '\\\\') escaped = true
                    else if (ch == '"') quoted = false
                } else {
                    when (ch) {
                        '"' -> quoted = true
                        '{' -> depth++
                        '}' -> {
                            depth--
                            if (depth == 0) {
                                try { return JSONObject(source.substring(start, i + 1)) } catch (_: Exception) { break }
                            }
                        }
                    }
                }
            }
            start = source.indexOf('{', start + 1)
        }
        return null
    }

    /** Converts model JSON into safe UI text. Internal reasoning is never returned. */
    fun safeChatText(raw: String): String {
        val obj = parseJson(raw)
        if (obj != null) {
            val action = obj.optJSONObject("action") ?: obj
            return when (action.optString("type")) {
                "ask_user" -> action.optString("question").trim()
                "done" -> action.optString("summary").trim()
                "fail" -> action.optString("reason").trim()
                else -> ""
            }
        }
        val trimmed = raw.trim()
        if (trimmed.startsWith("{") || trimmed.startsWith("```")) return ""
        return trimmed
    }

    /** "btn_sendMessage" -> "btn send Message" so keyword checks can see view IDs. */
    fun idWords(id: String): String =
        id.replace('_', ' ').replace('-', ' ').replace(Regex("([a-z0-9])([A-Z])"), "$1 $2")
}

/** Keeps API keys off plain HTTP. http:// is only allowed for this device itself. */
object UrlGuard {
    private val LOCAL = setOf("localhost", "127.0.0.1", "::1", "[::1]", "10.0.2.2")

    fun check(base: String): String? {
        val u = base.trim().toHttpUrlOrNull() ?: return "The base URL is not a valid web address."
        if (u.username.isNotEmpty() || u.password.isNotEmpty() || u.query != null || u.fragment != null) {
            return "Remove credentials, query parameters and fragments from the base URL. Put the API key in the API key field."
        }
        if (u.scheme == "https") return null
        if (u.host in LOCAL) return null
        return "Plain http:// is blocked for remote servers to protect your API key. Use https://."
    }
}

/** Rules for what may be stored in the agent's memory. */
object MemoryRules {
    private val SECRET = Regex(
        "(?i)(password|passcode|passphrase|\\bpin\\b|\\botp\\b|one[- ]time|\\bcvv\\b|\\bcvc\\b|card number|api[- ]?key|secret|token|private key|seed phrase|sk-[a-z0-9]{8,})"
    )
    private val LONG_DIGITS = Regex("(?:\\d[ -]?){9,}")

    fun validate(text: String): String? {
        val t = text.trim()
        if (t.isEmpty()) return "Nothing to save."
        if (t.length > 300) return "Too long to save (max 300 characters)."
        if (SECRET.containsMatchIn(t) || LONG_DIGITS.containsMatchIn(t)) {
            return "Not saved: notes can't contain passwords, PINs, codes, keys or long numbers."
        }
        return null
    }
}
