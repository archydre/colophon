package io.github.archydre.colophon.core.input

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/**
 * Reads Mobipocket files: MOBI (version 6, Mobi 7 markup) and KF8 (AZW3, and the KF8 half of
 * "combo" .mobi files). Text records are decompressed (PalmDOC or HUFF/CDIC); KF8 skeletons and
 * fragments are kept in stream order, which preserves the reading order of the content.
 * DRM-protected files are refused.
 */
object MobiReader {
    fun isMobi(data: ByteArray): Boolean =
        data.size > 68 && String(data, 60, 8, Charsets.ISO_8859_1).let { it == "BOOKMOBI" || it == "TEXtREAd" }

    private class Pdb(val data: ByteArray) {
        val buf: ByteBuffer = ByteBuffer.wrap(data)
        val count = buf.getShort(76).toInt() and 0xffff
        val offsets = IntArray(count) { buf.getInt(78 + it * 8) }
        fun record(i: Int): ByteArray {
            val start = offsets[i]
            val end = if (i + 1 < count) offsets[i + 1] else data.size
            return data.copyOfRange(start, maxOf(start, end))
        }
    }

    private class Header(val pdb: Pdb, val base: Int) {
        val r0: ByteArray = pdb.record(base)
        val b: ByteBuffer = ByteBuffer.wrap(r0)
        val compression = u16(0)
        val textLength = b.getInt(4)
        val textRecords = u16(8)
        val encryption = u16(12)
        val hasMobi = r0.size > 20 && String(r0, 16, 4, Charsets.ISO_8859_1) == "MOBI"
        val headerLen = if (hasMobi) b.getInt(20) else 0
        val encoding = if (hasMobi) b.getInt(28) else 1252
        val version = if (hasMobi) b.getInt(36) else 1
        val firstImage = if (hasMobi && headerLen >= 0x5c) b.getInt(108) else -1
        val huffOffset = if (hasMobi && headerLen >= 0x64) b.getInt(112) else 0
        val huffCount = if (hasMobi && headerLen >= 0x64) b.getInt(116) else 0
        val hasExth = hasMobi && (b.getInt(128) and 0x40) != 0
        val extraFlags = if (hasMobi && headerLen >= 0xe4) u16(242) else 0
        val fdst = if (hasMobi && version >= 8 && headerLen >= 0xc8) b.getInt(192) else -1
        val fullName: String = if (hasMobi) {
            val o = b.getInt(84); val l = b.getInt(88)
            if (o > 0 && o + l <= r0.size) String(r0, o, l, if (encoding == 65001) Charsets.UTF_8 else Charsets.ISO_8859_1) else ""
        } else ""
        val exth = HashMap<Int, MutableList<ByteArray>>()

        init {
            if (hasExth) {
                var o = 16 + headerLen
                if (o + 12 <= r0.size && String(r0, o, 4, Charsets.ISO_8859_1) == "EXTH") {
                    val n = b.getInt(o + 8)
                    o += 12
                    repeat(n) {
                        if (o + 8 > r0.size) return@repeat
                        val t = b.getInt(o); val l = b.getInt(o + 4)
                        if (l < 8 || o + l > r0.size) return@repeat
                        exth.getOrPut(t) { ArrayList() }.add(r0.copyOfRange(o + 8, o + l))
                        o += l
                    }
                }
            }
        }

        fun u16(o: Int) = b.getShort(o).toInt() and 0xffff
        fun exthString(t: Int): String? = exth[t]?.firstOrNull()?.let { String(it, if (encoding == 65001) Charsets.UTF_8 else charset("windows-1252")).trim() }
        fun exthInt(t: Int): Int? = exth[t]?.firstOrNull()?.takeIf { it.size >= 4 }?.let { ByteBuffer.wrap(it).int }
        val charset get() = if (encoding == 65001) Charsets.UTF_8 else charset("windows-1252")
    }

