package io.github.archydre.colophon.core.kindle

import java.io.ByteArrayOutputStream

/**
 * Trailing byte sequences: for each text record, which table-of-contents entries start, end, span
 * or are contained in it (the Kindle uses them to jump between chapters). Port of Calibre's
 * `ebooks/mobi/writer8/tbs.py` (GPL-3.0, Kovid Goyal).
 */
internal object Tbs {
    private class Entry(
        val index: Int, val start: Int, val length: Int, val depth: Int, val parent: Int?,
        var action: String = "", var lengthOffset: Int = 0,
    )

    private class NegativeStrandIndex : Exception()

    /** Returns, for each text record, the bytes to append (already wrapped as trailing data). */
    fun build(entries: List<Index.NcxEntry>, recordLengths: List<Int>): List<ByteArray> {
        val data = collect(entries, recordLengths)
        val seqs = try { data.map { encode(it, 8) } } catch (_: NegativeStrandIndex) { data.map { encode(it, 5) } }
        return seqs.map { trailing(toBytes(it)) }
    }

    private fun collect(all: List<Index.NcxEntry>, lengths: List<Int>): List<List<LinkedHashMap<Int, MutableList<Entry>>>> {
        val sorted = all.sortedBy { it.offset }
        val out = ArrayList<List<LinkedHashMap<Int, MutableList<Entry>>>>()
        var recStart = 0
        for (len in lengths) {
            val next = recStart + len
            val local = ArrayList<Entry>()
            for (e in sorted) {
                if (e.offset >= next) break
                if (e.offset + e.length <= recStart) continue
                val so = e.offset - recStart
                val lo = so + e.length
                val action = if (so < 0) (if (lo > len) "spans" else "ends") else (if (lo > len) "starts" else "completes")
                local.add(Entry(e.index, e.offset, e.length, e.depth, e.parent, action, lo))
            }
            out.add(strands(local))
            recStart = next
        }
        return out
    }

    private fun populate(parent: Entry, entries: MutableList<Entry>): List<Entry> {
        val ans = arrayListOf(parent)
        val child = entries.firstOrNull { it.parent == parent.index }
        if (child != null) {
            entries.remove(child)
            ans += populate(child, entries)
        } else {
            var current = parent.index
            for (e in entries.toList()) {
                if (e.depth == parent.depth && e.parent == parent.parent && e.index == current + 1) {
                    current++
                    entries.remove(e)
                    if (entries.any { it.parent == e.index }) { ans += populate(e, entries); break }
                    ans.add(e)
                }
            }
        }
        return ans
    }

    private fun strands(entries0: List<Entry>): List<LinkedHashMap<Int, MutableList<Entry>>> {
        val entries = entries0.toMutableList()
        val ans = ArrayList<LinkedHashMap<Int, MutableList<Entry>>>()
        while (entries.isNotEmpty()) {
            val top = entries.removeAt(0)
            val layers = LinkedHashMap<Int, MutableList<Entry>>()
            for (e in populate(top, entries)) layers.getOrPut(e.depth) { ArrayList() }.add(e)
            ans.add(layers)
        }
        return ans
    }

    private fun encode(strands: List<LinkedHashMap<Int, MutableList<Entry>>>, tbsType: Int): List<Pair<Int, LinkedHashMap<Int, Int>>> {
        val ans = ArrayList<Pair<Int, LinkedHashMap<Int, Int>>>()
        var lastIndex = 0
        val first = strands.firstOrNull()?.values?.firstOrNull()?.firstOrNull()
        for (strand in strands) {
            val seqs = ArrayList<Pair<Int, LinkedHashMap<Int, Int>>>()
            for (entries in strand.values) {
                val extra = LinkedHashMap<Int, Int>()
                if (entries.last().action == "spans") extra[0b1] = 0
                if (entries[0] === first) extra[0b10] = tbsType
                if (entries.size > 1) extra[0b100] = entries.size
                var index = entries[0].index - (entries[0].parent ?: 0)
                if (ans.isNotEmpty() && seqs.isEmpty()) {
                    index = lastIndex - entries[0].index
                    if (index < 0) {
                        if (tbsType == 5) index = -index else throw NegativeStrandIndex()
                    } else extra[0b1000] = 1
                }
                lastIndex = entries.last().index
                seqs.add(index to extra)
            }
            for (i in 0 until seqs.size - 1) if (0b1 in seqs[i].second && 0b1 in seqs[i + 1].second) seqs[i].second.remove(0b1)
            ans.addAll(seqs)
        }
        return ans
    }

    private fun toBytes(seqs: List<Pair<Int, Map<Int, Int>>>): ByteArray {
        val out = ByteArrayOutputStream()
        var flagSize = 3
        for ((v, extra) in seqs) {
            var flags = 0
            for (f in extra.keys) flags = flags or f
            var x = v shl flagSize
            for (i in 0 until flagSize) x = x or (flags and (1 shl i))
            out.write(Index.encint(x))
            extra[0b10]?.let { out.write(Index.encint(it)) }
            extra[0b100]?.let { out.write(it) }
            extra[0b1]?.let { out.write(Index.encint(it)) }
            flagSize = 4
        }
        return out.toByteArray()
    }

    /** `<data><size>`, size being a backward-encoded integer counting the whole thing. */
    private fun trailing(raw: ByteArray): ByteArray {
        var lsize = 1
        while (true) {
            val enc = backward(raw.size + lsize)
            if (enc.size == lsize) return raw + enc
            lsize++
        }
    }

    private fun backward(value: Int): ByteArray {
        val bytes = ArrayList<Byte>()
        var v = value
        do { bytes.add((v and 0x7f).toByte()); v = v ushr 7 } while (v != 0)
        bytes[bytes.size - 1] = (bytes.last().toInt() or 0x80).toByte()
        return bytes.reversed().toByteArray()
    }
}
