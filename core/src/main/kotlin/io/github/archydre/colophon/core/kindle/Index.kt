package io.github.archydre.colophon.core.kindle

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/**
 * KF8 index records (INDX + TAGX + IDXT, with labels in CNCX records): the table of contents (NCX),
 * the skeleton and fragment tables that rebuild each XHTML file, and the guide.
 */
internal object Index {
    private const val HEADER_LENGTH = 192
    private const val RECORD_LIMIT = 0x10000 - HEADER_LENGTH - 1048

    private class Tag(val name: String, val number: Int, val valuesPerEntry: Int, val mask: Int, val end: Int = 0)
    private val END = Tag("eof", 0, 0, 0, 1)
    private val SHIFTS = mapOf(1 to 0, 2 to 1, 3 to 0, 4 to 2, 8 to 3, 12 to 2, 16 to 4, 32 to 5, 48 to 4, 64 to 6, 128 to 7, 192 to 6)

    class NcxEntry(
        val index: Int, val label: String, val offset: Int, val length: Int, val depth: Int,
        val parent: Int?, val firstChild: Int?, val lastChild: Int?, val fid: Int, val off: Int,
    )
    class Chunk(val insertPos: Int, val selector: String, val fileNumber: Int, val sequence: Int, val start: Int, val length: Int)
    class Skel(val name: String, val chunkCount: Int, val start: Int, val length: Int)
    class GuideRef(val type: String, val title: String, val fid: Int, val off: Int)

    private val NCX_TAGS = listOf(
        Tag("offset", 1, 1, 1), Tag("length", 2, 1, 2), Tag("label", 3, 1, 4), Tag("depth", 4, 1, 8),
        Tag("parent", 21, 1, 16), Tag("first_child", 22, 1, 32), Tag("last_child", 23, 1, 64), Tag("pos_fid", 6, 2, 128), END,
    )
    private val CHUNK_TAGS = listOf(Tag("cncx_offset", 2, 1, 1), Tag("file_number", 3, 1, 2), Tag("sequence_number", 4, 1, 4), Tag("geometry", 6, 2, 8), END)
    private val SKEL_TAGS = listOf(Tag("chunk_count", 1, 1, 3), Tag("geometry", 6, 2, 12), END)
    private val GUIDE_TAGS = listOf(Tag("title", 1, 1, 1), Tag("pos_fid", 6, 2, 2), END)

    fun ncx(entries: List<NcxEntry>): List<ByteArray> {
        val cncx = Cncx(entries.map { it.label })
        val rows = entries.sortedBy { it.index }.map { e ->
            val tags = linkedMapOf("offset" to listOf(e.offset), "length" to listOf(e.length), "label" to listOf(cncx.offset(e.label)), "depth" to listOf(e.depth))
            e.parent?.let { tags["parent"] = listOf(it) }
            e.firstChild?.let { tags["first_child"] = listOf(it) }
            e.lastChild?.let { tags["last_child"] = listOf(it) }
            tags["pos_fid"] = listOf(e.fid, e.off)
            "%04X".format(e.index) to tags
        }
        return build(NCX_TAGS, rows, cncx.records)
    }

    fun chunks(chunks: List<Chunk>): List<ByteArray> {
        val cncx = Cncx(chunks.map { it.selector })
        val rows = chunks.map { c ->
            "%010d".format(c.insertPos) to mapOf(
                "cncx_offset" to listOf(cncx.offset(c.selector)), "file_number" to listOf(c.fileNumber),
                "sequence_number" to listOf(c.sequence), "geometry" to listOf(c.start, c.length),
            )
        }
        return build(CHUNK_TAGS, rows, cncx.records)
    }

    // the values really are written twice, as KindleGen does
    fun skeletons(skels: List<Skel>): List<ByteArray> = build(SKEL_TAGS, skels.map { s ->
        s.name to mapOf("chunk_count" to listOf(s.chunkCount, s.chunkCount), "geometry" to listOf(s.start, s.length, s.start, s.length))
    }, emptyList())

    fun guide(refs: List<GuideRef>): List<ByteArray> {
        val cncx = Cncx(refs.map { it.title })
        return build(GUIDE_TAGS, refs.map { r -> r.type to mapOf("title" to listOf(cncx.offset(r.title)), "pos_fid" to listOf(r.fid, r.off)) }, cncx.records)
    }

    // ------------------------------------------------------------------

