package io.github.archydre.colophon.core.pdf

import io.github.archydre.colophon.core.epub.APP_NAME
import io.github.archydre.colophon.core.epub.Epub
import io.github.archydre.colophon.core.epub.EpubTree
import io.github.archydre.colophon.core.font.TrueType
import io.github.archydre.colophon.core.image.ImageCodec
import io.github.archydre.colophon.core.image.Png
import io.github.archydre.colophon.core.model.Book
import io.github.archydre.colophon.core.model.Section
import io.github.archydre.colophon.core.util.stripTags
import io.github.archydre.colophon.core.util.unescapeHtml
import java.text.SimpleDateFormat
import java.util.Date
import java.util.IdentityHashMap
import java.util.Locale
import java.util.TimeZone

/**
 * The typeset PDF: a 5.5 × 8.5 in book in Gentium Book Plus, justified and hyphenated
 * (Knuth–Plass), with cover, title page, contents with page numbers, chapters opening on
 * right-hand pages, running heads, folios, endnotes with links both ways, and bookmarks.
 */
object PdfBook {
    private const val PW = 396.0
    private const val PH = 612.0
    private const val TOP = 54.0
    private const val BOTTOM = 61.0
    private const val INNER = 54.0
    private const val OUTER = 47.0
    private const val TW = PW - INNER - OUTER
    private const val TH = PH - TOP - BOTTOM

    private const val SIZE = 10.5
    private const val LEAD = 14.9

    fun build(book: Book, compat: EpubTree?, codec: ImageCodec): ByteArray = Builder(book, compat, codec).build()

    // ------------------------------------------------------------------ vertical material

    private sealed class V(open val h: Double)
    private class VLine(val line: Line, val para: Int, val index: Int, val count: Int, val keepNext: Boolean = false) : V(line.leading) {
        var number: Frag? = null // table of contents: the page number, set after pagination
        var target: String? = null
    }
    private class VSpace(override val h: Double) : V(h)
    private class VImage(val key: String, val w: Double, override val h: Double) : V(h)
    private class VRule(val w: Double) : V(LEAD)
    private class VMark(val name: String) : V(0.0)
    /** Starts a page (a right-hand one if [colophon]); [head] is the running head of the pages that follow. */
    private class VBreak(val colophon: Boolean, val head: String?, val opening: Boolean = true) : V(0.0)

    private class Page(val number: Int) {
        val items = ArrayList<Pair<Double, V>>() // top y (from the content top, downwards) → item
        var head: String? = null
        var showHead = true
        var showFolio = true
        var drawing: ((StringBuilder, Builder) -> Unit)? = null // special pages (cover, title)
    }

    private class Builder(val book: Book, val compat: EpubTree?, val codec: ImageCodec) {
        val faces = Faces.gentium()
        val ts = Typesetter(faces, Hyphenator.forLanguage(book.lang))
        val title = plain(book.title)
        val author = plain(book.author).takeIf { it != "Unknown" }.orEmpty()
        var paraCounter = 0
        val body = ParaStyle(SIZE, LEAD, indent = SIZE)
        val images = LinkedHashMap<String, ByteArray>()

        fun plain(html: String) = unescapeHtml(stripTags(html)).replace("⁠", "").replace("﻿", "").trim()

        fun lines(html: String, st: ParaStyle, keepNext: Boolean = false, firstIndent: Double = st.indent): List<VLine> {
            val ls = ts.setParagraph(html, st, TW, firstIndent)
            val id = paraCounter++
            return ls.mapIndexed { i, l -> VLine(l, id, i, ls.size, keepNext) }
        }

        // -------------------------------------------------------------- contents of the flow

