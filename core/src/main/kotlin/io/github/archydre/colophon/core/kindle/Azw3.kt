package io.github.archydre.colophon.core.kindle

import io.github.archydre.colophon.core.epub.APP_NAME
import io.github.archydre.colophon.core.epub.EpubTree
import io.github.archydre.colophon.core.epub.TocEntry
import io.github.archydre.colophon.core.epub.Xml
import io.github.archydre.colophon.core.image.ImageCodec
import io.github.archydre.colophon.core.input.HtmlFrontend
import io.github.archydre.colophon.core.model.Book
import io.github.archydre.colophon.core.util.stripTags
import io.github.archydre.colophon.core.util.unescapeHtml
import org.jsoup.nodes.Comment
import org.jsoup.nodes.DataNode
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import kotlin.random.Random

/**
 * AZW3 (KF8) writer, from the compatible EPUB tree. No Calibre, no KindleGen.
 *
 * Layout (as KindleGen and Calibre write it): record 0 (PalmDOC + MOBI 8 header + EXTH), PalmDOC
 * compressed text records, then the NCX, fragment (FRAG/"chunk"), skeleton (SKEL) and guide indexes,
 * the images, FDST, FLIS, FCIS and EOF. The text has one skeleton per XHTML file with its body
 * content as a single fragment; flows 1+ hold the CSS.
 */
object Azw3 {
    private const val RECORD_SIZE = 4096
    private const val NULL = -1 // 0xFFFFFFFF

    fun base32(n: Int, digits: Int): String {
        val chars = "0123456789ABCDEFGHIJKLMNOPQRSTUV"
        var v = n
        val sb = StringBuilder()
        do { sb.append(chars[v % 32]); v /= 32 } while (v > 0)
        while (sb.length < digits) sb.append('0')
        return sb.reverse().toString()
    }

    private class FileText(val path: String, val skeleton: ByteArray, val chunk: ByteArray, val ids: Map<String, Int>, val links: List<Link>, val aid: String)
    private class Link(val pos: Int, val targetPath: String, val targetId: String)

    private val PLACEHOLDER = "kindle:pos:fid:0000:off:0000000000"

