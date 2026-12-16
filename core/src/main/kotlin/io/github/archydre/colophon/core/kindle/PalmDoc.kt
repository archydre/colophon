package io.github.archydre.colophon.core.kindle

import java.io.ByteArrayOutputStream

/** PalmDOC LZ77 compression (the counterpart of `MobiReader.palmdoc`). */
object PalmDoc {
    fun compress(src: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(src.size)
        val n = src.size
        // hash chains of 3-byte prefixes, for the match search
        val head = HashMap<Int, ArrayList<Int>>()
        fun key(i: Int) = ((src[i].toInt() and 0xff) shl 16) or ((src[i + 1].toInt() and 0xff) shl 8) or (src[i + 2].toInt() and 0xff)
        var indexed = 0
        var i = 0
        while (i < n) {
            while (indexed < i && indexed + 2 < n) { head.getOrPut(key(indexed)) { ArrayList() }.add(indexed); indexed++ }
            var bestLen = 0
            var bestDist = 0
            if (i + 3 <= n) {
                val cands = head[key(i)]
                if (cands != null) {
                    for (k in cands.indices.reversed()) {
                        val p = cands[k]
                        val dist = i - p
                        if (dist > 2047) break
                        var len = 0
                        while (len < 10 && i + len < n && src[p + len] == src[i + len]) len++
                        if (len > bestLen) { bestLen = len; bestDist = dist; if (len == 10) break }
                    }
                }
            }
            if (bestLen >= 3) {
                val code = 0x8000 or (bestDist shl 3) or (bestLen - 3)
                out.write(code shr 8); out.write(code and 0xff)
                i += bestLen
                continue
            }
            val c = src[i].toInt() and 0xff
            if (c == 0x20 && i + 1 < n && (src[i + 1].toInt() and 0xff) in 0x40..0x7f) {
                out.write((src[i + 1].toInt() and 0xff) xor 0x80)
                i += 2
                continue
            }
            if (c == 0 || c in 0x09..0x7f) { out.write(c); i++; continue }
            // run of bytes that need escaping (1..8 or 0x80+), at most 8 at a time
            var j = i
            while (j < n && j - i < 8) {
                val b = src[j].toInt() and 0xff
                if (b == 0 || b in 0x09..0x7f) break
                j++
            }
            out.write(j - i)
            out.write(src, i, j - i)
            i = j
        }
        return out.toByteArray()
    }
}
