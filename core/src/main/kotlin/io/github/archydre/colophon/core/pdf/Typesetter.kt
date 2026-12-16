package io.github.archydre.colophon.core.pdf

import io.github.archydre.colophon.core.font.TrueType
import io.github.archydre.colophon.core.structure.NOTEREF_CLOSE
import io.github.archydre.colophon.core.structure.NOTEREF_OPEN
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import kotlin.math.abs

/** The four faces of the body font. */
class Faces(val regular: TrueType, val italic: TrueType, val bold: TrueType, val boldItalic: TrueType) {
    fun of(italic: Boolean, bold: Boolean) = when {
        bold && italic -> boldItalic
        bold -> this.bold
        italic -> this.italic
        else -> regular
    }

    companion object {
        fun gentium() = Faces(
            TrueType.bundled("GentiumBookPlus-Regular"), TrueType.bundled("GentiumBookPlus-Italic"),
            TrueType.bundled("GentiumBookPlus-Bold"), TrueType.bundled("GentiumBookPlus-BoldItalic"),
        )
    }
}

/** A styled piece of inline text. */
class Run(
    val text: String, val italic: Boolean = false, val bold: Boolean = false, val sup: Boolean = false,
    val link: String? = null, val anchor: String? = null, val font: TrueType? = null,
)

/** Measured text in one font and size: glyphs and where each one goes. */
class Frag(
    val text: String, val font: TrueType, val size: Double, val rise: Double,
    val glyphs: IntArray, val advances: DoubleArray, val link: String?, val anchor: String?,
    val horizontalScale: Double = 1.0,
) {
    val width: Double = advances.sum() * horizontalScale

    fun scaledHorizontally(scale: Double): Frag =
        Frag(text, font, size, rise, glyphs, advances, link, anchor, scale * horizontalScale)
}

enum class Align { JUSTIFY, LEFT, CENTER, RIGHT }

class ParaStyle(
    val size: Double = 10.5,
    val leading: Double = 14.9,
    val indent: Double = 0.0,
    val align: Align = Align.JUSTIFY,
    val left: Double = 0.0,
    val right: Double = 0.0,
    val italic: Boolean = false,
    val bold: Boolean = false,
    val upper: Boolean = false,
    val letterSpacing: Double = 0.0, // in em
    val hyphenate: Boolean = true,
    val font: TrueType? = null, // instead of the body faces
)

/** A set line: fragments at x offsets (from the line's left edge). */
class Line(val frags: List<Pair<Double, Frag>>, val width: Double, val leading: Double, val left: Double) {
    val anchors get() = frags.mapNotNull { it.second.anchor }
}

class Typesetter(private val faces: Faces, private val hyphenator: Hyphenator?) {

    // ------------------------------------------------------------------ inline HTML → runs

    fun runs(html: String, base: ParaStyle): List<Run> {
        val out = ArrayList<Run>()
        val body = Jsoup.parseBodyFragment(html).body()
        fun walk(n: Node, italic: Boolean, bold: Boolean, sup: Boolean) {
            when (n) {
                is TextNode -> addText(n.wholeText, italic, bold, sup, out, base)
                is Element -> {
                    val tag = n.tagName().lowercase()
                    if (tag == "br") { out.add(Run("\n")); return }
                    val it = when (tag) { "i", "em", "cite", "dfn", "var" -> !italic; else -> italic }
                    val b = bold || tag == "b" || tag == "strong"
                    val s = sup || tag == "sup"
                    for (c in n.childNodes()) walk(c, it, b, s)
                }
            }
        }
        for (c in body.childNodes()) walk(c, base.italic, base.bold, false)
        return out
    }

    private val noteRx = Regex("$NOTEREF_OPEN(\\d+)$NOTEREF_CLOSE")

    private fun addText(text: String, italic: Boolean, bold: Boolean, sup: Boolean, out: MutableList<Run>, base: ParaStyle) {
        var last = 0
        for (m in noteRx.findAll(text)) {
            if (m.range.first > last) out.add(Run(clean(text.substring(last, m.range.first), base), italic, bold, sup, font = base.font))
            val n = m.groupValues[1]
            out.add(Run(n, false, false, true, link = "note-$n", anchor = "noteref-$n"))
            last = m.range.last + 1
        }
        if (last < text.length) out.add(Run(clean(text.substring(last), base), italic, bold, sup, font = base.font))
    }

