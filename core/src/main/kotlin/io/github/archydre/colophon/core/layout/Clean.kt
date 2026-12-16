package io.github.archydre.colophon.core.layout

import io.github.archydre.colophon.core.util.Counter
import io.github.archydre.colophon.core.util.endsWithAny
import io.github.archydre.colophon.core.util.endsWithAnyChar
import io.github.archydre.colophon.core.util.g
import io.github.archydre.colophon.core.util.isBlankPy
import io.github.archydre.colophon.core.util.median
import io.github.archydre.colophon.core.util.pyLstrip
import io.github.archydre.colophon.core.util.pyMatch
import io.github.archydre.colophon.core.util.pyRound
import io.github.archydre.colophon.core.util.pyRstrip
import io.github.archydre.colophon.core.util.pyStrip
import io.github.archydre.colophon.core.util.rx
import kotlin.math.abs
import kotlin.math.max

/*
 * Cleaning: removes running heads/footers/page numbers, splits footnotes off, undoes end-of-line
 * hyphenation and rebuilds paragraphs from lines.
 */

const val TERMINAL = ".!?:;…\"”’)]»—"
val SCENE_RE = rx("^[\\s*•·⁂~#◆◇○●✦❧☙§=—–_-]{1,15}$")
private val NOTE_MARK_RE = rx("^\\s*(?:$SUP_OPEN([^$SUP_CLOSE]+)$SUP_CLOSE|(\\d{1,3}|[*†‡§¶]{1,3})[.)]?\\s)\\s*")
private val WORD_RE = rx("[A-Za-zÀ-ÿ]+(?:-[A-Za-zÀ-ÿ]+)*")

class Para(
    var html: String,
    var text: String,
    var size: Double,
    var bold: Boolean,
    var italic: Boolean,
    var page: Int,
    var x0: Double,
    var x1: Double,
    /** Typical left/right margins of the page. */
    var left: Double,
    var right: Double,
    var nlines: Int = 1,
    var centered: Boolean = false,
    var quote: Boolean = false,
    var gapBefore: Double = 0.0,
    /** First paragraph on its page. */
    var pageTop: Boolean = false,
    var isImage: Boolean = false,
    var imageName: String = "",
    var lines: MutableList<Line> = mutableListOf(),
    /** The paragraph is a line group of verse. */
    var verse: Boolean = false,
    /** Set by the HTML front end: 1–6 for <h1>–<h6>, 0 otherwise. */
    var headingTag: Int = 0,
) {
    val short: Boolean get() = text.length <= 120

    fun copy(html: String = this.html, text: String = this.text) = Para(
        html, text, size, bold, italic, page, x0, x1, left, right, nlines, centered, quote, gapBefore, pageTop,
        isImage, imageName, lines, verse, headingTag,
    )

    /** Pages this paragraph's lines sit on. */
    fun pages(): Set<Int> = if (lines.isEmpty()) setOf(page) else lines.map { it.page }.toSet()
}

class Cleaned(
    val paras: List<Para>,
    val bodySize: Double,
    /** (page, marker) -> html */
    val notes: Map<Pair<Int, String>, String>,
    val removed: List<String>,
    val stats: Map<String, Int>,
)

/**
 * End-of-line hyphenation, decided with the book's own vocabulary: "some-thing" becomes
 * "something", but "safety-catch" keeps its hyphen.
 */