    fun build(book: Book, compat: EpubTree, codec: ImageCodec): ByteArray {
        // ---- resources (cover first, so its index is 0)
        val imagePaths = compat.files.keys.filter { it.startsWith("images/") && !it.endsWith(".svg") }
            .sortedBy { if (it == "images/cover.jpg") 0 else 1 }
        val resources = ArrayList<ByteArray>()
        val resIndex = HashMap<String, Int>() // path → 1-based index
        for (p in imagePaths) { resources.add(compat.files.getValue(p)); resIndex[p] = resources.size }
        val coverIdx = resIndex["images/cover.jpg"]?.minus(1)
        var thumbIdx: Int? = null
        compat.files["images/cover.jpg"]?.let { c ->
            codec.decode(c)?.let { r -> codec.encodeJpeg(r.scaled(330, r.height * 330 / r.width), 85) }?.let {
                resources.add(it); thumbIdx = resources.size - 1
            }
        }

        // ---- CSS flows
        val cssPaths = compat.files.keys.filter { it.endsWith(".css") }.sorted()
        val flowIndex = cssPaths.withIndex().associate { (i, p) -> p to i + 1 }

        // ---- one skeleton + one fragment per spine file
        val files = compat.spine.mapIndexed { i, path -> fileText(i, path, compat.files.getValue(path), resIndex, flowIndex) }
        val text = ByteArrayOutputStream()
        val skelStart = IntArray(files.size)
        val insertPos = IntArray(files.size)
        val chunkStart = IntArray(files.size)
        for ((i, f) in files.withIndex()) {
            skelStart[i] = text.size()
            val bodyTag = String(f.skeleton, Charsets.UTF_8).let { s -> s.indexOf("<body").let { b -> s.indexOf('>', b) + 1 } }
            insertPos[i] = skelStart[i] + utf8Len(String(f.skeleton, Charsets.UTF_8).substring(0, bodyTag))
            text.write(f.skeleton)
            chunkStart[i] = text.size()
            text.write(f.chunk)
        }
        val raw = text.toByteArray()
        // resolve internal links now that every position is known (placeholders have the final length)
        val fileNo = files.withIndex().associate { (i, f) -> f.path to i }
        for ((i, f) in files.withIndex()) for (l in f.links) {
            val fi = fileNo[l.targetPath] ?: continue
            val off = if (l.targetId.isEmpty()) 0 else files[fi].ids[l.targetId] ?: 0
            val s = "kindle:pos:fid:${base32(fi, 4)}:off:${base32(off, 10)}".toByteArray()
            System.arraycopy(s, 0, raw, chunkStart[i] + l.pos, s.size)
        }
        val flows = ArrayList<Pair<Int, Int>>()
        flows.add(0 to raw.size)
        val all = ByteArrayOutputStream()
        all.write(raw)
        for (p in cssPaths) {
            val start = all.size()
            all.write(kindleCss(compat.files.getValue(p).toString(Charsets.UTF_8)).toByteArray())
            flows.add(start to all.size())
        }
        val fullText = all.toByteArray()

        // ---- records
        val records = ArrayList<ByteArray>()
        records.add(ByteArray(0)) // record 0, filled in at the end
        val toc = flattenToc(compat.toc, fileNo, insertPos, raw.size)
        val (textRecords, recordLengths) = textRecords(fullText)
        val tbs = Tbs.build(toc, recordLengths)
        textRecords.forEachIndexed { i, r -> records.add(r + tbs[i]) }
        val firstNonText = records.size

        // NCX index
        val ncxIndex = records.size
        records.addAll(Index.ncx(toc))
        // FRAG (chunk) index
        val chunkIndex = records.size
        records.addAll(Index.chunks(files.indices.map { i -> Index.Chunk(insertPos[i], "P-//*[@aid='${files[i].aid}']", i, i, 0, files[i].chunk.size) }))
        // SKEL index
        val skelIndex = records.size
        records.addAll(Index.skeletons(files.indices.map { i -> Index.Skel("SKEL%010d".format(i), 1, skelStart[i], files[i].skeleton.size) }))
        // guide: where reading starts
        val guideIndex = records.size
        val startFile = fileNo[compat.firstBody] ?: 0
        records.addAll(Index.guide(listOf(Index.GuideRef("text", "Beginning", startFile, 0))))
        // images
        val firstResource = if (resources.isNotEmpty()) records.size else NULL
        records.addAll(resources)
        // FDST, FLIS, FCIS, EOF
        val fdst = records.size
        records.add(ByteArrayOutputStream().also { b ->
            DataOutputStream(b).apply { write("FDST".toByteArray()); writeInt(12); writeInt(flows.size); for ((s, e) in flows) { writeInt(s); writeInt(e) } }
        }.toByteArray())
        val flis = records.size
        records.add(bytes("464c49530000000800410000000000000000ffffffff000100030000000300000001ffffffff"))
        val fcis = records.size
        records.add(ByteArrayOutputStream().also { b ->
            DataOutputStream(b).apply {
                write("FCIS".toByteArray()); writeInt(0x14); writeInt(0x10); writeInt(2); writeInt(0); writeInt(fullText.size)
                writeInt(0); writeInt(0x28); writeInt(0); writeInt(0x28); writeInt(8); writeShort(1); writeShort(1); writeInt(0)
            }
        }.toByteArray())
        records.add(byteArrayOf(0xe9.toByte(), 0x8e.toByte(), 0x0d, 0x0a))

        records[0] = recordZero(
            book, fullText.size, textRecords.size, firstNonText, firstResource, fdst, flows.size, fcis, flis,
            ncxIndex, chunkIndex, skelIndex, guideIndex, resources.size, coverIdx, thumbIdx,
        )
        return pdb(book, records)
    }

    // ------------------------------------------------------------------ XHTML → KF8 text