        fun sectionFlow(s: Section, out: MutableList<V>) {
            val head = plain(Epub.tocHtml(s))
            if (s.kind == "part") {
                out.add(VBreak(true, null))
                out.add(VMark("sec-${s.id}"))
                out.add(VSpace(TH * 0.28))
                headingLines(s, out, big = true)
                if (s.blocks.isNotEmpty()) { out.add(VSpace(LEAD * 2)); blocks(s, out) }
                for (c in s.children) sectionFlow(c, out)
                return
            }
            out.add(VBreak(true, head))
            out.add(VMark("sec-${s.id}"))
            out.add(VSpace(100.0))
            headingLines(s, out, big = false)
            out.add(VSpace(LEAD * 2))
            blocks(s, out)
            for (c in s.children) sectionFlow(c, out)
        }

        fun headingLines(s: Section, out: MutableList<V>, big: Boolean) {
            val numSize = if (big) 15.0 else 13.0
            val label = when {
                s.number.isNotEmpty() && s.label.isNotEmpty() -> "${s.label} ${s.number}"
                s.number.isNotEmpty() -> s.number
                else -> ""
            }
            val numStyle = ParaStyle(numSize, numSize * 1.5, align = Align.CENTER, upper = true, letterSpacing = 0.05, hyphenate = false)
            if (label.isNotEmpty()) out.addAll(lines(Epub.plain(label), numStyle, keepNext = true))
            val title = s.title.ifEmpty { if (label.isEmpty()) Epub.plain(s.tocLabel()) else "" }
            if (title.isNotEmpty()) {
                if (label.isNotEmpty()) out.add(VSpace(4.0))
                val st = if (label.isNotEmpty()) ParaStyle(if (big) 14.0 else 12.5, (if (big) 14.0 else 12.5) * 1.35, align = Align.CENTER, italic = true, hyphenate = false)
                else ParaStyle(numSize, numSize * 1.45, align = Align.CENTER, upper = true, letterSpacing = 0.05, hyphenate = false)
                out.addAll(lines(title, st, keepNext = true))
            }
        }

        fun blocks(s: Section, out: MutableList<V>) {
            var indentNext = false
            var prevQuote = false
            val centered = s.kind in setOf("dedication", "epigraph")
            for (b in s.blocks) {
                val quote = b.kind == "quote" || b.kind == "verse"
                if (quote != prevQuote) out.add(VSpace(LEAD * 0.4))
                prevQuote = quote
                when (b.kind) {
                    "p" -> {
                        val st = if (centered) ParaStyle(SIZE, LEAD, align = Align.CENTER, italic = s.kind == "epigraph", hyphenate = false) else body
                        out.addAll(lines(b.html, st, firstIndent = if (indentNext && !centered) SIZE else 0.0))
                        indentNext = true
                    }
                    "quote" -> {
                        out.addAll(lines(b.html, ParaStyle(10.0, 14.0, indent = 10.0, left = 15.0, right = 15.0), firstIndent = 0.0))
                        out.add(VSpace(3.0))
                        indentNext = false
                    }
                    "verse" -> {
                        val st = if (b.centered) ParaStyle(10.0, 14.0, align = Align.CENTER, hyphenate = false)
                        else ParaStyle(10.0, 14.0, align = Align.LEFT, left = 30.0, right = 10.0, hyphenate = false)
                        out.addAll(lines(b.html, st, firstIndent = 0.0))
                        out.add(VSpace(3.0))
                        indentNext = false
                    }
                    "heading" -> {
                        out.add(VSpace(LEAD))
                        out.addAll(lines(b.html, ParaStyle(SIZE, LEAD, align = Align.CENTER, italic = true, hyphenate = false), keepNext = true))
                        out.add(VSpace(LEAD * 0.5))
                        indentNext = false
                    }
                    "break" -> {
                        out.add(VSpace(LEAD * 0.4)); out.add(VRule(TW * 0.25)); out.add(VSpace(LEAD * 0.4))
                        indentNext = false
                    }
                    "figure" -> {
                        val data = book.images[b.src] ?: continue
                        val (iw, ih) = Png.size(data) ?: continue
                        val scale = minOf(TW / iw, TH * 0.6 / ih, 1.0)
                        images[b.src] = data
                        out.add(VSpace(LEAD * 0.5)); out.add(VImage(b.src, iw * scale, ih * scale)); out.add(VSpace(LEAD * 0.5))
                        indentNext = false
                    }
                }
            }
        }

