package io.github.archydre.colophon.core.layout

import io.github.archydre.colophon.core.util.escapeHtml
import io.github.archydre.colophon.core.util.isBlankPy
import io.github.archydre.colophon.core.util.median
import io.github.archydre.colophon.core.util.pyLstrip
import io.github.archydre.colophon.core.util.pyRound
import io.github.archydre.colophon.core.util.pyRstrip
import io.github.archydre.colophon.core.util.pyStrip
import io.github.archydre.colophon.core.util.rx
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Private-use markers for footnote references set in superscript. */
const val SUP_OPEN = ""
const val SUP_CLOSE = ""

/** One positioned glyph (or short run) as the PDF library reports it. Origin top-left, y grows down. */
data class Glyph(
    val text: String,
    val x: Double,
    val baseline: Double,
    val width: Double,
    val size: Double,
    val font: String,
    val bold: Boolean,
    val italic: Boolean,
    /** Ascent/descent as positive fractions of [size]. */
    val ascent: Double = 0.8,
    val descent: Double = 0.2,
    /** Width of a space in this font at this size, used to detect word gaps. */
    val spaceWidth: Double = size * 0.25,
    val rotated: Boolean = false,
)

data class PageImage(
    val x0: Double, val y0: Double, val x1: Double, val y1: Double,
    /** Identity of the underlying image object, to store each image only once. */
    val key: Any,
    /** Encoded bytes and extension ("jpg" or "png"), or null if it can't be decoded. */
    val load: () -> Pair<ByteArray, String>?,
)

data class PageContent(val width: Double, val height: Double, val glyphs: List<Glyph>, val images: List<PageImage>)

data class OutlineEntry(val level: Int, val title: String, val page: Int)

/** What a PDF library must provide. Implemented with PDFBox on desktop and PdfBox-Android on phones. */
interface PdfSource : AutoCloseable {
    val pageCount: Int
    fun page(index: Int): PageContent
    val outline: List<OutlineEntry>
    val metadata: Map<String, String>
    /** PNG of the first page, for "use the first page as cover background". */
    fun firstPagePng(): ByteArray?
}

data class Line(
    val page: Int,
    val x0: Double,
    val y0: Double,
    val x1: Double,
    val y1: Double,
    val size: Double,
    val bold: Boolean,
    val italic: Boolean,
    val html: String,
    val text: String,
    val block: Int,
    val pageW: Double,
    val pageH: Double,
    val isImage: Boolean = false,
    val imageName: String = "",
)

class Extracted(
    val lines: List<Line>,
    val images: MutableMap<String, ByteArray>,
    val outline: List<OutlineEntry>,
    val metadata: Map<String, String>,
    val pageCount: Int,
    val firstPagePng: ByteArray?,
    val warnings: MutableList<String>,
)

private val BAD_CHARS = Regex("[\\x00-\\x08\\x0b\\x0c\\x0e-\\x1f\\x7f\\ue000-\\uf8ff\\ufffe\\uffff]")
private val NOTE_SUP = rx("\\s*[\\d*†‡§¶]{1,3}\\s*")
private val LIGATURES = mapOf(
    "ﬀ" to "ff", "ﬁ" to "fi", "ﬂ" to "fl", "ﬃ" to "ffi", "ﬄ" to "ffl", "ﬅ" to "st", "ﬆ" to "st",
)

private class Span(val text: String, val size: Double, val baseline: Double, val bold: Boolean, val italic: Boolean, val font: String)

/** A raw line as grouped from glyphs: spans plus its box. */
private class RawLine(val spans: List<Span>, val x0: Double, val y0: Double, val x1: Double, val y1: Double, val block: Int)

object Extract {