    fun read(data: ByteArray): EbookContent {
        val pdb = Pdb(data)
        var h = Header(pdb, 0)
        if (h.encryption != 0) throw DrmException("This Kindle book is DRM-protected. Colophon can only read DRM-free books.")
        // combo file: prefer the KF8 part
        h.exthInt(121)?.takeIf { it in 1 until pdb.count }?.let { boundary ->
            val k = Header(pdb, boundary)
            if (k.hasMobi && k.version >= 8) h = k
        }
        val text = decompress(pdb, h)
        val meta = HashMap<String, String>()
        (h.exthString(503) ?: h.fullName.ifEmpty { null } ?: String(data, 0, 32, Charsets.ISO_8859_1).trimEnd('\u0000'))
            .let { meta["title"] = it }
        h.exthString(100)?.let { meta["author"] = it }
        h.exthString(101)?.let { meta["publisher"] = it }
        h.exthString(103)?.let { meta["description"] = org.jsoup.Jsoup.parse(it).text() }
        h.exthString(524)?.let { meta["lang"] = it }
        h.exth[105]?.let { s -> meta["subjects"] = s.joinToString("\n") { String(it, h.charset).trim() } }

        // images: records from firstImage on (the record index base is the MOBI header of the whole file for both parts)
        val first = h.firstImage.let { if (it > 0 && h.base > 0) it + h.base else it }
        val images = LinkedHashMap<Int, ByteArray>() // 1-based recindex → bytes
        if (first > 0) {
            var i = first
            var n = 1
            while (i < pdb.count) {
                val r = pdb.record(i)
                val tag = if (r.size >= 4) String(r, 0, 4, Charsets.ISO_8859_1) else ""
                if (tag in setOf("FLIS", "FCIS", "SRCS", "BOUN", "FDST", "DATP", "RESC", "CONT", "CRES", "kind", "EOF\u0000") || tag.startsWith("é\u008e\r\n")) {
                    if (tag == "BOUN" || tag == "EOF\u0000") break
                    i++; n++; continue
                }
                if (isImage(r)) images[n] = r
                i++; n++
            }
        }
        val cover = h.exthInt(201)?.let { images[it + 1] }
        val resources = images.mapKeys { "images/${it.key}" }

        return if (h.version >= 8) kf8(h, pdb, text, meta, resources, cover) else mobi6(h, text, meta, resources, cover)
    }

    private fun isImage(r: ByteArray) = r.size > 8 && (
        (r[0] == 0xff.toByte() && r[1] == 0xd8.toByte()) || (r[0] == 0x89.toByte() && r[1] == 'P'.code.toByte()) ||
            (r[0] == 'G'.code.toByte() && r[1] == 'I'.code.toByte() && r[2] == 'F'.code.toByte())
        )

    private fun mobi6(h: Header, text: ByteArray, meta: Map<String, String>, res: Map<String, ByteArray>, cover: ByteArray?): EbookContent {
        var html = String(insertFileposAnchors(text), h.charset)
        html = Regex("<a([^>]*?)filepos=\"?0*(\\d+)\"?", RegexOption.IGNORE_CASE).replace(html) { "<a${it.groupValues[1]}href=\"#filepos${it.groupValues[2]}\"" }
        html = Regex("<img([^>]*?)recindex=\"?0*(\\d+)\"?", RegexOption.IGNORE_CASE).replace(html) { "<img${it.groupValues[1]}src=\"images/${it.groupValues[2]}\"" }
        // each <mbp:pagebreak/> starts a new "page" (chapters are almost always separated by one)
        val parts = html.split(Regex("<mbp:pagebreak\\s*/?>", RegexOption.IGNORE_CASE))
        val docs = parts.mapIndexed { i, p -> HtmlDoc("part-$i.html", "<html><body>$p</body></html>") }.filter { it.html.length > 30 }
        return EbookContent(docs, emptyList(), res, emptyList(), meta, cover)
    }

    /** MOBI 6 links point at byte offsets in the text: put an anchor at each target. */
    private fun insertFileposAnchors(text: ByteArray): ByteArray {
        val raw = String(text, Charsets.ISO_8859_1)
        val targets = Regex("filepos=\"?0*(\\d+)", RegexOption.IGNORE_CASE).findAll(raw).mapNotNull { it.groupValues[1].toIntOrNull() }
            .filter { it in 0 until text.size }.toSortedSet()
        if (targets.isEmpty()) return text
        val out = java.io.ByteArrayOutputStream(text.size + targets.size * 24)
        var last = 0
        for (t in targets) {
            // never inside a tag: move back to the tag's start
            var pos = t
            val lt = raw.lastIndexOf('<', pos - 1); val gt = raw.lastIndexOf('>', pos - 1)
            if (lt > gt) pos = lt
            if (pos < last) continue
            out.write(text, last, pos - last)
            out.write("<a id=\"filepos$t\"></a>".toByteArray())
            last = pos
        }
        out.write(text, last, text.size - last)
        return out.toByteArray()
    }