class Dehyphenator(
    val vocab: Counter<String> = Counter(),
    /** The PDF uses U+2010 (or soft hyphen) for automatic hyphenation and "-" only in real compounds. */
    var distinct: Boolean = false,
) {
    fun build(lines: List<Line>) {
        val soft = lines.count { it.text.pyRstrip().endsWithAny("‐", "­") }
        val hard = lines.count { R_HARD_END.find(it.text.pyRstrip()) != null }
        distinct = soft >= 20 && soft > 3 * hard
        vocab.clear()
        for (l in lines) {
            // skip hyphenation fragments (line start and end) so they don't count as words
            var t = R_FRAG_END.replace(l.text, "")
            t = R_FRAG_START.replace(t, "")
            for (m in WORD_RE.findAll(t)) vocab.add(m.value.lowercase())
        }
    }

    /** Joins two lines, resolving line-break hyphenation. */
    fun join(a0: String, b0: String): String {
        var a = a0.pyRstrip()
        val b = b0.pyLstrip()
        if (a.isEmpty()) return b
        if (b.isEmpty()) return a
        // same formatting on both sides of the break (<i>Journ‐</i> + <i>al</i>): one tag
        for (tag in listOf("i", "b")) {
            if (a.endsWith("</$tag>") && b.startsWith("<$tag>")) return join(a.dropLast(tag.length + 3), b.substring(tag.length + 2))
        }
        if (a.endsWith("­")) return a.dropLast(1) + b
        val soft = a.endsWith("‐")
        if (soft) a = a.dropLast(1) + "-"
        else if (distinct && a.endsWith("-") && !a.endsWith("--")) return a + b // a real compound
        val caps = R_CAPS_END.find(a) != null && R_CAPS_START.pyMatch(b) != null // "STABI-" + "LITY"
        if (a.endsWith("-") && !a.endsWith("--") && (R_LOWER_START.pyMatch(b) != null || caps)) {
            val m1 = R_WORD_HYPHEN_END.find(a)
            val m2 = if (caps) R_WORD_START.pyMatch(b) else R_LOWER_WORD_START.pyMatch(b)
            if (m1 != null && m2 != null) {
                val w1 = m1.g(1)!!.lowercase()
                val w2 = m2.g(1)!!.lowercase()
                val joined = w1 + w2
                val hyph = "$w1-$w2"
                if (vocab[joined] > vocab[hyph]) return a.dropLast(1) + b // the word appears whole elsewhere
                if (vocab[hyph] > 0) return a + b // compound seen with a hyphen elsewhere
                if (!(soft && distinct) && w1.length >= 3 && w2.length >= 3 && vocab[w1] > 0 && vocab[w2] > 0) {
                    return a + b // two real words: probably a compound (point-blank, safety-catch)
                }
                return a.dropLast(1) + b
            }
            return a.dropLast(1) + b
        }
        if (a.endsWithAny("—", "–") && !a.endsWithAny(" —", " –")) return a + b
        return "$a $b"
    }

    companion object {
        private val R_HARD_END = rx("[A-Za-zÀ-ÿ]-$")
        private val R_FRAG_END = rx("[A-Za-zÀ-ÿ]+[-‐­]\\s*$")
        private val R_FRAG_START = rx("^\\s*[a-zà-ÿ]+")
        private val R_CAPS_END = rx("[A-ZÀ-Ý]{2,}-$")
        private val R_CAPS_START = rx("[A-ZÀ-Ý]{2,}")
        private val R_LOWER_START = rx("[a-zà-ÿ]")
        private val R_WORD_HYPHEN_END = rx("([A-Za-zÀ-ÿ]+)-$")
        private val R_WORD_START = rx("([A-Za-zÀ-ÿ]+)")
        private val R_LOWER_WORD_START = rx("([a-zà-ÿ]+)")
    }
}

object Clean {
    private val R_DIGITS = rx("\\d+")
    private val R_ROMAN_WORD = rx("\\b[ivxlcdm]+\\b")
    private val R_SPACES = rx("\\s+")
    private val R_FOLIO = rx("[-–—\\s]*(\\d{1,4}|[ivxlcdm]{1,7})[-–—\\s]*", ignoreCase = true)
    private val R_PAGE_OF = rx("(page\\s+)?\\d+\\s*(of|/)\\s*\\d+", ignoreCase = true)
    private val R_LOWER_START = rx("[a-zà-ÿ]")

    private fun normRunning(text: String): String {
        var t = R_DIGITS.replace(text.lowercase(), "#").pyStrip()
        t = R_ROMAN_WORD.replace(t, "#")
        return R_SPACES.replace(t, " ")
    }

    fun bodyFontSize(lines: List<Line>): Double {
        val c = Counter<Double>()
        for (l in lines) if (!l.isImage) c.add(pyRound(l.size * 2) / 2, l.text.length)
        return c.mostCommon() ?: 10.0
    }

    private class Margins(val byPage: Map<Int, Pair<Double, Double>>, val default: Pair<Double, Double>) {
        fun of(page: Int) = byPage[page] ?: default
    }

    /** Typical left/right margins per page (even and odd pages may differ). */
    private fun pageMargins(lines: List<Line>, body: Double): Margins {
        val byPage = LinkedHashMap<Int, MutableList<Line>>()
        for (l in lines) {
            if (!l.isImage && abs(l.size - body) <= body * 0.12 && l.text.length > 25) byPage.getOrPut(l.page) { ArrayList() }.add(l)
        }
        val allX0 = byPage.values.flatten().map { it.x0 }
        val allX1 = byPage.values.flatten().map { it.x1 }
        val default = (allX0.minOrNull() ?: 50.0) to (allX1.maxOrNull() ?: 500.0)
        val margins = HashMap<Int, Pair<Double, Double>>()
        for ((p, ls) in byPage) {
            val x0s = ls.map { it.x0 }.sorted()
            val x1s = ls.map { it.x1 }.sorted()
            margins[p] = if (ls.size >= 4) x0s[(x0s.size * 0.1).toInt()] to x1s[(x1s.size * 0.9).toInt()] else default
        }
        return Margins(margins, default)
    }