    fun extract(src: PdfSource): Extracted {
        val lines = ArrayList<Line>()
        val images = LinkedHashMap<String, ByteArray>()
        val warnings = mutableListOf<String>()
        val seen = HashMap<Any, String>()
        var pagesWithoutText = 0

        for (pno in 0 until src.pageCount) {
            val page = src.page(pno)
            val pw = page.width
            val ph = page.height
            var pageLines = ArrayList<Line>()
            for (rl in groupLines(page.glyphs)) {
                val spans = rl.spans.filter { it.text.isNotEmpty() }
                if (spans.isEmpty() || spans.joinToString("") { it.text }.isBlankPy()) continue
                val sizes = spans.flatMap { s -> List(s.text.pyStrip().length) { s.size } }
                val size = if (sizes.isNotEmpty()) median(sizes) else spans[0].size
                val (h, plain, bold, italic) = lineHtml(spans, spans.maxOf { it.size })
                if (plain.isBlankPy() && SUP_OPEN !in h) continue
                pageLines.add(Line(pno, rl.x0, rl.y0, rl.x1, rl.y1, pyRound(size, 2), bold, italic, h, plain, rl.block, pw, ph))
            }
            pageLines = ArrayList(mergeSameBaseline(pageLines))
            if (pageLines.isEmpty()) pagesWithoutText++

            // relevant images only (skip icons, rules and tiny backgrounds)
            val imgLines = ArrayList<Line>()
            val drawnOnPage = HashSet<Any>()
            for (img in page.images) {
                if (!drawnOnPage.add(img.key)) continue // like PyMuPDF: first placement per page only
                if (img.x1 - img.x0 < pw * 0.15 || img.y1 - img.y0 < 60) continue
                val name = seen[img.key] ?: run {
                    val got = img.load() ?: return@run null
                    val n = "illustration-${seen.size + 1}.${got.second}"
                    seen[img.key] = n
                    images[n] = got.first
                    n
                } ?: continue
                imgLines.add(Line(pno, img.x0, img.y0, img.x1, img.y1, 0.0, false, false, "", "", -1, pw, ph, isImage = true, imageName = name))
            }
            // interleave images by vertical position, keeping the text order
            for (il in imgLines) {
                val idx = pageLines.indexOfFirst { it.y0 > il.y0 + 1 }.let { if (it < 0) pageLines.size else it }
                pageLines.add(idx, il)
            }
            lines.addAll(pageLines)
        }

        if (pagesWithoutText > max(2.0, src.pageCount * 0.5)) {
            warnings.add(
                "$pagesWithoutText of ${src.pageCount} pages have no text: the PDF looks scanned. " +
                    "Run OCR on it first (e.g. `ocrmypdf input.pdf output.pdf`).",
            )
        }
        return Extracted(
            lines, images,
            src.outline.map { OutlineEntry(it.level, it.title.pyStrip(), it.page) },
            src.metadata.mapValues { it.value.pyStrip() },
            src.pageCount, src.firstPagePng(), warnings,
        )
    }

    /** Glyphs (in content-stream order) to lines and spans, roughly what MuPDF's "dict" output gives. */
    private fun groupLines(glyphs: List<Glyph>): List<RawLine> {
        val out = ArrayList<RawLine>()
        var cur = ArrayList<Glyph>()
        var block = 0
        var prevLine: RawLine? = null

        fun flush() {
            if (cur.isEmpty()) return
            val rl = buildLine(cur, block)
            prevLine?.let { p ->
                val lineH = max(p.y1 - p.y0, 1.0)
                // new block when there's a big vertical jump or the text goes back up (new column)
                if (rl.y0 - p.y1 > lineH * 1.2 || rl.y1 < p.y0 - 1) block++
            }
            val fixed = if (rl.block != block) RawLine(rl.spans, rl.x0, rl.y0, rl.x1, rl.y1, block) else rl
            out.add(fixed)
            prevLine = fixed
            cur = ArrayList()
        }

        for (g0 in glyphs) {
            if (g0.rotated) continue // rotated text: watermarks, spines
            val g = LIGATURES[g0.text]?.let { g0.copy(text = it) } ?: g0
            if (cur.isNotEmpty()) {
                val last = cur.last()
                val ref = cur.maxBy { it.size }
                val refBase = cur.first { it.size == ref.size }.baseline
                val big = max(ref.size, g.size)
                val dy = g.baseline - refBase
                val smaller = g.size < ref.size * 0.85 || last.size < ref.size * 0.85
                // superscripts and subscripts stay on the line; anything else on another baseline breaks it
                val sameLine = abs(dy) < big * 0.35 || (smaller && dy < 0 && dy > -big * 0.7) ||
                    (g.size > last.size * 1.15 && abs(dy) < big * 0.6)
                val gap = g.x - (last.x + last.width)
                val backwards = gap < -max(big, 2.0)
                val column = gap > big * 6
                if (!sameLine || backwards || column) flush()
            }
            cur.add(g)
        }
        flush()
        return out
    }

    private fun buildLine(gs: List<Glyph>, block: Int): RawLine {
        val spans = ArrayList<Span>()
        val sb = StringBuilder()
        var spanStart: Glyph? = null
        var avgW = 0.0
        var n = 0
        fun close() {
            val s0 = spanStart ?: return
            spans.add(Span(sb.toString(), s0.size, s0.baseline, s0.bold, s0.italic, s0.font))
            sb.setLength(0)
            spanStart = null
        }
        var prev: Glyph? = null
        for (g in gs) {
            val p = prev
            var space = false
            if (p != null && !p.text.endsWith(" ") && !g.text.startsWith(" ")) {
                val gap = g.x - (p.x + p.width)
                val charW = if (n > 0) avgW / n else g.size * 0.5
                if (gap > min(p.spaceWidth * 0.5, charW * 0.3).coerceAtLeast(g.size * 0.08)) space = true
            }
            val sameStyle = spanStart?.let { it.font == g.font && abs(it.size - g.size) < 0.05 && abs(it.baseline - g.baseline) < g.size * 0.15 } ?: false
            if (!sameStyle) {
                if (space && sb.isNotEmpty()) sb.append(' ') // word gap goes at the end of the previous span
                close()
                spanStart = g
            } else if (space) sb.append(' ')
            sb.append(g.text)
            if (g.text.isNotBlank()) { avgW += g.width / max(g.text.length, 1); n++ }
            prev = g
        }
        close()
        val x0 = gs.minOf { it.x }
        val x1 = gs.maxOf { it.x + it.width }
        val y0 = gs.minOf { it.baseline - it.ascent * it.size }
        val y1 = gs.maxOf { it.baseline + it.descent * it.size }
        return RawLine(spans, x0, y0, x1, y1, block)
    }

