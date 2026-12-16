package io.github.archydre.colophon.core.pdf

import io.github.archydre.colophon.core.font.TrueType
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.TreeMap
import java.util.zip.Deflater

/** A PDF file being written: numbered objects, then the cross-reference table. */
class PdfDoc {
    private val objects = ArrayList<ByteArray?>()

    /** Reserves an object number, to be filled with [set] (for forward references). */
    fun reserve(): Int { objects.add(null); return objects.size }

    fun set(num: Int, body: String) { objects[num - 1] = body.toByteArray(Charsets.ISO_8859_1) }

    fun add(body: String): Int = reserve().also { set(it, body) }

    fun stream(dict: String, data: ByteArray, compress: Boolean = true, num: Int = reserve()): Int {
        val bytes = if (compress) deflate(data) else data
        val filter = if (compress) " /Filter /FlateDecode" else ""
        val head = "<< $dict$filter /Length ${bytes.size} >>\nstream\n".toByteArray(Charsets.ISO_8859_1)
        objects[num - 1] = head + bytes + "\nendstream".toByteArray(Charsets.ISO_8859_1)
        return num
    }

    fun write(root: Int, info: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("%PDF-1.7\n%âãÏÓ\n".toByteArray(Charsets.ISO_8859_1))
        val offsets = IntArray(objects.size)
        for ((i, o) in objects.withIndex()) {
            offsets[i] = out.size()
            out.write("${i + 1} 0 obj\n".toByteArray())
            out.write(o ?: "null".toByteArray())
            out.write("\nendobj\n".toByteArray())
        }
        val xref = out.size()
        val sb = StringBuilder("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n")
        for (o in offsets) sb.append("%010d 00000 n \n".format(o))
        sb.append("trailer\n<< /Size ${objects.size + 1} /Root $root 0 R /Info $info 0 R >>\nstartxref\n$xref\n%%EOF\n")
        out.write(sb.toString().toByteArray())
        return out.toByteArray()
    }

    companion object {
        fun deflate(data: ByteArray): ByteArray {
            val d = Deflater(Deflater.BEST_COMPRESSION)
            d.setInput(data); d.finish()
            val out = ByteArrayOutputStream(data.size / 2 + 64)
            val buf = ByteArray(65536)
            while (!d.finished()) out.write(buf, 0, d.deflate(buf))
            d.end()
            return out.toByteArray()
        }

        /** A text string (Info, bookmarks): UTF-16BE with a byte order mark, as hex. */
        fun text(s: String): String {
            val sb = StringBuilder("<FEFF")
            for (c in s) sb.append("%04X".format(c.code))
            return sb.append('>').toString()
        }

        fun num(v: Double): String {
            if (v == Math.rint(v) && kotlin.math.abs(v) < 1e9) return v.toLong().toString()
            return "%.3f".format(java.util.Locale.ROOT, v).trimEnd('0').trimEnd('.')
        }
    }
}

/**
 * A TrueType font used in the PDF, embedded as a CID font (Identity-H, glyph ids as character codes)
 * and subset: unused glyphs are emptied, ids are kept, so nothing needs renumbering.
 */
class PdfFont(val tt: TrueType, val resourceName: String) {
    private val used = TreeMap<Int, String>() // glyph → text it stands for

    fun scale(size: Double) = size / tt.unitsPerEm