    /**
     * Indices of lines at the text's edge on each page: within the top/bottom 10% band or, in PDFs
     * with wide margins, the first/last line separated from the text by more than the book's normal
     * line pitch. Up to two per edge (e.g. page number + URL).
     */
    private fun edgeLines(lines: List<Line>): Set<Int> {
        val byPage = LinkedHashMap<Int, MutableList<Int>>()
        for ((i, l) in lines.withIndex()) if (!l.isImage && !l.text.isBlankPy()) byPage.getOrPut(l.page) { ArrayList() }.add(i)
        val pitches = ArrayList<Double>()
        for (idx in byPage.values) {
            val ys = idx.map { lines[it].y0 }.sorted()
            for (k in 0 until ys.size - 1) { val d = ys[k + 1] - ys[k]; if (d > 0.5) pitches.add(d) }
        }
        val pitch = if (pitches.isNotEmpty()) pitches.sorted()[pitches.size / 2] else 14.0
        val edge = HashSet<Int>()
        for (idx in byPage.values) {
            for (i in idx) {
                val l = lines[i]
                if (l.y1 < l.pageH * 0.1 || l.y0 > l.pageH * 0.9) edge.add(i)
            }
            val order = idx.sortedBy { lines[it].y0 }
            for (seq in listOf(order, order.reversed())) {
                for (k in 0 until minOf(2, seq.size - 1)) {
                    val cur = lines[seq[k]]
                    val nxt = lines[seq[k + 1]]
                    if (abs(nxt.y0 - cur.y0) >= pitch * 1.4) edge.add(seq[k]) else break
                }
            }
        }
        return edge
    }

    fun removeRunningHeads(lines: List<Line>, body: Double): Pair<List<Line>, List<String>> {
        val edge = edgeLines(lines)
        val counts = Counter<String>()
        for (i in edge.sorted()) counts.add(normRunning(lines[i].text))
        val threshold = 3 // chapter running heads repeat only on that chapter's pages
        val kept = ArrayList<Line>()
        val removed = ArrayList<String>()
        for ((i, l) in lines.withIndex()) {
            if (i !in edge) { kept.add(l); continue }
            val t = l.text.pyStrip()
            val isFolio = R_FOLIO.matches(t) || R_PAGE_OF.matches(t)
            val running = counts[normRunning(t)] >= threshold && l.size <= body * 1.08
            if (isFolio || running) removed.add(t) else kept.add(l)
        }
        return kept to removed
    }

    /** Small lines at the foot of the page, after the last body text, are footnotes. */
    fun splitFootnotes(lines: List<Line>, body: Double, dh: Dehyphenator): Pair<List<Line>, Map<Pair<Int, String>, String>> {
        val byPage = LinkedHashMap<Int, MutableList<Line>>()
        for (l in lines) byPage.getOrPut(l.page) { ArrayList() }.add(l)
        val notes = LinkedHashMap<Pair<Int, String>, String>()
        val kept = ArrayList<Line>()
        var lastNoteKey: Pair<Int, String>? = null
        for (p in byPage.keys.sorted()) {
            val pls = byPage[p]!!
            val bodyLines = pls.filter { !it.isImage && it.size > body * 0.92 }
            val lastBodyY = bodyLines.maxOfOrNull { it.y1 } ?: 0.0
            val foot = ArrayList<Line>()
            for (l in pls) {
                if (!l.isImage && l.size <= body * 0.92 && l.y0 >= lastBodyY - 1 && l.y0 > l.pageH * 0.5 && bodyLines.isNotEmpty()) foot.add(l)
                else kept.add(l)
            }
            if (foot.isEmpty()) continue
            // the area only counts as notes if its first line starts with a marker
            val contOk = lastNoteKey != null && lastNoteKey.first == p - 1
            if (NOTE_MARK_RE.pyMatch(foot[0].html) == null && !contOk) { kept.addAll(foot); continue }
            var cur: Pair<Int, String>? = null
            for (l in foot) {
                val m = NOTE_MARK_RE.pyMatch(l.html)
                if (m != null) {
                    val marker = (m.g(1) ?: m.g(2))!!.pyStrip()
                    cur = p to marker
                    notes[cur] = l.html.substring(m.range.last + 1).pyStrip()
                } else if (cur != null) {
                    notes[cur] = dh.join(notes[cur]!!, l.html.pyStrip())
                } else if (contOk) { // note continued from the previous page
                    notes[lastNoteKey!!] = dh.join(notes[lastNoteKey]!!, l.html.pyStrip())
                }
            }
            if (cur != null) lastNoteKey = cur
        }
        return kept to notes
    }

