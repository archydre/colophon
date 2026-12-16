package io.github.archydre.colophon.core.font

import io.github.archydre.colophon.core.epub.Resources
import io.github.archydre.colophon.core.graphics.Path
import java.nio.ByteBuffer

/**
 * Minimal TrueType (glyf) reader: character map, advance widths, kerning, glyph outlines,
 * and the metrics a PDF font descriptor needs. Enough to set text as curves (cover) and to
 * embed fonts in the typeset PDF.
 */
class TrueType(val data: ByteArray) {
    private val buf = ByteBuffer.wrap(data)
    private val tables = HashMap<String, Pair<Int, Int>>()

    val unitsPerEm: Int
    val numGlyphs: Int
    val ascender: Int
    val descender: Int
    val lineGap: Int
    private val longLoca: Boolean
    private val advances: IntArray
    private val lsbs: IntArray
    private val cmap = HashMap<Int, Int>()
    private val kern = HashMap<Long, Int>()
    private val gposPairs = ArrayList<PairSub>() // declared before init, which fills it
    private val gposCache = HashMap<Long, Int>()
    val bbox: IntArray
    val italicAngle: Double
    val capHeight: Int
    val xHeight: Int
    val weightClass: Int
    val familyName: String
    val postScriptName: String

    init {
        val n = u16(4)
        for (i in 0 until n) {
            val o = 12 + i * 16
            val tag = String(data, o, 4, Charsets.ISO_8859_1)
            tables[tag] = u32(o + 8).toInt() to u32(o + 12).toInt()
        }
        val head = off("head")
        unitsPerEm = u16(head + 18)
        bbox = intArrayOf(s16(head + 36), s16(head + 38), s16(head + 40), s16(head + 42))
        longLoca = s16(head + 50) == 1
        numGlyphs = u16(off("maxp") + 4)
        val hhea = off("hhea")
        ascender = s16(hhea + 4)
        descender = s16(hhea + 6)
        lineGap = s16(hhea + 8)
        val nh = u16(hhea + 34)
        advances = IntArray(numGlyphs)
        lsbs = IntArray(numGlyphs)
        val hmtx = off("hmtx")
        for (g in 0 until numGlyphs) {
            if (g < nh) { advances[g] = u16(hmtx + g * 4); lsbs[g] = s16(hmtx + g * 4 + 2) }
            else { advances[g] = advances[nh - 1]; lsbs[g] = s16(hmtx + nh * 4 + (g - nh) * 2) }
        }
        readCmap()
        readKern()
        if (kern.isEmpty()) runCatching { readGpos() }
        val post = tables["post"]?.first
        italicAngle = if (post != null) buf.getInt(post + 4) / 65536.0 else 0.0
        val os2 = tables["OS/2"]?.first
        weightClass = if (os2 != null) u16(os2 + 4) else 400
        val version = if (os2 != null) u16(os2) else 0
        capHeight = if (os2 != null && version >= 2) s16(os2 + 88) else (ascender * 0.7).toInt()
        xHeight = if (os2 != null && version >= 2) s16(os2 + 86) else (ascender * 0.5).toInt()
        familyName = name(1) ?: "Font"
        postScriptName = (name(6) ?: familyName).filter { it.isLetterOrDigit() || it == '-' }
    }

    private fun off(t: String) = tables[t]?.first ?: error("font has no '$t' table")
    private fun u16(o: Int) = buf.getShort(o).toInt() and 0xffff
    private fun s16(o: Int) = buf.getShort(o).toInt()
    private fun u32(o: Int) = buf.getInt(o).toLong() and 0xffffffffL

