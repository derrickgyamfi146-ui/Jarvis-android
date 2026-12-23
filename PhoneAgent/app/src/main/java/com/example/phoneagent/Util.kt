package com.example.phoneagent

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

object Util {
    /** Extracts the first {...} JSON object from a model reply (tolerates code fences and chatter). */
    fun parseJson(raw: String): JSONObject? {
        val s = raw.indexOf('{')
        val e = raw.lastIndexOf('}')
        if (s < 0 || e <= s) return null
        return try { JSONObject(raw.substring(s, e + 1)) } catch (_: Exception) { null }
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