        fun endnotes(out: MutableList<V>) {
            if (book.notes.isEmpty()) return
            out.add(VBreak(true, "Endnotes"))
            out.add(VMark("endnotes"))
            out.add(VSpace(100.0))
            out.addAll(lines("Endnotes", ParaStyle(13.0, 19.5, align = Align.CENTER, upper = true, letterSpacing = 0.05, hyphenate = false), keepNext = true))
            out.add(VSpace(LEAD * 2))
            val st = ParaStyle(9.0, 12.2, indent = 0.0)
            for (n in book.notes) {
                val runs = ArrayList<Run>()
                runs.add(Run("${n.id}.", bold = true, anchor = "note-${n.id}", link = "noteref-${n.id}"))
                runs.add(Run(" "))
                runs.addAll(ts.runs(n.html, st))
                runs.add(Run(" "))
                runs.add(Run(if (faces.regular.hasGlyph(0x21A9)) "↩" else "↑", link = "noteref-${n.id}"))
                val ls = ts.setRuns(runs, st, TW, 0.0)
                val id = paraCounter++
                out.addAll(ls.mapIndexed { i, l -> VLine(l, id, i, ls.size) })
                out.add(VSpace(4.0))
            }
        }

        fun contents(out: MutableList<V>) {
            out.add(VBreak(true, "Contents"))
            out.add(VMark("contents"))
            out.add(VSpace(60.0))
            out.addAll(lines("Contents", ParaStyle(13.0, 19.5, align = Align.CENTER, upper = true, letterSpacing = 0.05, hyphenate = false), keepNext = true))
            out.add(VSpace(LEAD * 1.5))
            fun entry(label: String, target: String, level: Int, bold: Boolean) {
                val st = ParaStyle(10.0, 14.5, align = Align.LEFT, left = 14.0 * level, right = 30.0, bold = bold, hyphenate = false)
                val ls = ts.setParagraph(label, st, TW, 0.0)
                val id = paraCounter++
                ls.forEachIndexed { i, l ->
                    val v = VLine(l, id, i, ls.size)
                    if (i == ls.size - 1) v.target = target
                    out.add(v)
                }
            }
            for (s in book.sections) {
                entry(Epub.tocHtml(s), "sec-${s.id}", 0, s.children.isNotEmpty())
                for (c in s.children) entry(Epub.tocHtml(c), "sec-${c.id}", 1, false)
            }
            if (book.notes.isNotEmpty()) entry("Endnotes", "endnotes", 0, false)
        }

        // -------------------------------------------------------------- pagination

        fun paginate(flow: List<V>, firstNumber: Int): List<Page> {
            val pages = ArrayList<Page>()
            var head: String? = null
            var i = 0
            var opening = false
            while (i < flow.size) {
                val v = flow[i]
                if (v is VBreak) {
                    head = v.head
                    opening = v.opening
                    val next = firstNumber + pages.size
                    if (v.colophon && next % 2 == 0) pages.add(Page(next).apply { showHead = false; showFolio = false })
                    i++
                    continue
                }
                val page = Page(firstNumber + pages.size)
                page.head = head
                page.showHead = !opening
                opening = false
                // fill
                var y = 0.0
                var j = i
                while (j < flow.size && flow[j] is VSpace && pages.isNotEmpty() && y == 0.0 && !isAfterBreak(flow, j)) j++ // no space at a page top
                val start = j
                while (j < flow.size && flow[j] !is VBreak && y + flow[j].h <= TH + 0.01) { y += flow[j].h; j++ }
                if (j < flow.size && flow[j] !is VBreak) j = adjust(flow, start, j)
                var yy = 0.0
                for (k in start until j) { page.items.add(yy to flow[k]); yy += flow[k].h }
                pages.add(page)
                i = j
            }
            return pages
        }