    private fun readCmap() {
        val c = off("cmap")
        val n = u16(c + 2)
        var best = -1
        var bestScore = -1
        for (i in 0 until n) {
            val pid = u16(c + 4 + i * 8)
            val eid = u16(c + 6 + i * 8)
            val sub = c + u32(c + 8 + i * 8).toInt()
            val fmt = u16(sub)
            val score = when {
                pid == 3 && eid == 10 && fmt == 12 -> 4
                pid == 0 && fmt == 12 -> 3
                pid == 3 && eid == 1 && fmt == 4 -> 2
                pid == 0 && fmt == 4 -> 1
                else -> -1
            }
            if (score > bestScore) { best = sub; bestScore = score }
        }
        if (best < 0) return
        when (u16(best)) {
            4 -> {
                val segX2 = u16(best + 6)
                val ends = best + 14
                val starts = ends + segX2 + 2
                val deltas = starts + segX2
                val ranges = deltas + segX2
                for (s in 0 until segX2 / 2) {
                    val end = u16(ends + s * 2)
                    val start = u16(starts + s * 2)
                    val delta = s16(deltas + s * 2)
                    val ro = u16(ranges + s * 2)
                    if (start == 0xffff) continue
                    for (ch in start..end) {
                        val g = if (ro == 0) (ch + delta) and 0xffff else {
                            val gi = ranges + s * 2 + ro + (ch - start) * 2
                            val raw = if (gi + 1 < data.size) u16(gi) else 0
                            if (raw == 0) 0 else (raw + delta) and 0xffff
                        }
                        if (g != 0) cmap[ch] = g
                    }
                }
            }
            12 -> {
                val groups = u32(best + 12).toInt()
                for (i in 0 until groups) {
                    val o = best + 16 + i * 12
                    val sc = u32(o).toInt(); val ec = u32(o + 4).toInt(); val sg = u32(o + 8).toInt()
                    for (ch in sc..ec) cmap[ch] = sg + (ch - sc)
                }
            }
        }
    }

    private fun readKern() {
        val k = tables["kern"]?.first ?: return
        val nTables = u16(k + 2)
        var o = k + 4
        for (t in 0 until nTables) {
            val len = u16(o + 2)
            val coverage = u16(o + 4)
            if (coverage shr 8 == 0 && (coverage and 1) == 1) {
                val nPairs = u16(o + 6)
                for (i in 0 until nPairs) {
                    val p = o + 14 + i * 6
                    kern[(u16(p).toLong() shl 16) or u16(p + 2).toLong()] = s16(p + 4)
                }
            }
            o += len
        }
    }

    // ------------------------------------------------------------------ GPOS pair kerning

    /** One PairPos subtable of the 'kern' feature. */
    private class PairSub(
        val coverage: Map<Int, Int>, val format: Int,
        val pairs: Map<Long, Int> = emptyMap(), // format 1: (coverage index, second glyph) → x advance
        val class1: Map<Int, Int> = emptyMap(), val class2: Map<Int, Int> = emptyMap(), val class2Count: Int = 0,
        val values: IntArray = IntArray(0), // format 2: class1 * class2Count + class2 → x advance
    )

    private fun gposKern(a: Int, b: Int): Int {
        for (sub in gposPairs) {
            val ci = sub.coverage[a] ?: continue
            if (sub.format == 1) {
                sub.pairs[(ci.toLong() shl 16) or b.toLong()]?.let { return it }
            } else {
                val c1 = sub.class1[a] ?: 0
                val c2 = sub.class2[b] ?: 0
                return sub.values.getOrElse(c1 * sub.class2Count + c2) { 0 }
            }
        }
        return 0
    }

    private fun readGpos() {
        val g = tables["GPOS"]?.first ?: return
        val features = g + u16(g + 6)
        val lookups = g + u16(g + 8)
        val wanted = sortedSetOf<Int>()
        for (i in 0 until u16(features)) {
            val r = features + 2 + i * 6
            if (String(data, r, 4, Charsets.ISO_8859_1) != "kern") continue
            val f = features + u16(r + 4)
            for (k in 0 until u16(f + 2)) wanted.add(u16(f + 4 + k * 2))
        }
        for (li in wanted) {
            if (li >= u16(lookups)) continue
            val l = lookups + u16(lookups + 2 + li * 2)
            val type = u16(l)
            for (k in 0 until u16(l + 4)) {
                var st = l + u16(l + 6 + k * 2)
                var t = type
                if (t == 9) { t = u16(st + 2); st += buf.getInt(st + 4) }
                if (t == 2) runCatching { readPairPos(st) }
            }
        }
    }

