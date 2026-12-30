package com.glidevoice.keyboard

import android.content.Context
import java.io.File
import java.io.FileOutputStream

/**
 * Lightweight on-device custom dictionary stored in filesDir/custom_dict.txt.
 * Preserves the user's preferred casing (e.g. "Manni", "Sairam", "dhan") and syncs
 * cleanly between MainActivity and GlideVoiceIME via Prefs.customDictVersion.
 */
class CustomDictionary(private val context: Context) {

    private val file: File
        get() = File(context.filesDir, "custom_dict.txt")

    private val words = LinkedHashMap<String, String>() // lowercase -> preferred casing

    @Synchronized
    fun load(): List<String> {
        words.clear()
        val f = file
        if (f.exists()) {
            try {
                f.readLines(Charsets.UTF_8).forEach { line ->
                    val w = line.trim()
                    if (isValidWord(w)) {
                        words[w.lowercase()] = w
                    }
                }
            } catch (_: Exception) {
            }
        }
        return words.values.toList()
    }

    @Synchronized
    fun getAll(): List<String> = words.values.toList()

    @Synchronized
    fun contains(word: String): Boolean = words.containsKey(word.lowercase())

    @Synchronized
    fun add(raw: String, prefs: Prefs): List<String> {
        val added = ArrayList<String>()
        raw.split(Regex("[,;\\s]+")).forEach { token ->
            val w = token.trim()
            if (isValidWord(w)) {
                val key = w.lowercase()
                if (words[key] != w) {
                    words[key] = w
                    added.add(w)
                }
            }
        }
        if (added.isNotEmpty()) {
            save()
            prefs.customDictVersion = prefs.customDictVersion + 1
        }
        return added
    }

    @Synchronized
    fun remove(word: String, prefs: Prefs): Boolean {
        val removed = words.remove(word.lowercase()) != null
        if (removed) {
            save()
            prefs.customDictVersion = prefs.customDictVersion + 1
        }
        return removed
    }

    private fun isValidWord(w: String): Boolean {
        return w.length in 1..32 && w.all { it.isLetter() || it == '\'' || it == '-' }
    }

    private fun save() {
        try {
            val tmp = File(context.filesDir, "custom_dict.txt.tmp")
            FileOutputStream(tmp).use { out ->
                val data = words.values.joinToString("\n")
                out.write(data.toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            if (file.exists()) file.delete()
            tmp.renameTo(file)
        } catch (_: Exception) {
        }
    }
}