    private fun clean(s: String, base: ParaStyle): String {
        val t = s.replace("\u2060", "").replace("\uFEFF", "").replace("\u00AD", "").replace(Regex("[\\t\\r\\n]+"), " ")
        return if (base.upper) t.uppercase() else t
    }

    // ------------------------------------------------------------------ measuring

    fun measure(text: String, font: TrueType, size: Double, rise: Double = 0.0, letterSpacing: Double = 0.0, link: String? = null, anchor: String? = null): Frag {
        val gl = ArrayList<Int>()
        val adv = ArrayList<Double>()
        val k = size / font.unitsPerEm
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            if (!font.hasGlyph(cp) && Character.isSpaceChar(cp)) {
                // spaces the font lacks: just move along
                gl.add(-1)
                adv.add(size * when (cp) { 0x200A -> 0.08; 0x2009, 0x202F -> 0.17; 0x2002 -> 0.5; 0x2003 -> 1.0; else -> font.advance(font.glyph(' '.code)) / font.unitsPerEm.toDouble() })
                continue
            }
            val g = font.glyph(cp)
            if (gl.isNotEmpty() && gl.last() >= 0) adv[adv.size - 1] += font.kerning(gl.last(), g) * k
            gl.add(g)
            adv.add(font.advance(g) * k + letterSpacing * size)
        }
        return Frag(text, font, size, rise, gl.toIntArray(), adv.toDoubleArray(), link, anchor)
    }

    private fun fontFor(r: Run, st: ParaStyle) = r.font ?: st.font ?: faces.of(r.italic, r.bold || st.bold)

    private fun frag(text: String, r: Run, st: ParaStyle): Frag {
        val size = if (r.sup) st.size * 0.62 else st.size
        val rise = if (r.sup) st.size * 0.36 else 0.0
        return measure(text, fontFor(r, st), size, rise, st.letterSpacing, r.link, r.anchor)
    }

    // ------------------------------------------------------------------ items (Knuth & Plass)

    private sealed class Item(val width: Double)
    private class Box(val frags: List<Frag>) : Item(frags.sumOf { it.width })
    private class Glue(val space: Frag?, val stretch: Double, val shrink: Double) : Item(space?.width ?: 0.0)
    private class Penalty(w: Double, val penalty: Double, val flagged: Boolean, val hyphen: Frag?) : Item(w)

    private val INF = 10000.0
    private val maxStretch = 2.0

    private fun items(runs: List<Run>, st: ParaStyle, firstIndent: Double): List<Item> {
        val items = ArrayList<Item>()
        if (firstIndent > 0) items.add(Box(listOf(Frag("", faces.regular, st.size, 0.0, IntArray(0), doubleArrayOf(firstIndent), null, null))))
        val word = ArrayList<Pair<String, Run>>() // pieces of the current word
        val justify = st.align == Align.JUSTIFY
        val hyph = if (st.hyphenate && justify) hyphenator else null

        fun flushWord() {
            if (word.isEmpty()) return
            // segments of each piece, split at allowed breaks: hyphenation points and after dashes
            val boxes = ArrayList<Frag>()
            for ((idx, piece) in word.withIndex()) {
                val (text, run) = piece
                val cuts = sortedMapOf<Int, Boolean>() // position → needs a hyphen
                if (hyph != null && !run.sup) {
                    for (m in LETTERS.findAll(text)) {
                        val before = m.range.first == 0 && idx > 0 && word[idx - 1].first.lastOrNull()?.isLetter() == true
                        val after = m.range.last == text.length - 1 && idx + 1 < word.size && word[idx + 1].first.firstOrNull()?.isLetter() == true
                        if (before || after || m.value.length < 5) continue
                        for (p in hyph.points(m.value)) cuts[m.range.first + p] = true
                    }
                }
                for (m in DASH_BREAK.findAll(text)) if (m.range.last + 1 < text.length) cuts[m.range.last + 1] = false
                var last = 0
                for ((pos, hyphen) in cuts) {
                    if (pos <= last || pos >= text.length) continue
                    boxes.add(frag(text.substring(last, pos), run, st))
                    items.add(Box(boxes.toList())); boxes.clear()
                    val h = if (hyphen) frag("-", run, st) else null
                    items.add(Penalty(h?.width ?: 0.0, if (hyphen) 50.0 else 30.0, hyphen, h))
                    last = pos
                }
                boxes.add(frag(text.substring(last), run, st))
            }
            items.add(Box(boxes.toList()))
            word.clear()
        }

        for (r in runs) {
            if (r.text == "\n") {
                flushWord()
                if (items.lastOrNull() is Glue) items.removeAt(items.lastIndex)
                if (justify) items.add(Glue(null, INF, 0.0))
                items.add(Penalty(0.0, -INF, false, null))
                continue
            }
            var start = 0
            for ((i, ch) in r.text.withIndex()) {
                if (ch == ' ') {
                    if (i > start) word.add(r.text.substring(start, i) to r)
                    flushWord()
                    if (items.lastOrNull() is Box) {
                        val font = fontFor(r, st).takeIf { it.hasGlyph(' '.code) } ?: faces.regular
                        val space = measure(" ", font, st.size, letterSpacing = st.letterSpacing)
                        items.add(if (justify) Glue(space, space.width * 0.5, space.width * 0.33) else Glue(space, 0.0, 0.0))
                    }
                    start = i + 1
                }
            }
            if (start < r.text.length) word.add(r.text.substring(start) to r)
        }
        flushWord()
        while (items.isNotEmpty() && items.last() is Glue) items.removeAt(items.size - 1)
        items.add(Glue(null, INF, 0.0))
        items.add(Penalty(0.0, -INF, false, null))
        return items
    }

    // ------------------------------------------------------------------ breaking

    private class KpNode(val pos: Int, val line: Int, val fitness: Int, val w: Double, val st: Double, val sh: Double, val demerits: Double, val prev: KpNode?)

    /** Breaks [html] into lines of [width] (minus the style's margins). */
    fun setParagraph(html: String, st: ParaStyle, width: Double, firstIndent: Double = st.indent): List<Line> =
        setRuns(runs(html, st), st, width, firstIndent)

    fun setRuns(runs: List<Run>, st: ParaStyle, width: Double, firstIndent: Double = st.indent): List<Line> {
        val items = items(runs, st, firstIndent)
        if (items.none { it is Box }) return emptyList()
        val w = width - st.left - st.right
        val breaks = if (st.align == Align.JUSTIFY) knuthPlass(items, w, maxStretch) ?: greedy(items, w)
        else greedy(items, w)
        return assemble(items, breaks, w, st)
    }

    private fun knuthPlass(items: List<Item>, width: Double, tolerance: Double): List<Int>? {
        val n = items.size
        val sw = DoubleArray(n + 1); val sst = DoubleArray(n + 1); val ssh = DoubleArray(n + 1)
        for (i in 0 until n) {
            val it = items[i]
            sw[i + 1] = sw[i] + (if (it is Penalty) 0.0 else it.width)
            sst[i + 1] = sst[i] + ((it as? Glue)?.stretch ?: 0.0)
            ssh[i + 1] = ssh[i] + ((it as? Glue)?.shrink ?: 0.0)
        }
        var active = arrayListOf(KpNode(0, 0, 1, 0.0, 0.0, 0.0, 0.0, null))
        for (b in 0 until n) {
            val item = items[b]
            val isBreak = when (item) {
                is Glue -> b > 0 && items[b - 1] is Box
                is Penalty -> item.penalty < INF
                is Box -> false
            }
            if (!isBreak) continue
            val pen = (item as? Penalty)?.penalty ?: 0.0
            val flagged = (item as? Penalty)?.flagged ?: false
            val best = arrayOfNulls<KpNode>(4)
            val next = ArrayList<KpNode>()
            for (a in active) {
                var len = sw[b] - a.w
                if (item is Penalty) len += item.width
                val r = when {
                    len < width -> { val s = sst[b] - a.st; if (s > 0) (width - len) / s else INF }
                    len > width -> { val s = ssh[b] - a.sh; if (s > 0) (width - len) / s else -INF }
                    else -> 0.0
                }
                if (r >= -1 && r <= tolerance) {
                    val bad = 100 * abs(r) * abs(r) * abs(r)
                    var d = when {
                        pen >= 0 -> (10 + bad + pen).let { it * it }
                        pen > -INF -> (10 + bad).let { it * it } - pen * pen
                        else -> (10 + bad).let { it * it }
                    }
                    val prevFlagged = a.prev != null && (items.getOrNull(a.pos) as? Penalty)?.flagged == true
                    if (flagged && prevFlagged) d += 3000
                    val fit = when { r < -0.5 -> 0; r <= 0.5 -> 1; r <= 1 -> 2; else -> 3 }
                    if (abs(fit - a.fitness) > 1) d += 3000
                    val total = a.demerits + d
                    if (best[fit] == null || total < best[fit]!!.demerits) {
                        // the next line starts after discardable items
                        var s = b
                        while (s < n && items[s] !is Box && !(s > b && items[s] is Penalty && (items[s] as Penalty).penalty <= -INF)) s++
                        best[fit] = KpNode(b, a.line + 1, fit, sw[s], sst[s], ssh[s], total, a)
                    }
                }
                if (!(r < -1 || pen <= -INF)) next.add(a)
            }
            next.addAll(best.filterNotNull())
            active = next
            if (active.isEmpty()) return null
        }
        val last = active.filter { it.pos == n - 1 }.minByOrNull { it.demerits } ?: return null
        val out = ArrayList<Int>()
        var node: KpNode? = last
        while (node != null && node.prev != null) { out.add(node.pos); node = node.prev }
        return out.reversed()
    }

    /** First fit, for ragged or centered text and as the last resort. */
    private fun greedy(items: List<Item>, width: Double): List<Int> {
        val out = ArrayList<Int>()
        var len = 0.0
        var lastBreak = -1
        var i = 0
        var lineStart = true
        while (i < items.size) {
            val it = items[i]
            when (it) {
                is Box -> {
                    if (!lineStart && len + it.width > width && lastBreak >= 0) {
                        out.add(lastBreak)
                        i = lastBreak + 1
                        while (i < items.size && items[i] is Glue) i++
                        len = 0.0; lastBreak = -1; lineStart = true
                        continue
                    }
                    len += it.width; lineStart = false
                }
                is Glue -> if (!lineStart) {
                    if (it.space != null && len <= width) lastBreak = i
                    len += it.width
                }
                is Penalty -> {
                    if (it.penalty <= -INF) { out.add(i); len = 0.0; lastBreak = -1; lineStart = true }
                    else if (!lineStart && len + it.width <= width) lastBreak = i
                }
            }
            i++
        }
        if (out.isEmpty() || out.last() != items.size - 1) out.add(items.size - 1)
        return out
    }

    private fun assemble(items: List<Item>, breaks: List<Int>, width: Double, st: ParaStyle): List<Line> {
        val lines = ArrayList<Line>()
        var start = 0
        for (b in breaks) {
            while (start < b && items[start] !is Box) start++
            val content = items.subList(start, b).toMutableList()
            while (content.isNotEmpty() && content.last() is Glue) content.removeAt(content.size - 1)
            val brk = items[b]
            val hyphen = (brk as? Penalty)?.hyphen
            val natural = content.sumOf { if (it is Penalty) 0.0 else it.width } + (hyphen?.width ?: 0.0)
            val forced = brk is Penalty && brk.penalty <= -INF
            var ratio = 0.0
            if (st.align == Align.JUSTIFY) {
                val stretch = content.sumOf { (it as? Glue)?.stretch ?: 0.0 }
                val shrink = content.sumOf { (it as? Glue)?.shrink ?: 0.0 }
                ratio = if (!forced && natural < width && stretch > 0) ((width - natural) / stretch).coerceAtMost(maxStretch)
                else if (natural > width && shrink > 0) maxOf(-1.0, (width - natural) / shrink) else 0.0
            }
            val frags = ArrayList<Pair<Double, Frag>>()
            var x = 0.0
            for (it in content) when (it) {
                is Box -> for (f in it.frags) { frags.add(x to f); x += f.width }
                is Glue -> it.space?.let { space ->
                    val advance = it.width + if (ratio > 0) ratio * it.stretch else ratio * it.shrink
                    frags.add(x to space.scaledHorizontally(advance / space.width))
                    x += advance
                }
                is Penalty -> {}
            }
            if (hyphen != null) { frags.add(x to hyphen); x += hyphen.width }
            // Fit an indivisible token (such as a long URL) without inserting a false word boundary.
            val scale = if (x > width && width > 0) width / x else 1.0
            val lineWidth = x * scale
            val offset = when (st.align) {
                Align.CENTER -> (width - lineWidth) / 2
                Align.RIGHT -> width - lineWidth
                else -> 0.0
            }
            val positioned = frags.filter { it.second.glyphs.isNotEmpty() || it.second.anchor != null }.map { (fx, f) ->
                (fx * scale + offset) to if (scale < 1.0) f.scaledHorizontally(scale) else f
            }
            lines.add(Line(positioned, lineWidth, st.leading, st.left))
            start = b + 1
        }
        return lines
    }

    companion object {
        private val LETTERS = Regex("\\p{L}+")
        private val DASH_BREAK = Regex("[\u2014\u2013/-](?=\\p{L}|[\u201c\u2018])")
    }
}