    private data class LineHtml(val html: String, val plain: String, val bold: Boolean, val italic: Boolean)

    private data class Run(val text: String, val bold: Boolean, val italic: Boolean, val sup: Boolean)

    /** Spans of one line to inline HTML, merging spans of the same style. */
    private fun lineHtml(spans: List<Span>, lineSize: Double): LineHtml {
        val runs = ArrayList<Run>()
        val baseline = spans.maxOf { it.baseline }
        for (s in spans) {
            val t = BAD_CHARS.replace(s.text, "")
            if (t.isEmpty()) continue
            val bold = s.bold
            val italic = s.italic
            val sup = s.size < 0.8 * lineSize && t.pyStrip().length in 1..3 && s.baseline < baseline - 0.2 * lineSize
            if (runs.isNotEmpty() && runs.last().let { it.bold == bold && it.italic == italic && it.sup == sup }) {
                runs[runs.size - 1] = runs.last().copy(text = runs.last().text + t)
            } else runs.add(Run(t, bold, italic, sup))
        }
        val out = StringBuilder()
        val plain = StringBuilder()
        val visible = runs.filter { !it.text.isBlankPy() && !it.sup }
        val allBold = visible.isNotEmpty() && visible.all { it.bold }
        val allItalic = visible.isNotEmpty() && visible.all { it.italic }
        for (r in runs) {
            if (r.sup && NOTE_SUP.matches(r.text)) {
                out.append(SUP_OPEN).append(r.text.pyStrip()).append(SUP_CLOSE)
                continue
            }
            plain.append(r.text)
            var esc = escapeHtml(r.text)
            // styles that cover the whole line become line attributes, not tags (so a whole italic
            // paragraph doesn't become <i> broken line by line)
            if (r.italic && !allItalic && !r.text.isBlankPy()) esc = wrapKeepingSpaces(esc, "i")
            if (r.bold && !allBold && !r.text.isBlankPy()) esc = wrapKeepingSpaces(esc, "b")
            out.append(esc)
        }
        var h = out.toString()
        h = R_I_JOIN.replace(h) { it.groupValues[1] }
        h = R_B_JOIN.replace(h) { it.groupValues[1] }
        return LineHtml(h, plain.toString(), allBold, allItalic)
    }

    private val R_I_JOIN = rx("</i>(\\s*)<i>")
    private val R_B_JOIN = rx("</b>(\\s*)<b>")

    private fun wrapKeepingSpaces(esc: String, tag: String): String {
        val lead = esc.substring(0, esc.length - esc.pyLstrip().length)
        val trail = esc.substring(esc.pyRstrip().length)
        return "$lead<$tag>${esc.pyStrip()}</$tag>$trail"
    }

    private fun wrapStyle(l: Line, tag: String, on: Boolean): String =
        if (on) "<$tag>${l.html.pyStrip()}</$tag>" else l.html.pyStrip()

    /**
     * Some PDFs store one justified line as several pieces (sometimes one word each) on the same
     * height. Joins consecutive pieces on the same baseline into one Line.
     */
    fun mergeSameBaseline(lines: List<Line>): List<Line> {
        val out = ArrayList<Line>()
        for (l in lines) {
            if (out.isNotEmpty() && !out.last().isImage) {
                val a = out.last()
                val size = max(a.size, l.size)
                val gap = l.x0 - a.x1
                val sameBase = abs(a.y1 - l.y1) < size * 0.35 && abs(a.y0 - l.y0) < size * 0.6
                // same PDF block: join even across huge justification gaps; different blocks only when close
                if (sameBase && -1 <= gap && (a.block == l.block || gap < size * 1.2)) {
                    val nA = a.text.pyStrip().length
                    val nL = l.text.pyStrip().length
                    var ha = a.html
                    var hl = l.html
                    if (a.italic != l.italic) {
                        ha = wrapStyle(a, "i", a.italic); hl = wrapStyle(l, "i", l.italic)
                    }
                    if (a.bold != l.bold) {
                        ha = if (a.bold) "<b>${ha.pyStrip()}</b>" else ha
                        hl = if (l.bold) "<b>${hl.pyStrip()}</b>" else hl
                    }
                    val sep = if (a.text.endsWith(" ") || l.text.startsWith(" ")) "" else " "
                    out[out.size - 1] = Line(
                        a.page, a.x0, min(a.y0, l.y0), max(a.x1, l.x1), max(a.y1, l.y1),
                        pyRound((a.size * nA + l.size * nL) / max(nA + nL, 1), 2),
                        a.bold && l.bold, a.italic && l.italic,
                        if (sep.isNotEmpty()) ha.pyRstrip() + sep + hl.pyLstrip() else ha + hl,
                        a.text + sep + l.text, a.block, a.pageW, a.pageH,
                    )
                    continue
                }
            }
            out.add(l)
        }
        return out
    }
}