    /** Glyph ids for [text], remembering them (and their text, for copy and paste). */
    fun glyphs(text: String): IntArray {
        val out = ArrayList<Int>()
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val g = tt.glyph(cp)
            used.putIfAbsent(g, String(Character.toChars(cp)))
            out.add(g)
            i += Character.charCount(cp)
        }
        return out.toIntArray()
    }

    fun use(glyph: Int, text: String) { used.putIfAbsent(glyph, text) }

    fun embed(doc: PdfDoc, num: Int) {
        val tag = subsetTag()
        val base = "$tag+${tt.postScriptName}"
        val k = 1000.0 / tt.unitsPerEm
        val file = doc.stream("/Length1 ${subset().size}", subset())
        val flags = 32 or (if (tt.italicAngle != 0.0) 64 else 0) or (if (tt.postScriptName.contains("Spartan")) 0 else 2)
        val bbox = tt.bbox.joinToString(" ") { PdfDoc.num(it * k) }
        val descriptor = doc.add(
            "<< /Type /FontDescriptor /FontName /$base /Flags $flags /FontBBox [$bbox] /ItalicAngle ${PdfDoc.num(tt.italicAngle)} " +
                "/Ascent ${PdfDoc.num(tt.ascender * k)} /Descent ${PdfDoc.num(tt.descender * k)} /CapHeight ${PdfDoc.num(tt.capHeight * k)} " +
                "/StemV ${if (tt.weightClass >= 600) 120 else 80} /FontFile2 $file 0 R >>",
        )
        val w = StringBuilder("[")
        for (g in used.keys) w.append(" $g [${PdfDoc.num(Math.round(tt.advance(g) * k).toDouble())}]")
        w.append(" ]")
        val cid = doc.add(
            "<< /Type /Font /Subtype /CIDFontType2 /BaseFont /$base /CIDSystemInfo << /Registry (Adobe) /Ordering (Identity) /Supplement 0 >> " +
                "/FontDescriptor $descriptor 0 R /W $w /CIDToGIDMap /Identity >>",
        )
        val toUnicode = doc.stream("", toUnicode().toByteArray(Charsets.ISO_8859_1))
        doc.set(num, "<< /Type /Font /Subtype /Type0 /BaseFont /$base /Encoding /Identity-H /DescendantFonts [$cid 0 R] /ToUnicode $toUnicode 0 R >>")
    }

    private fun subsetTag(): String {
        var h = used.keys.fold(tt.postScriptName.hashCode()) { a, g -> a * 31 + g }
        return buildString { repeat(6) { append('A' + Math.floorMod(h, 26)); h /= 26 } }
    }

    private fun toUnicode(): String {
        val sb = StringBuilder(
            "/CIDInit /ProcSet findresource begin\n12 dict begin\nbegincmap\n" +
                "/CIDSystemInfo << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def\n/CMapName /Adobe-Identity-UCS def\n/CMapType 2 def\n" +
                "1 begincodespacerange\n<0000> <FFFF>\nendcodespacerange\n",
        )
        val entries = used.entries.filter { it.key != 0 }.toList()
        for (chunk in entries.chunked(100)) {
            sb.append("${chunk.size} beginbfchar\n")
            for ((g, s) in chunk) sb.append("<%04X> <%s>\n".format(g, s.map { "%04X".format(it.code) }.joinToString("")))
            sb.append("endbfchar\n")
        }
        sb.append("endcmap\nCMapName currentdict /CMap defineresource pop\nend\nend\n")
        return sb.toString()
    }

    private var subsetBytes: ByteArray? = null

    /** The font file with only the used glyphs (and their components) kept. */
    private fun subset(): ByteArray = subsetBytes ?: run {
        val keep = HashSet<Int>()
        val queue = ArrayDeque(used.keys + 0)
        while (queue.isNotEmpty()) {
            val g = queue.removeFirst()
            if (g < 0 || g >= tt.numGlyphs || !keep.add(g)) continue
            queue.addAll(tt.components(g))
        }
        val glyf = ByteArrayOutputStream()
        val loca = ByteBuffer.allocate((tt.numGlyphs + 1) * 4)
        for (g in 0 until tt.numGlyphs) {
            loca.putInt(glyf.size())
            if (g in keep) {
                val b = tt.glyphBytes(g)
                glyf.write(b)
                repeat((4 - b.size % 4) % 4) { glyf.write(0) }
            }
        }
        loca.putInt(glyf.size())
        val head = tt.table("head")!!.copyOf()
        head[8] = 0; head[9] = 0; head[10] = 0; head[11] = 0 // checksum adjustment
        head[50] = 0; head[51] = 1 // long loca
        val tables = sortedMapOf<String, ByteArray>()
        tables["head"] = head
        tables["glyf"] = glyf.toByteArray()
        tables["loca"] = loca.array()
        for (t in listOf("hhea", "hmtx", "maxp", "cvt ", "fpgm", "prep", "OS/2", "post")) tt.table(t)?.let { tables[t] = it }
        tables["post"]?.let { p -> tables["post"] = p.copyOf(32).also { it[0] = 0; it[1] = 3; it[2] = 0; it[3] = 0 } } // no glyph names
        sfnt(tables).also { subsetBytes = it }
    }

    private fun sfnt(tables: Map<String, ByteArray>): ByteArray {
        val n = tables.size
        var pow = 1; var log = 0
        while (pow * 2 <= n) { pow *= 2; log++ }
        val header = ByteBuffer.allocate(12 + n * 16)
        header.putInt(0x00010000).putShort(n.toShort()).putShort((pow * 16).toShort()).putShort(log.toShort()).putShort((n * 16 - pow * 16).toShort())
        val body = ByteArrayOutputStream()
        var offset = 12 + n * 16
        for ((tag, data) in tables) {
            header.put(tag.toByteArray(Charsets.ISO_8859_1)).putInt(checksum(data)).putInt(offset).putInt(data.size)
            body.write(data)
            val pad = (4 - data.size % 4) % 4
            repeat(pad) { body.write(0) }
            offset += data.size + pad
        }
        return header.array() + body.toByteArray()
    }

    private fun checksum(d: ByteArray): Int {
        var sum = 0
        val padded = if (d.size % 4 == 0) d else d.copyOf(d.size + 4 - d.size % 4)
        val b = ByteBuffer.wrap(padded)
        while (b.hasRemaining()) sum += b.int
        return sum
    }
}