    private fun build(tags: List<Tag>, rows: List<Pair<String, Map<String, List<Int>>>>, cncx: List<ByteArray>): List<ByteArray> {
        val controlByteCount = tags.count { it.end == 1 }
        val blocks = arrayListOf(ByteArrayOutputStream())
        val idxts = arrayListOf(ByteArrayOutputStream())
        val counts = arrayListOf(0)
        val lastIdents = arrayListOf(ByteArray(0))
        for ((ident, values) in rows) {
            val entry = ByteArrayOutputStream()
            val id = ident.toByteArray()
            entry.write(id.size); entry.write(id)
            // control bytes: how many entries of each tag this row has
            var cb = 0
            for (t in tags) {
                if (t.end == 1) { entry.write(cb); cb = 0; continue }
                val n = (values[t.name]?.size ?: 0) / t.valuesPerEntry
                cb = cb or (t.mask and (n shl SHIFTS.getValue(t.mask)))
            }
            for (t in tags) values[t.name]?.forEach { entry.write(encint(it)) }
            val raw = entry.toByteArray()
            if (blocks.last().size() + idxts.last().size() + raw.size + 2 > RECORD_LIMIT) {
                blocks.add(ByteArrayOutputStream()); idxts.add(ByteArrayOutputStream()); counts.add(0); lastIdents.add(ByteArray(0))
            }
            val off = HEADER_LENGTH + blocks.last().size()
            idxts.last().write(off shr 8); idxts.last().write(off and 0xff)
            blocks.last().write(raw)
            counts[counts.size - 1] = counts.last() + 1
            lastIdents[lastIdents.size - 1] = id
        }

        val records = ArrayList<ByteArray>()
        for (i in blocks.indices) {
            val block = align(blocks[i].toByteArray())
            val idxt = align("IDXT".toByteArray() + idxts[i].toByteArray())
            val h = ByteBuffer.allocate(HEADER_LENGTH)
            h.put("INDX".toByteArray()).putInt(HEADER_LENGTH).putInt(0).putInt(1).putInt(0)
            h.putInt(HEADER_LENGTH + block.size).putInt(counts[i]).putInt(-1).putInt(-1)
            records.add(h.array() + block + idxt)
        }

        // header record: TAGX, then one "geometry" entry per data record (its last ident and entry count)
        val tagxBody = ByteArrayOutputStream()
        for (t in tags) { tagxBody.write(t.number); tagxBody.write(t.valuesPerEntry); tagxBody.write(t.mask); tagxBody.write(t.end) }
        val tagx = ByteBuffer.allocate(12 + tagxBody.size()).put("TAGX".toByteArray()).putInt(12 + tagxBody.size()).putInt(controlByteCount)
            .put(tagxBody.toByteArray()).array()
        val geometry = ByteArrayOutputStream()
        val offsets = ArrayList<Int>()
        var pos = HEADER_LENGTH + tagx.size
        for (i in blocks.indices) {
            offsets.add(pos)
            val raw = byteArrayOf(lastIdents[i].size.toByte()) + lastIdents[i] + byteArrayOf((counts[i] shr 8).toByte(), counts[i].toByte())
            geometry.write(raw)
            pos += raw.size
        }
        val geo = align(geometry.toByteArray())
        val idxt = align("IDXT".toByteArray() + offsets.flatMap { listOf((it shr 8).toByte(), it.toByte()) }.toByteArray())
        val h = ByteBuffer.allocate(HEADER_LENGTH)
        h.put("INDX".toByteArray()).putInt(HEADER_LENGTH).putInt(0).putInt(0).putInt(0)
        h.putInt(HEADER_LENGTH + tagx.size + geo.size) // IDXT offset
        h.putInt(records.size) // number of index records
        h.putInt(65001) // encoding
        h.putInt(-1)
        h.putInt(rows.size) // total entries
        h.putInt(0).putInt(0).putInt(0) // ORDT, LIGT offsets, LIGT entries
        h.putInt(cncx.size)
        return listOf(h.array() + tagx + geo + idxt) + records + cncx
    }

    /** Labels and selectors, as length-prefixed UTF-8 strings; offsets are record*0x10000 + position. */
    private class Cncx(strings: List<String>) {
        private val offsets = LinkedHashMap<String, Int>()
        val records = ArrayList<ByteArray>()

        init {
            val buf = ByteArrayOutputStream()
            var offset = 0
            for (s in strings) {
                if (s in offsets) continue
                val utf8 = s.take(500).toByteArray()
                val raw = encint(utf8.size) + utf8
                if (buf.size() + raw.size > 0x10000 - 1024) {
                    records.add(align(buf.toByteArray())); buf.reset()
                    offset = records.size * 0x10000
                }
                buf.write(raw)
                offsets[s] = offset
                offset += raw.size
            }
            if (buf.size() > 0) records.add(align(buf.toByteArray()))
        }

        fun offset(s: String) = offsets.getValue(s)
    }

    /** Variable-width integer, 7 bits per byte, the last byte flagged with the high bit. */
    fun encint(value: Int): ByteArray {
        val bytes = ArrayList<Byte>()
        var v = value
        do { bytes.add((v and 0x7f).toByte()); v = v ushr 7 } while (v != 0)
        bytes[0] = (bytes[0].toInt() or 0x80).toByte()
        return bytes.reversed().toByteArray()
    }

    private fun align(b: ByteArray): ByteArray = if (b.size % 4 == 0) b else b + ByteArray(4 - b.size % 4)
}
