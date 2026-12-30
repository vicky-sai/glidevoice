package com.glidevoice.keyboard

import android.content.Context
import java.io.File
import java.io.FileOutputStream

/**
 * Ultra-lightweight on-device next-word predictor combining:
 * 1. Personal learned bigrams (prevWord -> nextWord:count), persisted to filesDir/user_ngrams.txt
 * 2. Compact built-in everyday English bigram table
 * Zero ML bloat, 100% offline, instant lookup (< 0.1 ms).
 */
class NextWordPredictor(private val context: Context) {

    private val file: File
        get() = File(context.filesDir, "user_ngrams.txt")

    // prevLower -> (nextWord -> count)
    private val userBigrams = HashMap<String, HashMap<String, Int>>()
    private var totalPairs = 0
    private var dirty = false

    @Synchronized
    fun load() {
        userBigrams.clear()
        totalPairs = 0
        val f = file
        if (!f.exists()) return
        try {
            f.readLines(Charsets.UTF_8).forEach { line ->
                val parts = line.split('\t')
                if (parts.size != 3) return@forEach
                val prev = parts[0]
                val next = parts[1]
                val count = parts[2].toIntOrNull() ?: return@forEach
                if (prev.isEmpty() || next.isEmpty() || count <= 0) return@forEach
                val map = userBigrams.getOrPut(prev) { HashMap() }
                if (!map.containsKey(next)) totalPairs++
                map[next] = count
            }
        } catch (_: Exception) {
        }
    }

    @Synchronized
    fun learn(prevWord: String?, currentWord: String) {
        val next = currentWord.trim()
        if (next.isEmpty() || next.length > 24 || !next.all { it.isLetter() || it == '\'' }) return
        val prev = prevWord?.trim()?.lowercase().orEmpty()
        if (prev.isEmpty() || prev.length > 24) return

        val map = userBigrams.getOrPut(prev) { HashMap() }
        val prevCount = map[next] ?: 0
        if (prevCount == 0) {
            if (totalPairs >= MAX_PAIRS) return
            totalPairs++
        }
        map[next] = (prevCount + 1).coerceAtMost(1000)
        dirty = true
    }

