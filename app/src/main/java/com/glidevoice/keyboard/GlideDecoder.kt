package com.glidevoice.keyboard

import android.content.Context
import android.graphics.PointF
import java.io.BufferedReader
import java.io.InputStreamReader
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Lightweight, fast geometric glide/swipe decoder + prefix completer backed by a
 * frequency-ranked 25k English dictionary. Zero external dependencies.
 */
class GlideDecoder {

    private class WordEntry(
        val word: String,
        val freqBonus: Float,
        val first: Int,
        val last: Int,
        val dedupLen: Int,
        val idealPath: FloatArray,      // N * 2 absolute key-normalized coords
        val idealCentered: FloatArray,  // N * 2 mean-centered shape coords
        val idealLength: Float
    )

    @Volatile
    var isLoaded: Boolean = false
        private set

    private var words: Array<String> = emptyArray()
    private var wordRank: HashMap<String, Int> = HashMap(25000)
    private var customPreferred: LinkedHashMap<String, String> = LinkedHashMap()
    private var entries: Array<WordEntry> = emptyArray()
    private var buckets: Array<IntArray> = emptyArray()
    private var rawWords: ArrayList<Pair<String, Long>> = ArrayList()
    private val keyX = FloatArray(26)
    private val keyY = FloatArray(26)

    // Default normalized QWERTY coordinates (0..1 width, 0..1 height of 3 alpha rows)
    init {
        setDefaultLayout()
    }

    private fun setDefaultLayout() {
        val rows = arrayOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
        val offsets = floatArrayOf(0.5f, 1.0f, 1.5f)
        for (r in rows.indices) {
            val row = rows[r]
            val y = (r + 0.5f) / 3.0f
            for (c in row.indices) {
                val idx = row[c] - 'a'
                keyX[idx] = (c + offsets[r]) / 10.0f
                keyY[idx] = y
            }
        }
    }

    fun updateKeyLayout(letterCenters: Map<Char, PointF>, width: Float, height: Float) {
        if (width <= 0f || height <= 0f || letterCenters.size < 26) return
        var changed = false
        for (ch in 'a'..'z') {
            val pt = letterCenters[ch] ?: continue
            val nx = pt.x / width
            val ny = pt.y / height
            val i = ch - 'a'
            if (kotlin.math.abs(keyX[i] - nx) > 0.01f || kotlin.math.abs(keyY[i] - ny) > 0.01f) {
                keyX[i] = nx
                keyY[i] = ny
                changed = true
            }
        }
        if (changed && rawWords.isNotEmpty()) {
            rebuildIndex()
        }
    }