        /** Spaces right after a page break are wanted (chapter openings). */
        private fun isAfterBreak(flow: List<V>, j: Int): Boolean {
            var k = j - 1
            while (k >= 0 && flow[k] is VMark) k--
            return k >= 0 && flow[k] is VBreak
        }

        /** Moves the page break back for widows, orphans and headings kept with what follows. */
        private fun adjust(flow: List<V>, start: Int, end0: Int): Int {
            var end = end0
            val v = flow[end]
            if (v is VLine && v.count > 1) {
                val k = v.index
                if (v.count - k == 1 && k >= 1) end -= if (k - 1 >= 2) 1 else k // widow
                else if (k == 1) end -= 1 // orphan
            }
            while (end - 1 > start && (flow[end - 1].let { it is VSpace || it is VMark || (it is VLine && it.keepNext) })) end--
            return if (end <= start) end0.coerceAtLeast(start + 1) else end
        }

        // -------------------------------------------------------------- the document

        fun build(): ByteArray {
            val doc = PdfDoc()
            val fonts = IdentityHashMap<TrueType, PdfFont>()
            fun font(t: TrueType) = fonts.getOrPut(t) { PdfFont(t, "F${fonts.size + 1}") }

            // front pages
            val front = ArrayList<Page>()
            val cover = compat?.files?.get("images/cover.jpg") ?: book.coverImage
            if (cover != null) {
                images["__cover"] = cover
                front.add(Page(1).apply { showHead = false; showFolio = false; drawing = { sb, _ -> coverImage(sb) } })
                front.add(Page(2).apply { showHead = false; showFolio = false })
            }
            front.add(Page(front.size + 1).apply { showHead = false; showFolio = false; drawing = { sb, b -> b.titlePage(sb) } })
            front.add(Page(front.size + 1).apply { showHead = false; showFolio = false; drawing = { sb, b -> b.imprint(sb) } })

            val flow = ArrayList<V>()
            contents(flow)
            for (s in book.sections) sectionFlow(s, flow)
            endnotes(flow)
            val pages = front + paginate(flow, front.size + 1)

            // where every destination landed
            val dests = HashMap<String, Pair<Int, Double>>() // name → page index, y (PDF units)
            for ((pi, p) in pages.withIndex()) for ((y, v) in p.items) {
                val top = PH - TOP - y
                when (v) {
                    is VMark -> dests.putIfAbsent(v.name, pi to minOf(PH, top + 30))
                    is VLine -> for ((_, f) in v.line.frags) f.anchor?.let { dests.putIfAbsent(it, pi to top + 10) }
                    else -> {}
                }
            }
            // page numbers in the contents
            for (p in pages) for ((_, v) in p.items) if (v is VLine && v.target != null) {
                dests[v.target]?.let { (pi, _) -> v.number = ts.measure("${pages[pi].number}", faces.regular, 10.0) }
            }

            val pageRefs = pages.map { doc.reserve() }
            val pagesRef = doc.reserve()
            val fontsRef = doc.reserve()
            fontLookup = { font(it) }
            val drawn = ArrayList<Int>()
            val imageRefs = HashMap<String, Triple<Int, Int, Int>>() // key → ref, width, height
            fun image(key: String): Triple<Int, Int, Int>? = imageRefs[key] ?: images[key]?.let { embedImage(doc, it) }?.also { imageRefs[key] = it }

            for ((pi, p) in pages.withIndex()) {
                val sb = StringBuilder()
                val annots = ArrayList<String>()
                val usedImages = LinkedHashSet<String>()
                val left = if (p.number % 2 == 1) INNER else OUTER
                p.drawing?.invoke(sb, this)
                if (p.drawing != null && p.number == 1 && images.containsKey("__cover")) usedImages.add("__cover")
                for ((y, v) in p.items) {
                    val top = PH - TOP - y
                    when (v) {
                        is VLine -> {
                            val base = top - v.line.leading * 0.78
                            for ((x, f) in v.line.frags) {
                                drawFrag(sb, f, left + v.line.left + x, base, ::font)
                                f.link?.let { l -> dests[l]?.let { (dp, dy) -> annots.add(link(left + v.line.left + x - 1, base - 3, left + v.line.left + x + f.width + 1, base + f.size, pageRefs[dp], dy)) } }
                            }
                            v.number?.let { n ->
                                val end = left + TW
                                val textEnd = left + v.line.left + v.line.width
                                val dot = ts.measure(" .", faces.regular, 10.0)
                                val count = ((end - n.width - 4 - textEnd - 4) / dot.width).toInt()
                                if (count > 0) {
                                    val leader = ts.measure(" .".repeat(count), faces.regular, 10.0)
                                    drawFrag(sb, leader, end - n.width - 4 - leader.width, base, ::font)
                                }
                                drawFrag(sb, n, end - n.width, base, ::font)
                            }
                            v.target?.let { t -> dests[t]?.let { (dp, dy) -> annots.add(link(left, base - 3, left + TW, base + 10, pageRefs[dp], dy)) } }
                        }
                        is VRule -> sb.append("q 0.5 w ${PdfDoc.num(left + (TW - v.w) / 2)} ${PdfDoc.num(top - v.h / 2)} m ${PdfDoc.num(left + (TW + v.w) / 2)} ${PdfDoc.num(top - v.h / 2)} l S Q\n")
                        is VImage -> {
                            image(v.key)?.let {
                                usedImages.add(v.key)
                                sb.append("q ${PdfDoc.num(v.w)} 0 0 ${PdfDoc.num(v.h)} ${PdfDoc.num(left + (TW - v.w) / 2)} ${PdfDoc.num(top - v.h)} cm /${imgName(v.key)} Do Q\n")
                            }
                        }
                        else -> {}
                    }
                }
                // running head and folio
                if (p.showHead && p.head != null && p.items.isNotEmpty()) {
                    val text = if (p.number % 2 == 0) title else p.head!!
                    val st = ParaStyle(7.5, 10.0, align = Align.CENTER, upper = true, letterSpacing = 0.05, hyphenate = false)
                    ts.setParagraph(io.github.archydre.colophon.core.util.escapeHtml(text), st, TW, 0.0).firstOrNull()?.let { l ->
                        for ((x, f) in l.frags) drawFrag(sb, f, left + x, PH - 34, ::font)
                    }
                }
                if (p.showFolio && p.items.isNotEmpty()) {
                    val n = ts.measure("${p.number}", faces.regular, 9.0)
                    drawFrag(sb, n, left + (TW - n.width) / 2, 34.0, ::font)
                }
                val content = doc.stream("", sb.toString().toByteArray(Charsets.ISO_8859_1))
                drawn.add(content)
                val xo = usedImages.mapNotNull { k -> image(k)?.let { "/${imgName(k)} ${it.first} 0 R" } }.joinToString(" ")
                doc.set(pageRefs[pi], "<< /Type /Page /Parent $pagesRef 0 R /MediaBox [0 0 ${PdfDoc.num(PW)} ${PdfDoc.num(PH)}] " +
                    "/Resources << /Font $fontsRef 0 R /XObject << $xo >> >> /Contents $content 0 R" +
                    (if (annots.isNotEmpty()) " /Annots [${annots.joinToString(" ") { "${doc.add(it)} 0 R" }}]" else "") + " >>")
            }
            // fonts (now that every glyph is known)
            val fontDict = StringBuilder("<<")
            for (f in fonts.values) { val r = doc.reserve(); f.embed(doc, r); fontDict.append(" /${f.resourceName} $r 0 R") }
            fontDict.append(" >>")
            doc.set(fontsRef, fontDict.toString())

            doc.set(pagesRef, "<< /Type /Pages /Kids [${pageRefs.joinToString(" ") { "$it 0 R" }}] /Count ${pages.size} >>")
            val outlines = outline(doc, dests, pageRefs)
            val root = doc.add(
                "<< /Type /Catalog /Pages $pagesRef 0 R /Lang ${PdfDoc.text(book.lang)} /ViewerPreferences << /DisplayDocTitle true >>" +
                    (if (outlines != null) " /Outlines $outlines 0 R /PageMode /UseOutlines" else "") + " >>",
            )
            val date = SimpleDateFormat("yyyyMMddHHmmss", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date())
            val info = doc.add(
                "<< /Title ${PdfDoc.text(title)} /Author ${PdfDoc.text(author)} /Creator ${PdfDoc.text(APP_NAME)} /Producer ${PdfDoc.text(APP_NAME)} " +
                    "/CreationDate (D:${date}Z) >>",
            )
            return doc.write(root, info)
        }