    @Synchronized
    fun saveIfDirty() {
        if (!dirty) return
        dirty = false
        try {
            val tmp = File(context.filesDir, "user_ngrams.txt.tmp")
            val sb = StringBuilder()
            for ((prev, nextMap) in userBigrams) {
                for ((next, count) in nextMap) {
                    sb.append(prev).append('\t').append(next).append('\t').append(count).append('\n')
                }
            }
            FileOutputStream(tmp).use { out ->
                out.write(sb.toString().toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            if (file.exists()) file.delete()
            tmp.renameTo(file)
        } catch (_: Exception) {
        }
    }

    @Synchronized
    fun predictNext(prevWord: String?, limit: Int = 3): List<String> {
        val out = ArrayList<String>(limit)
        val seen = HashSet<String>()
        fun addUnique(w: String) {
            val key = w.lowercase()
            if (w.isNotEmpty() && seen.add(key) && out.size < limit) {
                out.add(w)
            }
        }

        val prev = prevWord?.trim()?.lowercase().orEmpty()
        if (prev.isNotEmpty()) {
            // 1. Personal learned pairs (highest priority!)
            userBigrams[prev]?.entries
                ?.sortedByDescending { it.value }
                ?.forEach { addUnique(it.key) }

            // 2. Built-in common English bigrams
            BUILT_IN[prev]?.forEach { addUnique(it) }

            // 3. Sensible general continuations if still fewer than limit
            if (out.size < limit) {
                val general = listOf("to", "the", "and")
                general.forEach { if (it != prev) addUnique(it) }
            }
        }
        return out
    }

    /**
     * Lightweight language-model context probability bonus [0f..1f] for fusing
     * bigram expectations with 2D Gaussian tap clouds and kinematic glide decoding.
     */
    @Synchronized
    fun contextBonus(prevWord: String?, candidate: String): Float {
        val prev = prevWord?.trim()?.lowercase().orEmpty()
        if (prev.isEmpty() || candidate.isEmpty()) return 0f
        val candLower = candidate.lowercase()

        var bonus = 0f
        userBigrams[prev]?.entries?.forEach { (w, count) ->
            if (w.equals(candLower, ignoreCase = true)) {
                bonus = maxOf(bonus, (0.55f + 0.12f * count).coerceAtMost(1.0f))
            }
        }
        val builtIn = BUILT_IN[prev]
        if (builtIn != null) {
            val idx = builtIn.indexOfFirst { it.equals(candLower, ignoreCase = true) }
            if (idx >= 0) {
                val bi = when (idx) {
                    0 -> 0.50f
                    1 -> 0.36f
                    else -> 0.25f
                }
                bonus = maxOf(bonus, bi)
            }
        }
        return bonus
    }

    companion object {
        private const val MAX_PAIRS = 1500

        private val BUILT_IN: Map<String, List<String>> = mapOf(
            "i" to listOf("am", "have", "will"),
            "i'm" to listOf("going", "not", "good"),
            "im" to listOf("going", "on", "here"),
            "i'll" to listOf("be", "let", "check"),
            "i've" to listOf("been", "got", "done"),
            "you" to listOf("are", "can", "have"),
            "we" to listOf("are", "can", "will"),
            "they" to listOf("are", "have", "will"),
            "he" to listOf("is", "was", "will"),
            "she" to listOf("is", "was", "will"),
            "it" to listOf("is", "was", "will"),
            "this" to listOf("is", "one", "week"),
            "that" to listOf("is", "was", "would"),
            "there" to listOf("is", "are", "was"),
            "the" to listOf("best", "same", "next"),
            "a" to listOf("lot", "little", "few"),
            "an" to listOf("email", "hour", "update"),
            "to" to listOf("the", "be", "get"),
            "of" to listOf("the", "course", "my"),
            "in" to listOf("the", "a", "my"),
            "on" to listOf("the", "my", "time"),
            "at" to listOf("the", "home", "least"),
            "for" to listOf("the", "you", "me"),
            "with" to listOf("the", "you", "me"),
            "from" to listOf("the", "my", "here"),
            "about" to listOf("the", "it", "this"),
            "is" to listOf("a", "the", "not"),
            "are" to listOf("you", "we", "they"),
            "was" to listOf("a", "just", "not"),
            "were" to listOf("you", "not", "all"),
            "be" to listOf("there", "able", "back"),
            "been" to listOf("a", "to", "busy"),
            "have" to listOf("a", "to", "been"),
            "has" to listOf("been", "to", "a"),
            "had" to listOf("a", "to", "been"),
            "do" to listOf("you", "not", "it"),
            "does" to listOf("not", "it", "that"),
            "did" to listOf("you", "not", "it"),
            "can" to listOf("you", "we", "be"),
            "could" to listOf("you", "be", "not"),
            "will" to listOf("be", "let", "check"),
            "would" to listOf("be", "like", "you"),
            "should" to listOf("be", "we", "I"),
            "not" to listOf("sure", "yet", "a"),
            "no" to listOf("worries", "problem", "one"),
            "yes" to listOf("please", "sure", "it"),
            "ok" to listOf("sure", "thanks", "got"),
            "okay" to listOf("sure", "thanks", "done"),
            "hi" to listOf("there", "how", "I"),
            "hey" to listOf("how", "there", "can"),
            "hello" to listOf("how", "there", "everyone"),
            "good" to listOf("morning", "night", "to"),
            "thank" to listOf("you", "god", "goodness"),
            "thanks" to listOf("for", "a", "again"),
            "please" to listOf("let", "send", "share"),
            "sorry" to listOf("for", "about", "I"),
            "what" to listOf("is", "are", "about"),
            "when" to listOf("are", "is", "you"),
            "where" to listOf("are", "is", "we"),
            "why" to listOf("is", "are", "not"),
            "who" to listOf("is", "are", "will"),
            "how" to listOf("are", "is", "to"),
            "let" to listOf("me", "us", "you"),
            "make" to listOf("sure", "it", "a"),
            "need" to listOf("to", "a", "some"),
            "want" to listOf("to", "me", "you"),
            "going" to listOf("to", "on", "home"),
            "got" to listOf("it", "to", "a"),
            "get" to listOf("it", "back", "the"),
            "go" to listOf("to", "ahead", "home"),
            "come" to listOf("to", "back", "over"),
            "see" to listOf("you", "the", "if"),
            "call" to listOf("me", "you", "back"),
            "send" to listOf("me", "it", "the"),
            "share" to listOf("the", "it", "with"),
            "check" to listOf("the", "it", "out"),
            "take" to listOf("care", "a", "some"),
            "give" to listOf("me", "it", "a"),
            "tell" to listOf("me", "him", "her"),
            "ask" to listOf("me", "him", "her"),
            "know" to listOf("if", "what", "that"),
            "think" to listOf("so", "it", "we"),
            "hope" to listOf("you", "it", "this"),
            "sure" to listOf("no", "let", "will"),
            "happy" to listOf("birthday", "to", "new"),
            "next" to listOf("word", "time", "week"),
            "last" to listOf("week", "night", "time"),
            "right" to listOf("now", "away", "here"),
            "just" to listOf("wanted", "checking", "a"),
            "also" to listOf("I", "we", "the"),
            "still" to listOf("on", "here", "working"),
            "very" to listOf("good", "much", "nice"),
            "really" to listOf("good", "appreciate", "like"),
            "all" to listOf("the", "good", "right"),
            "my" to listOf("phone", "home", "friend"),
            "your" to listOf("time", "phone", "help"),
            "our" to listOf("plan", "team", "meeting"),
            "so" to listOf("much", "good", "I"),
            "but" to listOf("I", "it", "we"),
            "and" to listOf("I", "the", "also"),
            "if" to listOf("you", "it", "we"),
            "because" to listOf("of", "I", "it"),
            "basically" to listOf("the", "it", "I"),
            "actually" to listOf("I", "it", "we"),
            "maybe" to listOf("we", "tomorrow", "later"),
            "tomorrow" to listOf("morning", "evening", "at"),
            "today" to listOf("is", "at", "we"),
            "yesterday" to listOf("I", "we", "night"),
            "tonight" to listOf("at", "we", "I"),
            "morning" to listOf("everyone", "all", "how"),
            "night" to listOf("everyone", "take", "see"),
            "work" to listOf("on", "with", "today"),
            "time" to listOf("to", "for", "is"),
            "way" to listOf("to", "home", "back"),
            "day" to listOf("ahead", "at", "is"),
            "looks" to listOf("good", "great", "like"),
            "sounds" to listOf("good", "great", "like"),
            "feels" to listOf("good", "great", "like"),
            "one" to listOf("more", "minute", "thing"),
            "some" to listOf("time", "rest", "help"),
            "any" to listOf("updates", "idea", "time"),
            "every" to listOf("day", "time", "one"),
            "much" to listOf("better", "appreciated", "more"),
            "more" to listOf("than", "info", "details"),
            "better" to listOf("than", "to", "now"),
            "ready" to listOf("to", "for", "now"),
            "done" to listOf("with", "for", "already"),
            "free" to listOf("to", "now", "tomorrow"),
            "busy" to listOf("right", "now", "today"),
            "home" to listOf("now", "safe", "soon"),
            "phone" to listOf("number", "is", "call"),
            "message" to listOf("me", "you", "when"),
            "email" to listOf("me", "you", "address"),
            "meeting" to listOf("at", "is", "tomorrow"),
            "plan" to listOf("is", "for", "tomorrow"),
            "already" to listOf("done", "sent", "got")
        )
    }
}