    fun isCentered(l: Line, left: Double, right: Double, body: Double): Boolean {
        val lm = l.x0 - left
        val rm = right - l.x1
        // lines nearly as wide as the column are indented justified text (block quote), not centered
        val narrow = (l.x1 - l.x0) < (right - left) * 0.78
        return narrow && lm > body * 1.5 && rm > body * 1.5 && abs(lm - rm) < body * 2
    }

    private fun finish(p: Para, body: Double) {
        val ls = p.lines
        p.centered = ls.isNotEmpty() && ls.all { isCentered(it, p.left, p.right, body) }
        if (!p.centered && p.nlines >= 2) {
            // block quote: every line indented on both sides
            p.quote = ls.all { it.x0 - p.left > body * 1.5 } && ls.dropLast(1).all { p.right - it.x1 > body * 1.2 }
        }
        p.html = R_SPACES.replace(p.html, " ").pyStrip()
        p.text = R_SPACES.replace(p.text, " ").pyStrip()
    }

    fun buildParagraphs(lines: List<Line>, body: Double, dh: Dehyphenator): List<Para> {
        val margins = pageMargins(lines, body)

        // typical body line pitch
        val gaps = ArrayList<Double>()
        for ((a, b) in lines.zipWithNext()) {
            if (a.page == b.page && !a.isImage && !b.isImage && abs(a.size - body) < 0.5 && abs(b.size - body) < 0.5) {
                val d = b.y0 - a.y0
                if (d > 0 && d < body * 3) gaps.add(d)
            }
        }
        val leading = if (gaps.isNotEmpty()) median(gaps) else body * 1.25

        // book style: first-line indent (most common) or block paragraphs
        var indents = 0
        for ((a, b) in lines.zipWithNext()) {
            if (a.page == b.page && !a.isImage && !b.isImage) {
                val left = margins.of(b.page).first
                if (b.x0 - left > body * 0.8 && b.x0 - left < body * 4 && a.x1 < margins.of(a.page).second - body * 2) indents++
            }
        }
        val indentStyle = indents > 5

        // typical first-line indent, and whether the text is justified (lines flush to the right margin)
        val indentC = Counter<Double>()
        var full = 0
        var total = 0
        for ((a, b) in lines.zipWithNext()) {
            if (a.page != b.page || a.isImage || b.isImage || abs(a.size - body) > 0.5) continue
            val (left, right) = margins.of(b.page)
            if (a.x1 < right - body * 2 && body * 0.8 < b.x0 - left && b.x0 - left < body * 4) indentC.add(pyRound(b.x0 - left))
            if (abs(b.x0 - left) < 1 && a.text.length > 40) {
                total++
                if (abs(a.x1 - right) < 2.5) full++
            }
        }
        val indentAmt = indentC.mostCommon()
        val justified = total > 20 && full.toDouble() / total > 0.7

        val paras = ArrayList<Para>()
        var cur: Para? = null
        var prev: Line? = null

        fun flush() {
            cur?.let { finish(it, body); paras.add(it) }
            cur = null
        }

        for (l in lines) {
            val (left, right) = margins.of(l.page)
            if (l.isImage) {
                flush()
                paras.add(Para("", "", 0.0, false, false, l.page, l.x0, l.x1, left, right, isImage = true,
                    imageName = l.imageName, pageTop = prev == null || prev.page != l.page))
                prev = l
                continue
            }
            var new = cur == null
            var gap = 0.0
            val pv = prev
            if (!new && pv != null && !pv.isImage) {
                val a = pv
                val b = l
                val (pleft, pright) = margins.of(a.page)
                val aTerminal = a.text.pyRstrip().endsWithAnyChar(TERMINAL)
                val aShort = a.x1 < pright - body * 2
                val bIndented = b.x0 - left > body * 0.8
                if (a.page != b.page) {
                    new = if (abs(a.size - b.size) > body * 0.1 || a.bold != b.bold) true
                    else if (indentStyle) bIndented && R_LOWER_START.pyMatch(b.text.pyLstrip()) == null
                    else aTerminal && aShort
                } else {
                    gap = b.y0 - a.y1
                    val expected = max(leading - (a.y1 - a.y0), 0.0)
                    new = when {
                        abs(a.size - b.size) > max(body * 0.1, 0.6) || a.bold != b.bold -> true
                        SCENE_RE.pyMatch(a.text) != null || SCENE_RE.pyMatch(b.text) != null -> true // scene break (* * *) is always its own block
                        gap > expected + body * 0.55 -> true
                        a.size > body * 1.08 && abs(a.size - b.size) < 0.3 -> false // big title broken over several lines
                        b.x0 > a.x0 + body * 0.6 && (aTerminal || aShort) -> true // first-line indent
                        indentAmt != null && abs(b.x0 - left - indentAmt) < 1.5 && abs(a.x0 - pleft - indentAmt) < 1.5 -> true // one-line paragraph followed by another indented one
                        justified && aShort && a.x0 - pleft < (indentAmt ?: 0.0) + 1.5 &&
                            !a.text.pyRstrip().endsWithAny("-", "‐", "­") -> true // justified text: short line = end of paragraph (letters, addresses)
                        aShort && aTerminal && !isCentered(a, pleft, pright, body) -> true
                        isCentered(a, pleft, pright, body) && isCentered(b, left, right, body) && a.text.length < 70 &&
                            a.size <= body * 1.08 -> true // centered body-size lines (verse, epigraphs) stay separate; big titles over several lines stay together
                        b.y0 < a.y0 - body -> true // went back up: new column/block
                        else -> false
                    }
                }
            } else if (pv != null && pv.isImage) {
                new = true
            }

            if (new) {
                flush()
                cur = Para(l.html.pyStrip(), l.text.pyStrip(), l.size, l.bold, l.italic, l.page, l.x0, l.x1, left, right,
                    gapBefore = gap, pageTop = prev == null || prev.page != l.page, lines = mutableListOf(l))
            } else {
                val c = cur!!
                c.html = dh.join(c.html, l.html)
                c.text = dh.join(c.text, l.text)
                c.nlines += 1
                c.x0 = minOf(c.x0, l.x0)
                c.x1 = maxOf(c.x1, l.x1)
                c.lines.add(l)
            }
            prev = l
        }
        flush()
        return groupCenteredVerse(paras, body, leading)
    }