    fun loadFromAssets(context: Context) {
        if (isLoaded) return
        val list = ArrayList<Pair<String, Long>>(25000)
        try {
            context.assets.open("en_25k.tsv").use { stream ->
                BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).useLines { seq ->
                    for (line in seq) {
                        val tab = line.indexOf('\t')
                        if (tab <= 0) continue
                        val w = line.substring(0, tab)
                        val count = line.substring(tab + 1).toLongOrNull() ?: 1L
                        list.add(w to count)
                    }
                }
            }
        } catch (_: Exception) {
            return
        }
        rawWords = list
        words = Array(list.size) { list[it].first }
        val ranks = HashMap<String, Int>(list.size * 4 / 3 + 16)
        for (i in list.indices) {
            ranks[list[i].first] = i
        }
        wordRank = ranks
        rebuildIndex()
        isLoaded = true
    }

    @Synchronized
    fun setCustomWords(list: List<String>) {
        val next = LinkedHashMap<String, String>(list.size)
        for (w in list) {
            val trimmed = w.trim()
            if (trimmed.isNotEmpty()) {
                next[trimmed.lowercase()] = trimmed
            }
        }
        if (next == customPreferred) return
        customPreferred = next
        if (rawWords.isNotEmpty()) {
            rebuildIndex()
        }
    }

    @Synchronized
    private fun rebuildIndex() {
        val list = rawWords
        if (list.isEmpty()) return

        val maxFreq = list[0].second.toDouble().coerceAtLeast(10.0)
        val logMax = ln(maxFreq)
        val tmpBuckets = Array(26 * 26) { ArrayList<Int>(16) }
        val built = ArrayList<WordEntry>(list.size + customPreferred.size)

        fun addEntry(displayWord: String, lowerWord: String, freqBonus: Float) {
            if (lowerWord.isEmpty() || !lowerWord.all { it in 'a'..'z' }) return
            val first = lowerWord[0] - 'a'
            val last = lowerWord[lowerWord.length - 1] - 'a'
            if (first !in 0..25 || last !in 0..25) return

            val dedup = StringBuilder(lowerWord.length)
            var prev = '\u0000'
            for (ch in lowerWord) {
                if (ch != prev) {
                    dedup.append(ch)
                    prev = ch
                }
            }
            if (dedup.length < 2) return

            val rawPts = FloatArray(dedup.length * 2)
            for (i in dedup.indices) {
                val ki = dedup[i] - 'a'
                rawPts[i * 2] = keyX[ki]
                rawPts[i * 2 + 1] = keyY[ki]
            }

            val len = polylineLength(rawPts)
            val ideal = resample(rawPts, SAMPLES)
            val centered = centerPath(ideal)
            val entryIdx = built.size
            built.add(
                WordEntry(
                    word = displayWord,
                    freqBonus = freqBonus,
                    first = first,
                    last = last,
                    dedupLen = dedup.length,
                    idealPath = ideal,
                    idealCentered = centered,
                    idealLength = len
                )
            )
            tmpBuckets[first * 26 + last].add(entryIdx)
        }

        // Custom dictionary words come first with a strong priority boost
        for ((lower, preferred) in customPreferred) {
            addEntry(preferred, lower, 0.96f)
        }

        for (idx in list.indices) {
            val (w, count) = list[idx]
            if (w.isEmpty() || customPreferred.containsKey(w)) continue
            val logNorm = (ln(count.toDouble().coerceAtLeast(1.0)) / logMax).toFloat().coerceIn(0f, 1f)
            addEntry(w, w, logNorm)
        }

        entries = built.toTypedArray()
        buckets = Array(26 * 26) { tmpBuckets[it].toIntArray() }
    }

    fun isKnownWord(word: String): Boolean {
        if (!isLoaded || word.isEmpty()) return true
        val lower = word.lowercase()
        return customPreferred.containsKey(lower) || wordRank.containsKey(lower)
    }

    /**
     * Suggest top prefix completions (prioritizing Custom Dictionary words) plus
     * 1-edit spell-check corrections when mistyped.
     *
     * Returns (suggestions, isUnknownWordAtFirstSlot).
     * When the word is unknown, slot 0 is the exact typed word so 1 tap keeps AND saves it
     * to the Custom Dictionary, while slots 1..2 offer spell corrections.
     */
    fun suggestForTyping(prefix: String, spellCheck: Boolean, limit: Int = 3): Pair<List<String>, Boolean> {
        if (!isLoaded || prefix.isEmpty()) return emptyList<String>() to false
        val p = prefix.lowercase()
        val prefixes = ArrayList<String>(limit)
        val seen = HashSet<String>()
        var exact: String? = null

        // 1. Custom dictionary matches always get top priority with preferred casing
        for ((lower, preferred) in customPreferred) {
            if (lower == p) {
                exact = preferred
                continue
            }
            if (lower.startsWith(p) && seen.add(lower)) {
                prefixes.add(preferred)
                if (prefixes.size >= limit) break
            }
        }

        // 2. Built-in 25k dictionary matches
        if (prefixes.size < limit || exact == null) {
            for (w in words) {
                if (w == p) {
                    if (exact == null) exact = w
                    continue
                }
                if (prefixes.size < limit && w.startsWith(p) && seen.add(w)) {
                    prefixes.add(w)
                }
                if (prefixes.size >= limit && exact != null) break
            }
        }

        if (exact != null) {
            val out = ArrayList<String>(limit)
            out.add(exact)
            for (w in prefixes) {
                if (out.size >= limit) break
                out.add(w)
            }
            return out to false
        }

        // 3. Unknown word: offer exact word (1-tap saves to Custom Dictionary!) + spell corrections
        if (spellCheck && p.length >= 2) {
            val commonFix = COMMON_TYPOS[p]
            val corrections = ArrayList<String>(limit)
            if (commonFix != null) corrections.add(commonFix)
            findEdit1Candidates(p, limit).forEach {
                if (it !in corrections) corrections.add(it)
            }
            if (corrections.isNotEmpty()) {
                val merged = ArrayList<String>(limit)
                // Always include the user's exact word so names like "Manni" can be kept & saved in 1 tap
                merged.add(prefix)
                for (c in corrections) {
                    if (merged.size >= limit) break
                    if (c.lowercase() != p) merged.add(c)
                }
                for (c in prefixes) {
                    if (merged.size >= limit) break
                    if (merged.none { it.equals(c, ignoreCase = true) }) merged.add(c)
                }
                return merged to true
            }
        }
        val out = if (prefixes.isNotEmpty()) {
            prefixes.take(limit)
        } else {
            listOf(prefix)
        }
        return out to (prefixes.isEmpty() && p.length >= 2)
    }

    /**
     * Return a high-confidence auto-correction for a mistyped word, preserving case,
     * or null if the word is in the Custom Dictionary, is a known word, looks like a
     * capitalized proper noun, or has no confident correction.
     */
    fun autoCorrect(word: String, isStartOfSentence: Boolean = false): String? {
        if (!isLoaded || word.length < 2) return null
        if (!word.all { it in 'a'..'z' || it in 'A'..'Z' }) return null
        val lower = word.lowercase()
        // Never touch user's Custom Dictionary words!
        if (customPreferred.containsKey(lower)) return null

        // Catch ultra-common noisy typos (like "te" -> "the", "adn" -> "and")
        val common = COMMON_TYPOS[lower]
        if (common != null) {
            return applyCase(word, common)
        }

        if (wordRank.containsKey(lower)) return null

        // Protect capitalized proper nouns typed mid-sentence (e.g. "Manni", "Sairam", "Sungam")
        val isCapitalized = word[0].isUpperCase() && word.drop(1).all { it.isLowerCase() }
        if (isCapitalized && !isStartOfSentence) return null

        val best = findEdit1Candidates(lower, 1).firstOrNull() ?: return null
        val rank = wordRank[best] ?: return null
        if (rank > 15000) return null
        return applyCase(word, best)
    }

    private fun applyCase(orig: String, replacement: String): String = when {
        orig.length > 1 && orig.all { it.isUpperCase() } -> replacement.uppercase()
        orig[0].isUpperCase() -> replacement.replaceFirstChar { it.uppercaseChar() }
        else -> replacement
    }

    private fun findEdit1Candidates(word: String, limit: Int): List<String> {
        // Scored by (frequency rank - small bonus for keyboard-adjacent substitution or swap)
        val scored = HashMap<String, Float>()
        fun consider(cand: String, bonus: Float) {
            val rank = wordRank[cand] ?: return
            val score = rank.toFloat() - bonus
            val prev = scored[cand]
            if (prev == null || score < prev) {
                scored[cand] = score
            }
        }

        val len = word.length
        val sb = StringBuilder(len + 1)

        // 1. Adjacent transpositions (e.g. "teh" -> "the", "wrold" -> "world")
        for (i in 0 until len - 1) {
            if (word[i] == word[i + 1]) continue
            sb.setLength(0)
            sb.append(word)
            val tmp = sb[i]
            sb.setCharAt(i, sb[i + 1])
            sb.setCharAt(i + 1, tmp)
            consider(sb.toString(), 600f)
        }

        // 2. Single substitutions (extra bonus if replacement key is adjacent on QWERTY)
        for (i in 0 until len) {
            val origIdx = word[i] - 'a'
            sb.setLength(0)
            sb.append(word)
            for (c in 'a'..'z') {
                if (c == word[i]) continue
                sb.setCharAt(i, c)
                var bonus = 0f
                if (origIdx in 0..25) {
                    val ci = c - 'a'
                    val d = hypot((keyX[origIdx] - keyX[ci]).toDouble(), (keyY[origIdx] - keyY[ci]).toDouble())
                    if (d < 0.16) bonus = 800f
                }
                consider(sb.toString(), bonus)
            }
        }

        // 3. Single deletions (e.g. "helllo" -> "hello")
        if (len >= 3) {
            for (i in 0 until len) {
                sb.setLength(0)
                sb.append(word, 0, i).append(word, i + 1, len)
                consider(sb.toString(), 250f)
            }
        }

        // 4. Single insertions (e.g. "hllo" -> "hello")
        for (i in 0..len) {
            for (c in 'a'..'z') {
                sb.setLength(0)
                sb.append(word, 0, i).append(c).append(word, i, len)
                consider(sb.toString(), 150f)
            }
        }

        return scored.entries
            .sortedBy { it.value }
            .take(limit)
            .map { it.key }
    }

    /**
     * Decode a normalized touch path (flat [x0, y0, x1, y1, ...] in 0..1 keyboard alpha rect)
     * into top [limit] matching words.
     */
    fun decodeGlide(rawPoints: FloatArray, width: Float, height: Float, limit: Int = 3): List<String> {
        if (!isLoaded || entries.isEmpty() || rawPoints.size < 4 || width <= 0f || height <= 0f) {
            return emptyList()
        }

        // Normalize and prune jitter
        val filtered = ArrayList<Float>(rawPoints.size)
        var lastX = -10f
        var lastY = -10f
        var i = 0
        while (i + 1 < rawPoints.size) {
            val nx = (rawPoints[i] / width).coerceIn(0f, 1f)
            val ny = (rawPoints[i + 1] / height).coerceIn(0f, 1f)
            if (i == 0 || hypot((nx - lastX).toDouble(), (ny - lastY).toDouble()) >= 0.004) {
                filtered.add(nx)
                filtered.add(ny)
                lastX = nx
                lastY = ny
            }
            i += 2
        }
        if (filtered.size < 4) return emptyList()

        val normPts = filtered.toFloatArray()
        val userLen = polylineLength(normPts)
        if (userLen < 0.06f) return emptyList()

        val userPath = resample(normPts, SAMPLES)
        val userCentered = centerPath(userPath)
        val sx = userPath[0]
        val sy = userPath[1]
        val ex = userPath[(SAMPLES - 1) * 2]
        val ey = userPath[(SAMPLES - 1) * 2 + 1]

        // Pick top 3 nearest start keys and top 3 nearest end keys
        val startKeys = nearestKeys(sx, sy, 3)
        val endKeys = nearestKeys(ex, ey, 3)

        val topWords = Array(limit) { "" }
        val topScores = FloatArray(limit) { Float.MAX_VALUE }

        for (sk in startKeys) {
            val sd = hypot((sx - keyX[sk]).toDouble(), (sy - keyY[sk]).toDouble()).toFloat()
            if (sd > 0.24f) continue
            for (ek in endKeys) {
                val ed = hypot((ex - keyX[ek]).toDouble(), (ey - keyY[ek]).toDouble()).toFloat()
                if (ed > 0.24f) continue
                val bucket = buckets[sk * 26 + ek]
                for (bi in bucket.indices) {
                    val e = entries[bucket[bi]]

                    // Cheap length-ratio sanity gate
                    val minLen = e.idealLength * 0.42f
                    val maxLen = max(e.idealLength * 2.1f, e.idealLength + 0.35f)
                    if (userLen < minLen || userLen > maxLen) continue

                    // Combined absolute location distance + centered shape distance
                    val posDist = meanPointDist(userPath, e.idealPath)
                    val shapeDist = meanPointDist(userCentered, e.idealCentered)
                    val endpointDist = 0.5f * (sd + ed)
                    val lenDiff = kotlin.math.abs(userLen - e.idealLength) / (e.idealLength + 0.15f)

                    val score = posDist * 0.62f +
                        shapeDist * 0.30f +
                        endpointDist * 0.35f +
                        lenDiff * 0.08f -
                        e.freqBonus * 0.075f

                    if (score < topScores[limit - 1]) {
                        // Insert into sorted top-K (no duplicate word)
                        var dup = false
                        for (k in 0 until limit) {
                            if (topWords[k] == e.word) {
                                dup = true
                                break
                            }
                        }
                        if (dup) continue
                        var pos = limit - 1
                        while (pos > 0 && score < topScores[pos - 1]) {
                            topScores[pos] = topScores[pos - 1]
                            topWords[pos] = topWords[pos - 1]
                            pos--
                        }
                        topScores[pos] = score
                        topWords[pos] = e.word
                    }
                }
            }
        }

        val result = ArrayList<String>(limit)
        for (k in 0 until limit) {
            if (topWords[k].isNotEmpty() && topScores[k] < 0.32f) {
                result.add(topWords[k])
            }
        }
        return result
    }

    private fun nearestKeys(x: Float, y: Float, k: Int): IntArray {
        val ids = IntArray(k) { -1 }
        val dists = FloatArray(k) { Float.MAX_VALUE }
        for (i in 0 until 26) {
            val dx = x - keyX[i]
            val dy = y - keyY[i]
            val d = dx * dx + dy * dy
            if (d < dists[k - 1]) {
                var pos = k - 1
                while (pos > 0 && d < dists[pos - 1]) {
                    dists[pos] = dists[pos - 1]
                    ids[pos] = ids[pos - 1]
                    pos--
                }
                dists[pos] = d
                ids[pos] = i
            }
        }
        return ids.filter { it >= 0 }.toIntArray()
    }

    companion object {
        private const val SAMPLES = 24

        private fun polylineLength(pts: FloatArray): Float {
            var total = 0f
            var i = 2
            while (i + 1 < pts.size) {
                val dx = pts[i] - pts[i - 2]
                val dy = pts[i + 1] - pts[i - 1]
                total += sqrt(dx * dx + dy * dy)
                i += 2
            }
            return total
        }

        private fun resample(pts: FloatArray, n: Int): FloatArray {
            val out = FloatArray(n * 2)
            val totalLen = polylineLength(pts)
            if (totalLen <= 1e-6f || pts.size < 4) {
                for (i in 0 until n) {
                    out[i * 2] = pts[0]
                    out[i * 2 + 1] = pts[1]
                }
                return out
            }
            val step = totalLen / (n - 1)
            out[0] = pts[0]
            out[1] = pts[1]
            var acc = 0f
            var segIdx = 2
            var prevX = pts[0]
            var prevY = pts[1]
            var outIdx = 1

            while (segIdx + 1 < pts.size && outIdx < n - 1) {
                val curX = pts[segIdx]
                val curY = pts[segIdx + 1]
                val dx = curX - prevX
                val dy = curY - prevY
                val d = sqrt(dx * dx + dy * dy)
                if (acc + d >= step && d > 1e-6f) {
                    val t = (step - acc) / d
                    val nx = prevX + t * dx
                    val ny = prevY + t * dy
                    out[outIdx * 2] = nx
                    out[outIdx * 2 + 1] = ny
                    outIdx++
                    prevX = nx
                    prevY = ny
                    acc = 0f
                } else {
                    acc += d
                    prevX = curX
                    prevY = curY
                    segIdx += 2
                }
            }
            while (outIdx < n) {
                out[outIdx * 2] = pts[pts.size - 2]
                out[outIdx * 2 + 1] = pts[pts.size - 1]
                outIdx++
            }
            return out
        }

        private fun centerPath(pts: FloatArray): FloatArray {
            val count = pts.size / 2
            var mx = 0f
            var my = 0f
            for (i in 0 until count) {
                mx += pts[i * 2]
                my += pts[i * 2 + 1]
            }
            mx /= count
            my /= count
            val out = FloatArray(pts.size)
            for (i in 0 until count) {
                out[i * 2] = pts[i * 2] - mx
                out[i * 2 + 1] = pts[i * 2 + 1] - my
            }
            return out
        }

        private fun meanPointDist(a: FloatArray, b: FloatArray): Float {
            val count = min(a.size, b.size) / 2
            var sum = 0f
            for (i in 0 until count) {
                val dx = a[i * 2] - b[i * 2]
                val dy = a[i * 2 + 1] - b[i * 2 + 1]
                sum += sqrt(dx * dx + dy * dy)
            }
            return sum / count
        }

        private val COMMON_TYPOS: Map<String, String> = mapOf(
            "te" to "the",
            "teh" to "the",
            "hte" to "the",
            "adn" to "and",
            "nad" to "and",
            "taht" to "that",
            "thta" to "that",
            "wiht" to "with",
            "wtih" to "with",
            "waht" to "what",
            "whta" to "what",
            "yuo" to "you",
            "oyou" to "you",
            "jsut" to "just",
            "hwo" to "how",
            "becuase" to "because",
            "beacuse" to "because",
            "recieve" to "receive",
            "seperate" to "separate",
            "definately" to "definitely",
            "wich" to "which",
            "thier" to "their",
            "occured" to "occurred",
            "untill" to "until",
            "writting" to "writing",
            "goverment" to "government",
            "enviroment" to "environment",
            "accomodate" to "accommodate",
            "tihs" to "this",
            "tiem" to "time",
            "fo" to "of",
            "ot" to "to",
            "si" to "is",
            "yu" to "you",
            "dont" to "don't",
            "cant" to "can't",
            "wont" to "won't",
            "didnt" to "didn't",
            "isnt" to "isn't",
            "wasnt" to "wasn't",
            "hasnt" to "hasn't",
            "havent" to "haven't",
            "youre" to "you're",
            "theyre" to "they're"
        )
    }
}