    private fun fileText(i: Int, path: String, data: ByteArray, resIndex: Map<String, Int>, flowIndex: Map<String, Int>): FileText {
        val doc = Xml.parse(data.toString(Charsets.UTF_8))
        val html = doc.children().first()!!
        val aid = base32(i, 1)
        for (link in html.getElementsByTag("link")) {
            val target = HtmlFrontend.resolvePath(path, link.attr("href"))
            flowIndex[target]?.let { link.attr("href", "kindle:flow:${base32(it, 4)}?mime=text/css") }
        }
        for (img in html.getElementsByTag("img")) {
            img.removeAttr("srcset")
            val target = HtmlFrontend.resolvePath(path, img.attr("src"))
            resIndex[target]?.let { idx ->
                val mime = if (target.endsWith(".png")) "image/png" else if (target.endsWith(".gif")) "image/gif" else "image/jpeg"
                img.attr("src", "kindle:embed:${base32(idx, 4)}?mime=$mime")
            }
        }
        val body = html.getElementsByTag("body").first()!!
        body.attr("aid", aid)
        // the fragment: the body's content, with link placeholders and id positions recorded
        val sb = StringBuilder()
        val ids = HashMap<String, Int>()
        val links = ArrayList<Link>()
        for (c in body.childNodes()) write(c, sb, path, ids, links)
        val chunkStr = sb.toString()
        // positions were recorded in chars; convert to UTF-8 byte offsets
        val byteIds = ids.mapValues { utf8Len(chunkStr.substring(0, it.value)) }
        val byteLinks = links.map { Link(utf8Len(chunkStr.substring(0, it.pos)), it.targetPath, it.targetId) }
        for (c in body.childNodes().toList()) c.remove()
        val skel = StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>")
        write(html, skel, path, HashMap(), ArrayList())
        return FileText(path, skel.toString().toByteArray(), chunkStr.toByteArray(), byteIds, byteLinks, aid)
    }

    private val VOID = setOf("br", "hr", "img", "link", "meta", "col", "input", "area", "base", "wbr")

    /** Serializes with every element explicitly closed (`<br></br>`), as KF8 expects. */
    private fun write(n: Node, sb: StringBuilder, path: String, ids: MutableMap<String, Int>, links: MutableList<Link>) {
        when (n) {
            is TextNode -> sb.append(Xml.escText(n.wholeText))
            is DataNode -> sb.append(n.wholeData)
            is Comment -> {}
            is Element -> {
                if (n.id().isNotEmpty()) ids[n.id()] = sb.length
                sb.append('<').append(n.tagName())
                for (a in n.attributes()) {
                    if (a.key.startsWith("xmlns:") && a.key != "xmlns:epub") continue
                    sb.append(' ').append(a.key).append("=\"")
                    val href = a.value
                    if (a.key == "href" && n.tagName() == "a" && !href.contains(':') && href.isNotEmpty()) {
                        val file = href.substringBefore('#')
                        val target = if (file.isEmpty()) path else HtmlFrontend.resolvePath(path, file)
                        links.add(Link(sb.length, target, href.substringAfter('#', "")))
                        sb.append(PLACEHOLDER)
                    } else sb.append(Xml.escAttr(a.value))
                    sb.append('"')
                }
                sb.append('>')
                for (c in n.childNodes()) write(c, sb, path, ids, links)
                sb.append("</").append(n.tagName()).append('>')
            }
            else -> for (c in n.childNodes()) write(c, sb, path, ids, links)
        }
    }

    /** CSS for KF8: the @namespace rule is meaningless there; everything else is kept. */
    private fun kindleCss(css: String): String = css.replace(Regex("@namespace[^;]*;\\s*"), "")

    private fun utf8Len(s: String): Int {
        var n = 0
        var i = 0
        while (i < s.length) {
            val c = s[i]
            n += when {
                c.code < 0x80 -> 1
                c.code < 0x800 -> 2
                Character.isHighSurrogate(c) -> { i++; 4 }
                else -> 3
            }
            i++
        }
        return n
    }

    // ------------------------------------------------------------------ table of contents

    private fun flattenToc(toc: List<TocEntry>, fileNo: Map<String, Int>, fileStart: IntArray, textEnd: Int): List<Index.NcxEntry> {
        class Node(val e: TocEntry, val depth: Int, val parent: Node?) { val kids = ArrayList<Node>(); var index = 0 }
        val roots = ArrayList<Node>()
        fun add(list: List<TocEntry>, depth: Int, parent: Node?) {
            for (e in list) {
                if (fileNo[e.href.substringBefore('#')] == null) continue
                val n = Node(e, depth, parent)
                (parent?.kids ?: roots).add(n)
                add(e.children, depth + 1, n)
            }
        }
        add(toc, 0, null)
        // entries are numbered depth by depth (all of depth 0, then depth 1...), in reading order
        // positions are in the reassembled text, where each file's fragment sits right after its <body>
        val all = ArrayList<Node>()
        var level = roots.toList()
        while (level.isNotEmpty()) { all.addAll(level); level = level.flatMap { it.kids } }
        val pos = all.associateWith { fileStart[fileNo.getValue(it.e.href.substringBefore('#'))] }
        val byDepth = all.sortedWith(compareBy({ it.depth }, { pos.getValue(it) }))
        byDepth.forEachIndexed { i, n -> n.index = i }
        return byDepth.map { n ->
            val p = pos.getValue(n)
            // an entry runs until the next one at the same or a shallower depth
            val next = byDepth.filter { it.depth <= n.depth && pos.getValue(it) > p }.minOfOrNull { pos.getValue(it) } ?: textEnd
            Index.NcxEntry(
                index = n.index,
                label = unescapeHtml(stripTags(n.e.label)).replace("⁠", "").ifBlank { "Section" },
                offset = p, length = next - p, depth = n.depth,
                parent = n.parent?.index, firstChild = n.kids.firstOrNull()?.index, lastChild = n.kids.lastOrNull()?.index,
                fid = fileNo.getValue(n.e.href.substringBefore('#')), off = 0,
            )
        }
    }