    private fun groupCenteredVerse(paras: List<Para>, body: Double, leading: Double): List<Para> {
        fun candidate(p: Para) = p.centered && p.lines.size == 1 && p.short && !p.bold &&
            abs(p.size - body) <= body * 0.1 && !SCENE_RE.matches(p.text)

        val grouped = ArrayList<Para>()
        var i = 0
        while (i < paras.size) {
            val first = paras[i]
            val before = paras.getOrNull(i - 1)
            if (!candidate(first) || before == null || before.centered || before.lines.size < 2 || before.lines.last().page != first.page ||
                first.lines.first().y0 - before.lines.last().y0 < leading * 1.35) {
                grouped.add(first)
                i++
                continue
            }
            var end = i + 1
            while (end < paras.size) {
                val next = paras[end]
                if (!candidate(next) || next.page != first.page || next.italic != first.italic ||
                    next.lines.first().y0 - paras[end - 1].lines.first().y0 !in (leading * 0.8)..(leading * 1.25)) break
                end++
            }
            val after = paras.getOrNull(end)
            if (end - i >= 2 && after != null && !after.centered && after.lines.size >= 2 && after.lines.first().page == first.page &&
                after.lines.first().y0 - paras[end - 1].lines.first().y0 >= leading * 1.35) {
                val stanza = paras.subList(i, end)
                grouped.add(first.copy(stanza.joinToString("<br/>") { it.html }, stanza.joinToString(" ") { it.text }).apply {
                    verse = true
                    nlines = stanza.size
                    lines = stanza.flatMap { it.lines }.toMutableList()
                    x0 = stanza.minOf { it.x0 }
                    x1 = stanza.maxOf { it.x1 }
                })
                i = end
            } else {
                grouped.add(first)
                i++
            }
        }
        return grouped
    }

    fun clean(lines0: List<Line>): Cleaned {
        val body = bodyFontSize(lines0)
        val (lines1, removed) = removeRunningHeads(lines0, body)
        val dh = Dehyphenator()
        dh.build(lines1)
        val (lines2, notes) = splitFootnotes(lines1, body, dh)
        val paras = buildParagraphs(lines2, body, dh)
        return Cleaned(paras, body, notes, removed, mapOf("removed_running_heads" to removed.size, "footnotes" to notes.size))
    }
}