    private fun valueSize(fmt: Int) = Integer.bitCount(fmt and 0xff) * 2

    /** X advance of a value record (0 if absent). */
    private fun xAdvance(o: Int, fmt: Int): Int =
        if (fmt and 4 == 0) 0 else s16(o + Integer.bitCount(fmt and 3) * 2)

    private fun readPairPos(st: Int) {
        val format = u16(st)
        val coverage = readCoverage(st + u16(st + 2))
        val vf1 = u16(st + 4); val vf2 = u16(st + 6)
        val s1 = valueSize(vf1); val s2 = valueSize(vf2)
        if (format == 1) {
            val pairs = HashMap<Long, Int>()
            for (i in 0 until u16(st + 8)) {
                val ps = st + u16(st + 10 + i * 2)
                for (j in 0 until u16(ps)) {
                    val r = ps + 2 + j * (2 + s1 + s2)
                    val x = xAdvance(r + 2, vf1)
                    if (x != 0) pairs[(i.toLong() shl 16) or u16(r).toLong()] = x
                }
            }
            gposPairs.add(PairSub(coverage, 1, pairs = pairs))
        } else if (format == 2) {
            val c1 = readClassDef(st + u16(st + 8))
            val c2 = readClassDef(st + u16(st + 10))
            val n1 = u16(st + 12); val n2 = u16(st + 14)
            val values = IntArray(n1 * n2) { xAdvance(st + 16 + it * (s1 + s2), vf1) }
            gposPairs.add(PairSub(coverage, 2, class1 = c1, class2 = c2, class2Count = n2, values = values))
        }
    }

    private fun readCoverage(o: Int): Map<Int, Int> {
        val m = HashMap<Int, Int>()
        when (u16(o)) {
            1 -> for (i in 0 until u16(o + 2)) m[u16(o + 4 + i * 2)] = i
            2 -> for (i in 0 until u16(o + 2)) {
                val r = o + 4 + i * 6
                val start = u16(r); val end = u16(r + 2); val idx = u16(r + 4)
                for (gl in start..end) m[gl] = idx + gl - start
            }
        }
        return m
    }

    private fun readClassDef(o: Int): Map<Int, Int> {
        val m = HashMap<Int, Int>()
        when (u16(o)) {
            1 -> { val start = u16(o + 2); for (i in 0 until u16(o + 4)) u16(o + 6 + i * 2).takeIf { it != 0 }?.let { m[start + i] = it } }
            2 -> for (i in 0 until u16(o + 2)) {
                val r = o + 4 + i * 6
                val c = u16(r + 4)
                if (c != 0) for (gl in u16(r)..u16(r + 2)) m[gl] = c
            }
        }
        return m
    }

    private fun name(id: Int): String? {
        val n = tables["name"]?.first ?: return null
        val count = u16(n + 2)
        val strings = n + u16(n + 4)
        var fallback: String? = null
        for (i in 0 until count) {
            val r = n + 6 + i * 12
            val pid = u16(r); val nid = u16(r + 6); val len = u16(r + 8); val o = u16(r + 10)
            if (nid != id) continue
            val bytes = data.copyOfRange(strings + o, strings + o + len)
            if (pid == 3 || pid == 0) return String(bytes, Charsets.UTF_16BE)
            fallback = String(bytes, Charsets.ISO_8859_1)
        }
        return fallback
    }