    // ------------------------------------------------------------------ text records

    /** The compressed records, and how many bytes of text each one holds. */
    private fun textRecords(text: ByteArray): Pair<List<ByteArray>, List<Int>> {
        val out = ArrayList<ByteArray>()
        val lengths = ArrayList<Int>()
        var pos = 0
        while (pos < text.size) {
            val end = minOf(pos + RECORD_SIZE, text.size)
            // multibyte overlap: the bytes completing a UTF-8 character cut at the record's end
            var extra = 0
            if (end < text.size) {
                var k = end
                while (k < text.size && (text[k].toInt() and 0xc0) == 0x80 && extra < 3) { k++; extra++ }
            }
            val rec = ByteArrayOutputStream()
            rec.write(PalmDoc.compress(text.copyOfRange(pos, end)))
            rec.write(text, end, extra)
            rec.write(extra)
            out.add(rec.toByteArray())
            lengths.add(end - pos)
            pos = end
        }
        return out to lengths
    }

    // ------------------------------------------------------------------ record 0 and the PDB

    private fun lcid(lang: String): Int = when (lang.lowercase().substringBefore('-')) {
        "en" -> if (lang.lowercase().endsWith("gb")) 0x0809 else 0x0409
        "pt" -> if (lang.lowercase().endsWith("pt")) 0x0816 else 0x0416
        "es" -> 0x0c0a; "fr" -> 0x040c; "de" -> 0x0407; "it" -> 0x0410; "nl" -> 0x0413; "ru" -> 0x0419
        else -> 0
    }

