package com.example.phoneagent

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** In-memory troubleshooting log. Never records screen content, typed text or keys. */
object Diag {
    private val lines = ArrayDeque<String>()
    private val LONG_TOKEN = Regex("[A-Za-z0-9_\\-]{32,}")

    @Synchronized
    fun log(s: String) {
        val t = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        lines.addLast("$t ${LONG_TOKEN.replace(s, "***").take(4000)}")
        while (lines.size > 150) lines.removeFirst()
    }

    @Synchronized
    fun dump(): String = lines.joinToString("\n")
}
