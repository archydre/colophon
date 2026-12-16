package io.github.archydre.colophon.core.util

/**
 * Port of Python's `difflib.SequenceMatcher(None, a, b).ratio()` (Ratcliff/Obershelp, with the
 * same "autojunk" rule for long `b`), so fuzzy matches of bookmark titles behave identically.
 */
object SequenceMatcher {
    fun ratio(a: String, b: String): Double {
        val total = a.length + b.length
        if (total == 0) return 1.0
        return 2.0 * matches(a, b) / total
    }

    private fun matches(a: String, b: String): Int {
        val n = b.length
        val b2j = HashMap<Char, MutableList<Int>>()
        for ((i, c) in b.withIndex()) b2j.getOrPut(c) { ArrayList() }.add(i)
        if (n >= 200) {
            val ntest = n / 100 + 1
            b2j.entries.removeIf { it.value.size > ntest }
        }
        var total = 0
        val queue = ArrayDeque<IntArray>()
        queue.add(intArrayOf(0, a.length, 0, n))
        while (queue.isNotEmpty()) {
            val (alo, ahi, blo, bhi) = queue.removeLast()
            val (i, j, k) = longest(a, b, b2j, alo, ahi, blo, bhi)
            if (k > 0) {
                total += k
                if (alo < i && blo < j) queue.add(intArrayOf(alo, i, blo, j))
                if (i + k < ahi && j + k < bhi) queue.add(intArrayOf(i + k, ahi, j + k, bhi))
            }
        }
        return total
    }

    private fun longest(
        a: String, b: String, b2j: Map<Char, List<Int>>, alo: Int, ahi: Int, blo: Int, bhi: Int,
    ): Triple<Int, Int, Int> {
        var besti = alo
        var bestj = blo
        var bestsize = 0
        var j2len = HashMap<Int, Int>()
        for (i in alo until ahi) {
            val newj2len = HashMap<Int, Int>()
            for (j in b2j[a[i]] ?: emptyList()) {
                if (j < blo) continue
                if (j >= bhi) break
                val k = (j2len[j - 1] ?: 0) + 1
                newj2len[j] = k
                if (k > bestsize) {
                    besti = i - k + 1; bestj = j - k + 1; bestsize = k
                }
            }
            j2len = newj2len
        }
        // difflib extends the match with equal non-junk elements (popular ones were dropped from b2j)
        while (besti > alo && bestj > blo && a[besti - 1] == b[bestj - 1]) {
            besti--; bestj--; bestsize++
        }
        while (besti + bestsize < ahi && bestj + bestsize < bhi && a[besti + bestsize] == b[bestj + bestsize]
        ) bestsize++
        return Triple(besti, bestj, bestsize)
    }
}