        fun imgName(key: String) = "Im" + Integer.toHexString(key.hashCode())

        fun link(x0: Double, y0: Double, x1: Double, y1: Double, page: Int, y: Double) =
            "<< /Type /Annot /Subtype /Link /Rect [${PdfDoc.num(x0)} ${PdfDoc.num(y0)} ${PdfDoc.num(x1)} ${PdfDoc.num(y1)}] /Border [0 0 0] " +
                "/Dest [$page 0 R /XYZ null ${PdfDoc.num(y)} null] >>"

        private fun drawFrag(sb: StringBuilder, f: Frag, x: Double, y: Double, font: (TrueType) -> PdfFont) {
            if (f.glyphs.isEmpty()) return
            val pf = font(f.font)
            val k = f.size / f.font.unitsPerEm
            sb.append("BT /${pf.resourceName} ${PdfDoc.num(f.size)} Tf ${PdfDoc.num(f.horizontalScale)} 0 0 1 ${PdfDoc.num(x)} ${PdfDoc.num(y + f.rise)} Tm [")
            var open = false
            var ci = 0
            for ((i, g) in f.glyphs.withIndex()) {
                val cp = f.text.codePointAt(ci)
                ci += Character.charCount(cp)
                val adj: Double
                if (g >= 0) {
                    pf.use(g, String(Character.toChars(cp)))
                    if (!open) { sb.append('<'); open = true }
                    sb.append("%04X".format(g))
                    adj = f.advances[i] - f.font.advance(g) * k
                } else adj = f.advances[i]
                if (abs(adj) > 0.0005) {
                    if (open) { sb.append('>'); open = false }
                    sb.append(' ').append(PdfDoc.num(-adj * 1000 / f.size)).append(' ')
                }
            }
            if (open) sb.append('>')
            sb.append("] TJ ET\n")
        }

