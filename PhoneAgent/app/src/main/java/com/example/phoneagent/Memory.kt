package com.example.phoneagent

import org.json.JSONArray
import org.json.JSONObject

data class Note(val id: Long, val text: String, val ts: Long)

/** Small on-device notebook the agent can use. Stored encrypted. Only saved when you ask. */
object Memory {
    private val notes = ArrayList<Note>()

    @Synchronized
    fun load() {
        notes.clear()
        try {
            val arr = JSONArray(Store.getRaw("memory") ?: "[]")
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                notes.add(Note(o.getLong("id"), o.getString("t"), o.optLong("ts")))
            }
        } catch (e: Exception) { Diag.log("memory load failed: ${e.javaClass.simpleName}") }
    }

    private fun save() {
        val arr = JSONArray()
        notes.forEach { arr.put(JSONObject().put("id", it.id).put("t", it.text).put("ts", it.ts)) }
        Store.setRaw("memory", arr.toString())
    }

    @Synchronized fun all(): List<Note> = notes.toList()

    @Synchronized
    fun add(text: String): String {
        val t = text.trim()
        MemoryRules.validate(t)?.let { return it }
        if (notes.any { it.text.equals(t, true) }) return "Already saved."
        val id = (notes.maxOfOrNull { it.id } ?: 0L) + 1
        notes.add(Note(id, t, System.currentTimeMillis()))
        while (notes.size > 100) notes.removeAt(0)
        save()
        return "Saved to memory: $t"
    }

    @Synchronized
    fun removeById(id: Long): Boolean {
        val ok = notes.removeAll { it.id == id }
        if (ok) save()
        return ok
    }

    @Synchronized
    fun remove(idText: String): String {
        val id = idText.filter { it.isDigit() }.toLongOrNull() ?: return "No such note."
        return if (removeById(id)) "Forgot note m$id." else "No such note."
    }

    @Synchronized
    fun clear() { notes.clear(); save() }

    private val STOP_WORDS = setOf(
        "the", "and", "for", "with", "that", "this", "from", "have", "your", "you", "are",
        "was", "were", "will", "would", "could", "should", "what", "when", "where", "which",
        "there", "their", "them", "then", "than", "into", "onto", "about", "also", "just",
        "please", "make", "does", "doing", "done", "want", "need", "some", "very", "more",
    )
    private fun terms(value: String): Set<String> =
        value.lowercase().split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.length >= 3 && it !in STOP_WORDS }.toSet()

    /** Match whole normalized words, rank by overlap, then add a small recent fallback. */
    @Synchronized
    fun relevant(task: String, limit: Int = 12): List<Note> {
        if (limit <= 0 || notes.isEmpty()) return emptyList()
        val words = terms(task)
        val hits = notes.map { note ->
            val overlap = words.intersect(terms(note.text)).size
            val phrase = task.trim().length >= 8 && note.text.contains(task.trim(), ignoreCase = true)
            note to (overlap + if (phrase) 3 else 0)
        }.filter { it.second > 0 }
            .sortedWith(compareByDescending<Pair<Note, Int>> { it.second }.thenByDescending { it.first.ts })
            .map { it.first }
        val recent = notes.sortedByDescending { it.ts }.take(3)
        return (hits + recent).distinctBy { it.id }.take(limit)
    }
}