    private fun kf8(h: Header, pdb: Pdb, text: ByteArray, meta: Map<String, String>, res: Map<String, ByteArray>, cover: ByteArray?): EbookContent {
        // FDST: flow 0 is the HTML, the others are CSS/SVG
        val flows = ArrayList<ByteArray>()
        val fdstRec = if (h.fdst in 1 until pdb.count) h.fdst + h.base else -1
        val fd = if (fdstRec in 1 until pdb.count) pdb.record(fdstRec) else null
        if (fd != null && fd.size >= 12 && String(fd, 0, 4, Charsets.ISO_8859_1) == "FDST") {
            val b = ByteBuffer.wrap(fd)
            val n = b.getInt(8)
            for (i in 0 until n) {
                val s = b.getInt(12 + i * 8); val e = b.getInt(16 + i * 8)
                if (s in 0..e && e <= text.size) flows.add(text.copyOfRange(s, e))
            }
        }
        if (flows.isEmpty()) flows.add(text)
        val css = flows.drop(1).map { String(it, h.charset) }.filter { "{" in it && "<svg" !in it }
        val flow0 = flows[0]

        // rebuild each XHTML file from its skeleton and fragments (SKEL and FRAG indexes)
        fun idx(o: Int) = if (h.hasMobi && h.headerLen >= o + 4 - 16) h.b.getInt(o).let { if (it in 0 until pdb.count - h.base) it + h.base else -1 } else -1
        val skels = runCatching { readIndex(pdb, idx(252)) }.getOrNull().orEmpty()
        val frags = runCatching { readIndex(pdb, idx(248)) }.getOrNull().orEmpty()
        class Part(val bytes: ByteArray, val fragStarts: Map<Int, Int>) // fid → start of the fragment in the file
        val parts = ArrayList<Part>()
        if (skels.isNotEmpty() && frags.isNotEmpty()) {
            var fragPtr = 0
            for (sk in skels) {
                val count = sk.tags[1]?.firstOrNull() ?: 0
                val (skStart, skLen) = sk.tags[6].orEmpty().let { (it.getOrNull(0) ?: 0) to (it.getOrNull(1) ?: 0) }
                if (skStart + skLen > flow0.size) break
                var file = flow0.copyOfRange(skStart, skStart + skLen)
                var base = skStart + skLen
                val starts = HashMap<Int, Int>()
                repeat(count) {
                    val fr = frags.getOrNull(fragPtr) ?: return@repeat
                    val insert = (fr.ident.toIntOrNull() ?: 0) - skStart
                    val len = fr.tags[6]?.getOrNull(1) ?: 0
                    if (insert in 0..file.size && base + len <= flow0.size) {
                        // in reverse order, earlier fragments shift with later inserts: record after insert
                        for ((k, v) in starts) if (v >= insert) starts[k] = v + len
                        starts[fragPtr] = insert
                        file = file.copyOfRange(0, insert) + flow0.copyOfRange(base, base + len) + file.copyOfRange(insert, file.size)
                    }
                    base += len
                    fragPtr++
                }
                parts.add(Part(file, starts))
            }
        }
        if (parts.isEmpty()) {
            // no indexes: one file per <html>
            val s = String(flow0, Charsets.ISO_8859_1)
            val cuts = Regex("<html[\\s>]").findAll(s).map { it.range.first }.toList().ifEmpty { listOf(0) }
            for ((i, c) in cuts.withIndex()) parts.add(Part(flow0.copyOfRange(if (i == 0) 0 else c, cuts.getOrElse(i + 1) { flow0.size }), emptyMap()))
        }

        // internal links: kindle:pos:fid:XXXX:off:YYYYYYYYYY → an anchor at that spot
        val fidFile = HashMap<Int, Int>()
        parts.forEachIndexed { i, p -> for (f in p.fragStarts.keys) fidFile[f] = i }
        val posRx = Regex("kindle:pos:fid:([0-9A-V]{4}):off:([0-9A-V]{10})")
        val anchors = HashMap<Int, MutableSet<Int>>() // file → byte positions
        fun target(fid: Int, off: Int): Pair<Int, Int>? {
            val f = fidFile[fid] ?: return null
            return f to (parts[f].fragStarts.getValue(fid) + off)
        }
        for (p in parts) for (m in posRx.findAll(String(p.bytes, Charsets.ISO_8859_1))) {
            target(base32(m.groupValues[1]), base32(m.groupValues[2]))?.let { (f, pos) -> anchors.getOrPut(f) { HashSet() }.add(pos) }
        }
        fun anchorName(f: Int, pos: Int) = "kp-$f-$pos"
        val docs = parts.mapIndexed { i, p ->
            val withAnchors = insertAnchors(p.bytes, anchors[i].orEmpty()) { anchorName(i, it) }
            var html = String(withAnchors, h.charset)
            html = Regex("kindle:embed:([0-9A-V]{4})(\\?mime=[^\"')]*)?").replace(html) { "images/${base32(it.groupValues[1])}" }
            html = posRx.replace(html) { m ->
                target(base32(m.groupValues[1]), base32(m.groupValues[2]))?.let { (f, pos) -> "part-$f.html#${anchorName(f, pos)}" } ?: "#"
            }
            html = Regex("<\\?xml[^>]*>").replace(html, "")
            HtmlDoc("part-$i.html", Regex("<head[\\s>].*?</head>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).replace(html, ""))
        }

        // table of contents from the NCX index
        val toc = ArrayList<TocItem>()
        runCatching {
            for (e in readIndex(pdb, idx(244), labels = true)) {
                val label = e.label ?: continue
                val fid = e.tags[6]?.getOrNull(0) ?: continue
                val off = e.tags[6]?.getOrNull(1) ?: 0
                val (f, pos) = target(fid, off) ?: continue
                toc.add(TocItem(1 + (e.tags[4]?.firstOrNull() ?: 0), label, "part-$f.html", if (off == 0) "" else anchorName(f, pos)))
            }
        }
        // the NCX is stored depth by depth; the outline wants reading order
        val order = toc.withIndex().sortedWith(compareBy({ docsIndex(it.value.path) }, { it.value.level }, { it.index })).map { it.value }
        return EbookContent(docs, css, res, order, meta, cover)
    }

    private fun docsIndex(path: String) = path.removePrefix("part-").removeSuffix(".html").toIntOrNull() ?: 0

    private fun insertAnchors(data: ByteArray, positions: Set<Int>, name: (Int) -> String): ByteArray {
        if (positions.isEmpty()) return data
        val raw = String(data, Charsets.ISO_8859_1)
        val out = java.io.ByteArrayOutputStream(data.size + positions.size * 24)
        var last = 0
        for (t in positions.filter { it in 0..data.size }.sorted()) {
            var pos = t
            val lt = raw.lastIndexOf('<', pos - 1); val gt = raw.lastIndexOf('>', pos - 1)
            if (lt > gt) pos = lt // never inside a tag
            if (pos < last) continue
            out.write(data, last, pos - last)
            out.write("<a id=\"${name(t)}\"></a>".toByteArray())
            last = pos
        }
        out.write(data, last, data.size - last)
        return out.toByteArray()
    }

    // ------------------------------------------------------------------ INDX records

    class IndexEntry(val ident: String, val tags: Map<Int, List<Int>>, val label: String?)

    /** Reads a KF8 index (header record at [first]); labels (tag 3) are resolved from the CNCX records. */
    private fun readIndex(pdb: Pdb, first: Int, labels: Boolean = false): List<IndexEntry> {
        if (first < 0) return emptyList()
        val hdr = pdb.record(first)
        if (String(hdr, 0, 4, Charsets.ISO_8859_1) != "INDX") return emptyList()
        val hb = ByteBuffer.wrap(hdr)
        val hlen = hb.getInt(4)
        val nrec = hb.getInt(24)
        val ncncx = hb.getInt(52)
        // TAGX
        val tags = ArrayList<IntArray>()
        var cbCount = 1
        if (String(hdr, hlen, 4, Charsets.ISO_8859_1) == "TAGX") {
            val len = hb.getInt(hlen + 4)
            cbCount = hb.getInt(hlen + 8)
            var o = hlen + 12
            while (o + 4 <= hlen + len) { tags.add(IntArray(4) { hdr[o + it].toInt() and 0xff }); o += 4 }
        }
        val cncx = (0 until ncncx).map { pdb.record(first + 1 + nrec + it) }
        fun cncxString(off: Int): String? {
            val r = cncx.getOrNull(off / 0x10000) ?: return null
            var p = off % 0x10000
            val (len, used) = decint(r, p)
            p += used
            return if (len >= 0 && p + len <= r.size) String(r, p, len, Charsets.UTF_8) else null
        }
        val out = ArrayList<IndexEntry>()
        for (k in 1..nrec) {
            val rec = pdb.record(first + k)
            val b = ByteBuffer.wrap(rec)
            val idxt = b.getInt(20)
            val count = b.getInt(24)
            for (e in 0 until count) {
                val start = b.getShort(idxt + 4 + e * 2).toInt() and 0xffff
                val identLen = rec[start].toInt() and 0xff
                val ident = String(rec, start + 1, identLen, Charsets.ISO_8859_1)
                var pos = start + 1 + identLen
                val cbs = IntArray(cbCount) { rec[pos + it].toInt() and 0xff }
                pos += cbCount
                // which tags are present, and how many values each has
                class Want(val tag: Int, val count: Int?, val bytes: Int?, val vpe: Int)
                val wants = ArrayList<Want>()
                var cbi = 0
                for ((tag, vpe, mask0, end) in tags.map { listOf(it[0], it[1], it[2], it[3]) }) {
                    if (end == 1) { cbi++; continue }
                    var mask = mask0
                    var value = cbs.getOrElse(cbi) { 0 } and mask
                    if (value == 0) continue
                    if (value == mask) {
                        if (Integer.bitCount(mask) > 1) {
                            val (v, used) = decint(rec, pos); pos += used
                            wants.add(Want(tag, null, v, vpe))
                        } else wants.add(Want(tag, 1, null, vpe))
                    } else {
                        while (mask and 1 == 0) { mask = mask shr 1; value = value shr 1 }
                        wants.add(Want(tag, value, null, vpe))
                    }
                }
                val values = HashMap<Int, List<Int>>()
                for (w in wants) {
                    val vals = ArrayList<Int>()
                    if (w.count != null) repeat(w.count * w.vpe) { val (v, used) = decint(rec, pos); pos += used; vals.add(v) }
                    else { val end = pos + w.bytes!!; while (pos < end) { val (v, used) = decint(rec, pos); pos += used; vals.add(v) } }
                    values[w.tag] = vals
                }
                out.add(IndexEntry(ident, values, if (labels) values[3]?.firstOrNull()?.let { cncxString(it) } else null))
            }
        }
        return out
    }

    /** Forward-encoded variable-width integer: (value, bytes used). */
    private fun decint(d: ByteArray, at: Int): Pair<Int, Int> {
        var v = 0
        var i = at
        while (i < d.size) {
            val b = d[i++].toInt() and 0xff
            v = (v shl 7) or (b and 0x7f)
            if (b and 0x80 != 0) break
        }
        return v to (i - at)
    }

    private fun base32(s: String): Int = s.fold(0) { acc, c -> acc * 32 + (if (c.isDigit()) c - '0' else c - 'A' + 10) }

    // ------------------------------------------------------------------ text records

    private fun decompress(pdb: Pdb, h: Header): ByteArray {
        val out = ByteArrayOutputStream(maxOf(h.textLength, 1024))
        val huff = if (h.compression == 17480) Huffcdic(pdb, h.huffOffset + h.base, h.huffCount) else null
        for (i in 1..h.textRecords) {
            val idx = h.base + i
            if (idx >= pdb.count) break
            val rec = pdb.record(idx)
            val size = rec.size - trailingSize(rec, h.extraFlags)
            val body = rec.copyOfRange(0, maxOf(0, size))
            out.write(when (h.compression) {
                1 -> body
                2 -> palmdoc(body)
                17480 -> huff!!.unpack(body)
                else -> throw IllegalArgumentException("unknown MOBI compression ${h.compression}")
            })
        }
        val all = out.toByteArray()
        return if (h.textLength in 1 until all.size) all.copyOf(h.textLength) else all
    }

    private fun trailingSize(data: ByteArray, flags: Int): Int {
        fun entry(size: Int): Int {
            var bitpos = 0; var result = 0; var s = size
            if (s <= 0) return 0
            while (true) {
                val v = data[s - 1].toInt() and 0xff
                result = result or ((v and 0x7f) shl bitpos)
                bitpos += 7; s--
                if (v and 0x80 != 0 || bitpos >= 28 || s == 0) return result
            }
        }
        var num = 0
        var f = flags shr 1
        while (f != 0) {
            if (f and 1 != 0) num += entry(data.size - num)
            f = f shr 1
        }
        if (flags and 1 != 0 && data.size - num - 1 >= 0) num += (data[data.size - num - 1].toInt() and 3) + 1
        return num
    }

    fun palmdoc(d: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(d.size * 2)
        var o = ByteArray(4096)
        var n = 0
        fun put(b: Int) { if (n == o.size) o = o.copyOf(n * 2); o[n++] = b.toByte() }
        var i = 0
        while (i < d.size) {
            val c = d[i++].toInt() and 0xff
            when {
                c == 0 || c in 0x09..0x7f -> put(c)
                c in 1..8 -> repeat(c) { if (i < d.size) put(d[i++].toInt() and 0xff) }
                c in 0x80..0xbf -> {
                    if (i >= d.size) break
                    val m = ((c shl 8) or (d[i++].toInt() and 0xff)) and 0x3fff
                    val dist = m shr 3
                    val len = (m and 7) + 3
                    if (dist in 1..n) repeat(len) { put(o[n - dist].toInt() and 0xff) }
                }
                else -> { put(' '.code); put(c xor 0x80) }
            }
        }
        out.write(o, 0, n)
        return out.toByteArray()
    }

    /** HUFF/CDIC decompression (port of the well-known MobiPocket algorithm). */
    private class Huffcdic(pdb: Pdb, first: Int, count: Int) {
        private val dict1 = LongArray(256)
        private val mincode = LongArray(33)
        private val maxcode = LongArray(33)
        private val dictionary = ArrayList<Pair<ByteArray, Boolean>>()

        init {
            val huff = ByteBuffer.wrap(pdb.record(first))
            val off1 = huff.getInt(8); val off2 = huff.getInt(12)
            for (i in 0 until 256) dict1[i] = huff.getInt(off1 + i * 4).toLong() and 0xffffffffL
            for (i in 0 until 32) {
                val lo = huff.getInt(off2 + i * 8).toLong() and 0xffffffffL
                val hi = huff.getInt(off2 + i * 8 + 4).toLong() and 0xffffffffL
                mincode[i + 1] = lo shl (32 - (i + 1))
                maxcode[i + 1] = ((hi + 1) shl (32 - (i + 1))) - 1
            }
            for (k in 1 until count) {
                val cd = pdb.record(first + k)
                val b = ByteBuffer.wrap(cd)
                val phrases = b.getInt(8)
                val bits = b.getInt(12)
                val n = minOf(1 shl bits, phrases - dictionary.size)
                for (j in 0 until n) {
                    val off = b.getShort(16 + j * 2).toInt() and 0xffff
                    val blen = b.getShort(16 + off).toInt() and 0xffff
                    dictionary.add(cd.copyOfRange(18 + off, 18 + off + (blen and 0x7fff)) to (blen and 0x8000 != 0))
                }
            }
        }

        fun unpack(data: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            unpackInto(data, out, 0)
            return out.toByteArray()
        }

        private fun unpackInto(data: ByteArray, out: ByteArrayOutputStream, depth: Int) {
            if (depth > 32) return
            var bitsleft = data.size * 8
            val padded = data + ByteArray(8)
            var pos = 0
            fun read64(p: Int): Long { var x = 0L; for (k in 0 until 8) x = (x shl 8) or (padded[p + k].toLong() and 0xff); return x }
            var x = read64(0)
            var n = 32
            while (true) {
                if (n <= 0) { pos += 4; x = read64(pos); n += 32 }
                val code = (x ushr n) and 0xffffffffL
                val v = dict1[(code ushr 24).toInt()]
                var codelen = (v and 0x1f).toInt()
                if (codelen == 0) break
                var maxc = (((v ushr 8) + 1) shl (32 - codelen)) - 1
                if (v and 0x80 == 0L) {
                    while (code < mincode[codelen]) codelen++
                    maxc = maxcode[codelen]
                }
                n -= codelen
                bitsleft -= codelen
                if (bitsleft < 0) break
                val r = ((maxc - code) ushr (32 - codelen)).toInt()
                if (r !in dictionary.indices) break
                val (slice, flag) = dictionary[r]
                if (!flag) {
                    val sub = ByteArrayOutputStream(); unpackInto(slice, sub, depth + 1)
                    dictionary[r] = sub.toByteArray() to true
                    out.write(sub.toByteArray())
                } else out.write(slice)
            }
        }
    }
}