    private fun recordZero(
        book: Book, textLength: Int, textRecords: Int, firstNonText: Int, firstResource: Int, fdst: Int, flowCount: Int,
        fcis: Int, flis: Int, ncx: Int, chunk: Int, skel: Int, guide: Int, resourceCount: Int, cover: Int?, thumb: Int?,
    ): ByteArray {
        val title = unescapeHtml(stripTags(book.title))
        val author = unescapeHtml(stripTags(book.author))
        val exth = Exth()
        if (author.isNotEmpty() && author != "Unknown") exth.str(100, author)
        exth.str(101, book.publisher.ifEmpty { APP_NAME })
        if (book.description.isNotEmpty()) exth.str(103, book.description)
        for (s in book.subjects) exth.str(105, s)
        if (book.year.isNotEmpty()) exth.str(106, book.year)
        exth.str(112, "colophon:${book.source}")
        exth.str(113, java.util.UUID.nameUUIDFromBytes("$author:$title".toByteArray()).toString())
        exth.int(125, resourceCount)
        if (cover != null) {
            exth.int(201, cover)
            exth.int(203, 0)
            exth.str(129, "kindle:embed:${base32(cover + 1, 4)}")
        }
        if (thumb != null) exth.int(202, thumb)
        exth.int(204, 202); exth.int(205, 2); exth.int(206, 9); exth.int(207, 0)
        exth.str(501, "EBOK")
        exth.str(503, title)
        exth.str(524, book.lang)
        exth.str(525, "horizontal-lr")
        val exthBytes = exth.bytes()
        val titleBytes = title.toByteArray()

        val b = ByteArrayOutputStream()
        val d = DataOutputStream(b)
        // PalmDOC header
        d.writeShort(2); d.writeShort(0); d.writeInt(textLength); d.writeShort(textRecords); d.writeShort(RECORD_SIZE)
        d.writeShort(0); d.writeShort(0)
        // MOBI header (264 bytes)
        d.write("MOBI".toByteArray()); d.writeInt(264); d.writeInt(2); d.writeInt(65001); d.writeInt(Random.nextInt() and 0x7fffffff)
        d.writeInt(8) // file version
        d.writeInt(NULL); d.writeInt(NULL) // orth, infl
        repeat(8) { d.writeInt(NULL) } // extra indices
        d.writeInt(firstNonText)
        val titleOffset = 16 + 264 + exthBytes.size
        d.writeInt(titleOffset); d.writeInt(titleBytes.size)
        d.writeInt(lcid(book.lang)); d.writeInt(0); d.writeInt(0) // language, in/out
        d.writeInt(8) // min version
        d.writeInt(firstResource)
        d.writeInt(0); d.writeInt(0); d.writeInt(0); d.writeInt(0) // huffman
        d.writeInt(0x50) // EXTH flags: EXTH present
        repeat(8) { d.writeInt(0) } // 32 unknown bytes
        d.writeInt(NULL) // unknown index
        d.writeInt(NULL); d.writeInt(0); d.writeInt(0); d.writeInt(0) // DRM
        d.writeInt(0); d.writeInt(0) // unknown
        d.writeInt(fdst); d.writeInt(flowCount)
        d.writeInt(fcis); d.writeInt(1)
        d.writeInt(flis); d.writeInt(1)
        d.writeInt(0); d.writeInt(0) // unknown
        d.writeInt(NULL); d.writeInt(0) // SRCS
        d.writeInt(NULL); d.writeInt(NULL) // unknown
        d.writeInt(0b11) // extra data flags: multibyte overlap, trailing byte sequences
        d.writeInt(ncx); d.writeInt(chunk); d.writeInt(skel); d.writeInt(NULL); d.writeInt(guide)
        d.writeInt(NULL); d.writeInt(0); d.writeInt(NULL); d.writeInt(0)
        check(b.size() == 16 + 264) { "MOBI header size ${b.size()}" }
        d.write(exthBytes)
        d.write(titleBytes)
        d.write(ByteArray(8192 + (4 - (titleBytes.size % 4)) % 4)) // room Amazon's tools expect after the title
        return b.toByteArray()
    }

    private class Exth {
        private val recs = ArrayList<Pair<Int, ByteArray>>()
        fun str(t: Int, s: String) { recs.add(t to s.toByteArray()) }
        fun int(t: Int, v: Int) { recs.add(t to java.nio.ByteBuffer.allocate(4).putInt(v).array()) }
        fun bytes(): ByteArray {
            val body = ByteArrayOutputStream()
            val d = DataOutputStream(body)
            for ((t, v) in recs) { d.writeInt(t); d.writeInt(v.size + 8); d.write(v) }
            val len = 12 + body.size()
            val pad = (4 - len % 4) % 4
            val out = ByteArrayOutputStream()
            DataOutputStream(out).apply { write("EXTH".toByteArray()); writeInt(len + pad); writeInt(recs.size); write(body.toByteArray()); write(ByteArray(pad)) }
            return out.toByteArray()
        }
    }

    private fun pdb(book: Book, records: List<ByteArray>): ByteArray {
        val name = Regex("[^A-Za-z0-9]+").replace(unescapeHtml(stripTags(book.title)), "_").trim('_').take(31).ifEmpty { "book" }
        val out = ByteArrayOutputStream()
        val d = DataOutputStream(out)
        d.write(name.toByteArray().copyOf(32))
        d.writeShort(0); d.writeShort(0)
        val now = (System.currentTimeMillis() / 1000).toInt()
        d.writeInt(now); d.writeInt(now); d.writeInt(0); d.writeInt(0); d.writeInt(0); d.writeInt(0)
        d.write("BOOKMOBI".toByteArray())
        d.writeInt(2 * records.size - 1); d.writeInt(0)
        d.writeShort(records.size)
        var offset = 78 + records.size * 8 + 2
        for ((i, r) in records.withIndex()) {
            d.writeInt(offset)
            d.writeInt(2 * i) // attributes (0) + unique id
            offset += r.size
        }
        d.writeShort(0)
        for (r in records) d.write(r)
        return out.toByteArray()
    }

    private fun bytes(hex: String) = ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