        private fun abs(v: Double) = kotlin.math.abs(v)

        // -------------------------------------------------------------- special pages

        fun coverImage(sb: StringBuilder) {
            val data = images["__cover"] ?: return
            val (iw, ih) = Png.size(data) ?: return
            val s = maxOf(PW / iw, PH / ih)
            val w = iw * s; val h = ih * s
            sb.append("q ${PdfDoc.num(w)} 0 0 ${PdfDoc.num(h)} ${PdfDoc.num((PW - w) / 2)} ${PdfDoc.num((PH - h) / 2)} cm /${imgName("__cover")} Do Q\n")
        }

        fun titlePage(sb: StringBuilder) {
            val spartan = TrueType.TITLE
            var size = 26.0
            var ls: List<Line>
            val esc = io.github.archydre.colophon.core.util.escapeHtml(title)
            while (true) {
                val st = ParaStyle(size, size * 1.15, align = Align.CENTER, upper = true, letterSpacing = 0.04, hyphenate = false, font = spartan)
                ls = ts.setParagraph(esc, st, TW, 0.0)
                if (ls.size <= 4 && ls.all { it.width <= TW } || size < 12) break
                size -= 2
            }
            var y = PH * 0.66 + ls.size * size * 1.15 / 2
            for (l in ls) { y -= l.leading; for ((x, f) in l.frags) pending.add(Triple(f, (PW - TW) / 2 + x, y)) }
            if (book.subtitle.isNotEmpty()) {
                y -= 14
                for (l in ts.setParagraph(book.subtitle, ParaStyle(12.0, 16.0, align = Align.CENTER, italic = true, hyphenate = false), TW, 0.0)) {
                    y -= l.leading; for ((x, f) in l.frags) pending.add(Triple(f, (PW - TW) / 2 + x, y))
                }
            }
            if (author.isNotEmpty()) {
                y = PH * 0.42
                for (l in ts.setParagraph(io.github.archydre.colophon.core.util.escapeHtml(author), ParaStyle(13.0, 17.0, align = Align.CENTER, upper = true, letterSpacing = 0.05, hyphenate = false, font = spartan), TW, 0.0)) {
                    y -= l.leading; for ((x, f) in l.frags) pending.add(Triple(f, (PW - TW) / 2 + x, y))
                }
            }
            flushPending(sb)
        }

