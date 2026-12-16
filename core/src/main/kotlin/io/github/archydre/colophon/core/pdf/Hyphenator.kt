package io.github.archydre.colophon.core.pdf

import io.github.archydre.colophon.core.epub.Resources

/**
 * Liang's hyphenation (the TeX algorithm), with the hyph-utf8 patterns bundled for English and
 * Portuguese. [points] gives the positions where a word may be broken.
 */
class Hyphenator(patterns: String, exceptions: String = "", private val leftMin: Int = 2, private val rightMin: Int = 3) {
    private val table = HashMap<String, IntArray>()
    private val exceptions = HashMap<String, List<Int>>()
    private var maxLen = 0

    init {
        for (raw in patterns.lineSequence()) {
            val pat = raw.substringBefore('%').trim()
            if (pat.isEmpty()) continue
            for (p in pat.split(Regex("\\s+"))) {
                val letters = StringBuilder()
                val values = ArrayList<Int>()
                var pending = 0
                for (ch in p) {
                    if (ch.isDigit()) pending = ch - '0'
                    else { values.add(pending); pending = 0; letters.append(ch) }
                }
                values.add(pending)
                table[letters.toString()] = values.toIntArray()
                maxLen = maxOf(maxLen, letters.length)
            }
        }
        for (raw in exceptions.lineSequence()) {
            val w = raw.substringBefore('%').trim()
            if (w.isEmpty()) continue
            val pts = ArrayList<Int>()
            var n = 0
            for (ch in w) if (ch == '-') pts.add(n) else n++
            this.exceptions[w.replace("-", "").lowercase()] = pts
        }
    }

    /** Indices (into [word]) before which a hyphen may go. Only letters are considered. */
    fun points(word: String): List<Int> {
        if (word.length < leftMin + rightMin || word.any { !it.isLetter() }) return emptyList()
        val low = word.lowercase()
        if (low.length != word.length) return emptyList()
        exceptions[low]?.let { return it.filter { p -> p >= leftMin && p <= word.length - rightMin } }
        val w = ".$low."
        val v = IntArray(w.length + 1)
        for (i in w.indices) {
            for (j in i + 1..minOf(w.length, i + maxLen)) {
                val pat = table[w.substring(i, j)] ?: continue
                for (k in pat.indices) if (pat[k] > v[i + k]) v[i + k] = pat[k]
            }
        }
        // v[k] is the value before w[k]; w[k] is word[k-1]
        return (leftMin..word.length - rightMin).filter { v[it + 1] % 2 == 1 }
    }

    companion object {
        private val cache = HashMap<String, Hyphenator?>()

        /** For a language tag such as "en-US" or "pt-BR"; null when there are no patterns for it. */
        fun forLanguage(lang: String): Hyphenator? = synchronized(cache) {
            val base = lang.lowercase().substringBefore('-')
            cache.getOrPut(base) {
                when (base) {
                    "en" -> Hyphenator(Resources.text("hyphen/en-us.pat.txt"), Resources.text("hyphen/en-us.hyp.txt"))
                    "pt" -> Hyphenator(Resources.text("hyphen/pt.pat.txt"), leftMin = 2, rightMin = 2)
                    else -> null
                }
            }
        }
    }
}