    fun glyph(cp: Int): Int = cmap[cp] ?: 0
    fun hasGlyph(cp: Int): Boolean = cmap.containsKey(cp)
    fun advance(g: Int): Int = advances.getOrElse(g) { 0 }
    fun kerning(a: Int, b: Int): Int {
        val key = (a.toLong() shl 16) or b.toLong()
        if (kern.isNotEmpty()) return kern[key] ?: 0
        if (gposPairs.isEmpty()) return 0
        return gposCache.getOrPut(key) { gposKern(a, b) }
    }
    val codepoints: Set<Int> get() = cmap.keys

    /** Width of [text] at [size] in the same units as [size]. */
    fun width(text: String, size: Double): Double {
        var w = 0
        var prev = -1
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val g = glyph(cp)
            if (prev >= 0) w += kerning(prev, g)
            w += advance(g)
            prev = g
            i += Character.charCount(cp)
        }
        return w * size / unitsPerEm
    }

    private fun glyphRange(g: Int): Pair<Int, Int> {
        val loca = off("loca")
        val (a, b) = if (longLoca) u32(loca + g * 4).toInt() to u32(loca + g * 4 + 4).toInt()
        else u16(loca + g * 2) * 2 to u16(loca + g * 2 + 2) * 2
        return off("glyf") + a to (b - a)
    }

    /** Glyph ids a composite glyph refers to (for subsetting). */
    fun components(g: Int): List<Int> {
        val (o, len) = glyphRange(g)
        if (len == 0 || s16(o) >= 0) return emptyList()
        val out = ArrayList<Int>()
        var p = o + 10
        while (true) {
            val flags = u16(p); out.add(u16(p + 2)); p += 4
            p += if (flags and 1 != 0) 4 else 2
            p += when { flags and 8 != 0 -> 2; flags and 0x40 != 0 -> 4; flags and 0x80 != 0 -> 8; else -> 0 }
            if (flags and 0x20 == 0) break
        }
        return out
    }

    /** Outline of glyph [g] in font units (y up), transformed by the 2×3 matrix [m]. */
    fun outline(g: Int, path: Path, m: DoubleArray = doubleArrayOf(1.0, 0.0, 0.0, 1.0, 0.0, 0.0), depth: Int = 0) {
        if (depth > 8) return
        val (o, len) = glyphRange(g)
        if (len == 0) return
        val nContours = s16(o)
        fun tx(x: Double, y: Double) = doubleArrayOf(m[0] * x + m[2] * y + m[4], m[1] * x + m[3] * y + m[5])
        if (nContours < 0) {
            var p = o + 10
            while (true) {
                val flags = u16(p); val gi = u16(p + 2); p += 4
                val dx: Double; val dy: Double
                if (flags and 1 != 0) { dx = s16(p).toDouble(); dy = s16(p + 2).toDouble(); p += 4 }
                else { dx = buf.get(p).toDouble(); dy = buf.get(p + 1).toDouble(); p += 2 }
                var a = 1.0; var b = 0.0; var c = 0.0; var d = 1.0
                when {
                    flags and 8 != 0 -> { a = f2dot14(p); d = a; p += 2 }
                    flags and 0x40 != 0 -> { a = f2dot14(p); d = f2dot14(p + 2); p += 4 }
                    flags and 0x80 != 0 -> { a = f2dot14(p); b = f2dot14(p + 2); c = f2dot14(p + 4); d = f2dot14(p + 6); p += 8 }
                }
                // child transform, then ours
                val cm = doubleArrayOf(
                    m[0] * a + m[2] * b, m[1] * a + m[3] * b,
                    m[0] * c + m[2] * d, m[1] * c + m[3] * d,
                    m[0] * dx + m[2] * dy + m[4], m[1] * dx + m[3] * dy + m[5],
                )
                outline(gi, path, cm, depth + 1)
                if (flags and 0x20 == 0) break
            }
            return
        }
        val endPts = IntArray(nContours) { u16(o + 10 + it * 2) }
        val nPts = if (nContours == 0) 0 else endPts.last() + 1
        var p = o + 10 + nContours * 2
        val insLen = u16(p); p += 2 + insLen
        val flags = IntArray(nPts)
        var i = 0
        while (i < nPts) {
            val f = buf.get(p++).toInt() and 0xff
            flags[i++] = f
            if (f and 8 != 0) {
                val r = buf.get(p++).toInt() and 0xff
                repeat(r) { if (i < nPts) flags[i++] = f }
            }
        }
        val xs = IntArray(nPts); val ys = IntArray(nPts)
        var v = 0
        for (k in 0 until nPts) {
            val f = flags[k]
            v += when {
                f and 2 != 0 -> { val d = buf.get(p++).toInt() and 0xff; if (f and 16 != 0) d else -d }
                f and 16 != 0 -> 0
                else -> { val d = s16(p); p += 2; d }
            }
            xs[k] = v
        }
        v = 0
        for (k in 0 until nPts) {
            val f = flags[k]
            v += when {
                f and 4 != 0 -> { val d = buf.get(p++).toInt() and 0xff; if (f and 32 != 0) d else -d }
                f and 32 != 0 -> 0
                else -> { val d = s16(p); p += 2; d }
            }
            ys[k] = v
        }
        var start = 0
        for (end in endPts) {
            val n = end - start + 1
            if (n <= 0) { start = end + 1; continue }
            // contour points; make the first one on-curve (inserting a midpoint if none is)
            val pts = ArrayList<DoubleArray>(n + 1)
            for (k in 0 until n) { val j = start + k; pts.add(tx(xs[j].toDouble(), ys[j].toDouble()) + (if (flags[j] and 1 != 0) 1.0 else 0.0)) }
            val firstOn = pts.indexOfFirst { it[2] == 1.0 }
            if (firstOn < 0) {
                val a = pts[0]; val b = pts[1 % n]
                pts.add(0, doubleArrayOf((a[0] + b[0]) / 2, (a[1] + b[1]) / 2, 1.0))
            } else java.util.Collections.rotate(pts, -firstOn)
            val cnt = pts.size
            path.moveTo(pts[0][0], pts[0][1])
            var k = 1
            while (k < cnt) {
                val q = pts[k]
                if (q[2] == 1.0) { path.lineTo(q[0], q[1]); k++; continue }
                val nx = pts[(k + 1) % cnt]
                if (nx[2] == 1.0) { path.quadTo(q[0], q[1], nx[0], nx[1]); k += 2 }
                else { path.quadTo(q[0], q[1], (q[0] + nx[0]) / 2, (q[1] + nx[1]) / 2); k++ }
            }
            path.close()
            start = end + 1
        }
    }

    private fun f2dot14(o: Int) = s16(o) / 16384.0

    /**
     * Appends the outline of [text] to [path], in a y-down coordinate system: [x], [baseline] is the
     * pen position and [size] the font size.
     */
    fun textPath(text: String, x: Double, baseline: Double, size: Double, path: Path) {
        val s = size / unitsPerEm
        var pen = x
        var prev = -1
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val g = glyph(cp)
            if (prev >= 0) pen += kerning(prev, g) * s
            outline(g, path, doubleArrayOf(s, 0.0, 0.0, -s, pen, baseline))
            pen += advance(g) * s
            prev = g
            i += Character.charCount(cp)
        }
    }

    /** Raw table bytes (for subsetting). */
    fun table(tag: String): ByteArray? = tables[tag]?.let { (o, l) -> data.copyOfRange(o, o + l) }
    fun tableTags(): Set<String> = tables.keys
    fun glyphBytes(g: Int): ByteArray { val (o, l) = glyphRange(g); return data.copyOfRange(o, o + l) }

    companion object {
        private val cache = HashMap<String, TrueType>()

        /** One of the bundled fonts, e.g. "LeagueSpartan-Bold". */
        @Synchronized
        fun bundled(name: String): TrueType = cache.getOrPut(name) { TrueType(Resources.bytes("fonts/$name.ttf")) }

        val TITLE get() = bundled("LeagueSpartan-Bold")
        val SERIF get() = bundled("SortsMillGoudy-Regular")
    }
}