        fun imprint(sb: StringBuilder) {
            val st = ParaStyle(8.0, 11.0, align = Align.LEFT, hyphenate = false)
            val paras = listOfNotNull(
                "<i>${io.github.archydre.colophon.core.util.escapeHtml(title)}</i>" + (if (author.isNotEmpty()) " by ${io.github.archydre.colophon.core.util.escapeHtml(author)}" else "") +
                    (if (book.firstPublication.isEmpty() && book.year.isNotEmpty()) " was first published in ${book.year}." else "."),
                book.firstPublication.takeIf { it.isNotEmpty() }?.let { io.github.archydre.colophon.core.util.escapeHtml(it) },
                Epub.rightsHtml(book),
                "This edition was produced with $APP_NAME" + (if (book.source.isNotEmpty()) " from <i>${io.github.archydre.colophon.core.util.escapeHtml(book.source)}</i>" else "") +
                    ". It is set in Gentium Book Plus.",
            )
            val all = paras.map { ts.setParagraph(it, st, TW, 0.0) }
            var y = BOTTOM + all.sumOf { ls -> ls.sumOf { it.leading } + 6 }
            for (ls in all) {
                for (l in ls) { y -= l.leading; for ((x, f) in l.frags) pending.add(Triple(f, OUTER + x, y)) }
                y -= 6
            }
            flushPending(sb)
        }

        /** Special pages queue their text here; it's drawn with the same font registry as the rest. */
        val pending = ArrayList<Triple<Frag, Double, Double>>()
        var fontLookup: ((TrueType) -> PdfFont)? = null

        private fun flushPending(sb: StringBuilder) {
            val lookup = fontLookup ?: return
            for ((f, x, y) in pending) drawFrag(sb, f, x, y, lookup)
            pending.clear()
        }

        // -------------------------------------------------------------- images and outline

        fun embedImage(doc: PdfDoc, data: ByteArray): Triple<Int, Int, Int>? {
            val jpeg = jpegInfo(data)
            if (jpeg != null && jpeg.third in setOf(1, 3)) {
                val cs = if (jpeg.third == 1) "/DeviceGray" else "/DeviceRGB"
                val ref = doc.stream("/Type /XObject /Subtype /Image /Width ${jpeg.first} /Height ${jpeg.second} /ColorSpace $cs /BitsPerComponent 8 /Filter /DCTDecode", data, compress = false)
                return Triple(ref, jpeg.first, jpeg.second)
            }
            val r = codec.decode(data) ?: return null
            val rgb = ByteArray(r.width * r.height * 3)
            val alpha = ByteArray(r.width * r.height)
            var hasAlpha = false
            for ((i, p) in r.pixels.withIndex()) {
                rgb[i * 3] = (p shr 16).toByte(); rgb[i * 3 + 1] = (p shr 8).toByte(); rgb[i * 3 + 2] = p.toByte()
                val a = (p ushr 24)
                alpha[i] = a.toByte()
                if (a != 255) hasAlpha = true
            }
            val smask = if (hasAlpha) doc.stream("/Type /XObject /Subtype /Image /Width ${r.width} /Height ${r.height} /ColorSpace /DeviceGray /BitsPerComponent 8", alpha) else null
            val ref = doc.stream(
                "/Type /XObject /Subtype /Image /Width ${r.width} /Height ${r.height} /ColorSpace /DeviceRGB /BitsPerComponent 8" +
                    (if (smask != null) " /SMask $smask 0 R" else ""), rgb,
            )
            return Triple(ref, r.width, r.height)
        }

        /** (width, height, components) of a baseline or progressive JPEG. */
        private fun jpegInfo(d: ByteArray): Triple<Int, Int, Int>? {
            if (d.size < 4 || d[0] != 0xff.toByte() || d[1] != 0xd8.toByte()) return null
            var i = 2
            while (i + 9 < d.size) {
                if (d[i] != 0xff.toByte()) { i++; continue }
                val m = d[i + 1].toInt() and 0xff
                if (m == 0xd8 || m in 0xd0..0xd7 || m == 0x01) { i += 2; continue }
                val len = ((d[i + 2].toInt() and 0xff) shl 8) or (d[i + 3].toInt() and 0xff)
                if (m in 0xc0..0xcf && m != 0xc4 && m != 0xc8 && m != 0xcc) {
                    val h = ((d[i + 5].toInt() and 0xff) shl 8) or (d[i + 6].toInt() and 0xff)
                    val w = ((d[i + 7].toInt() and 0xff) shl 8) or (d[i + 8].toInt() and 0xff)
                    return Triple(w, h, d[i + 9].toInt() and 0xff)
                }
                i += 2 + len
            }
            return null
        }

        fun outline(doc: PdfDoc, dests: Map<String, Pair<Int, Double>>, pageRefs: List<Int>): Int? {
            class Entry(val title: String, val dest: String, val kids: List<Entry>)
            val entries = ArrayList<Entry>()
            entries.add(Entry("Contents", "contents", emptyList()))
            for (s in book.sections) entries.add(Entry(plain(Epub.tocHtml(s)), "sec-${s.id}", s.children.map { Entry(plain(Epub.tocHtml(it)), "sec-${it.id}", emptyList()) }))
            if (book.notes.isNotEmpty()) entries.add(Entry("Endnotes", "endnotes", emptyList()))
            val root = doc.reserve()
            fun write(list: List<Entry>, parent: Int): Pair<Int, Int>? {
                val usable = list.filter { dests.containsKey(it.dest) }
                if (usable.isEmpty()) return null
                val refs = usable.map { doc.reserve() }
                for ((i, e) in usable.withIndex()) {
                    val (pi, y) = dests.getValue(e.dest)
                    val kids = write(e.kids, refs[i])
                    val sb = StringBuilder("<< /Title ${PdfDoc.text(e.title)} /Parent $parent 0 R /Dest [${pageRefs[pi]} 0 R /XYZ null ${PdfDoc.num(y)} null]")
                    if (i > 0) sb.append(" /Prev ${refs[i - 1]} 0 R")
                    if (i + 1 < refs.size) sb.append(" /Next ${refs[i + 1]} 0 R")
                    if (kids != null) sb.append(" /First ${kids.first} 0 R /Last ${kids.second} 0 R /Count -${e.kids.count { dests.containsKey(it.dest) }}")
                    doc.set(refs[i], "$sb >>")
                }
                return refs.first() to refs.last()
            }
            val top = write(entries, root) ?: return null
            doc.set(root, "<< /Type /Outlines /First ${top.first} 0 R /Last ${top.second} 0 R /Count ${entries.size} >>")
            return root
        }
    }
}
