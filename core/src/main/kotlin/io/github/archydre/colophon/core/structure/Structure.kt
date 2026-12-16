package io.github.archydre.colophon.core.structure

import io.github.archydre.colophon.core.layout.Cleaned
import io.github.archydre.colophon.core.layout.OutlineEntry
import io.github.archydre.colophon.core.layout.Para
import io.github.archydre.colophon.core.layout.SUP_CLOSE
import io.github.archydre.colophon.core.layout.SUP_OPEN
import io.github.archydre.colophon.core.model.Block
import io.github.archydre.colophon.core.model.Book
import io.github.archydre.colophon.core.model.Note
import io.github.archydre.colophon.core.model.Section
import io.github.archydre.colophon.core.text.Typogrify.smartTitle
import io.github.archydre.colophon.core.text.Typogrify.typogrify
import io.github.archydre.colophon.core.util.Counter
import io.github.archydre.colophon.core.util.SequenceMatcher
import io.github.archydre.colophon.core.util.endsWithAny
import io.github.archydre.colophon.core.util.escapeHtml
import io.github.archydre.colophon.core.util.g
import io.github.archydre.colophon.core.util.isDigitPy
import io.github.archydre.colophon.core.util.isUpperPy
import io.github.archydre.colophon.core.util.pyCapitalize
import io.github.archydre.colophon.core.util.pyMatch
import io.github.archydre.colophon.core.util.pyRound
import io.github.archydre.colophon.core.util.pyRstrip
import io.github.archydre.colophon.core.util.pySplit
import io.github.archydre.colophon.core.util.pyStrip
import io.github.archydre.colophon.core.util.rx
import io.github.archydre.colophon.core.util.stripTags
import kotlin.math.min

/** Internal marker for a resolved note reference: NOTEREF_OPEN + id + NOTEREF_CLOSE. */
const val NOTEREF_OPEN = ""
const val NOTEREF_CLOSE = ""

/** Book structure (parts, chapters, front/back matter) detected from paragraphs. */
object Structure {
    private const val LABELS = "chapter|part|book|section|letter|canto|act|scene|volume|stave|fit|tale|story|cap[ií]tulo|parte|livro"
    val SPECIAL = mapOf(
        "preface" to "preface", "foreword" to "foreword", "introduction" to "introduction", "prologue" to "prologue",
        "epilogue" to "epilogue", "afterword" to "afterword", "appendix" to "appendix", "dedication" to "dedication",
        "epigraph" to "epigraph", "acknowledgments" to "acknowledgments", "acknowledgements" to "acknowledgments",
        "glossary" to "glossary", "bibliography" to "bibliography", "interlude" to "interlude", "author's note" to "preface",
        "prefácio" to "preface", "introdução" to "introduction", "apresentação" to "foreword", "epílogo" to "epilogue",
        "prólogo" to "prologue", "posfácio" to "afterword", "apêndice" to "appendix", "anexos" to "appendix",
        "agradecimentos" to "acknowledgments", "referências" to "bibliography", "bibliografia" to "bibliography",
        "glossário" to "glossary", "dedicatória" to "dedication", "epígrafe" to "epigraph",
        "author’s note" to "preface", "note to the reader" to "preface", "postscript" to "afterword",
        "nota do autor" to "preface",
    )
    private val DECIMAL_RE = rx("^(\\d{1,2})(\\.\\d{1,2})*\\.?\\s+[A-ZÀ-Ý]") // "1. Visão geral", "2.3 Escopo"
    val DROP = rx(
        "^(table of )?contents$|^sum[aá]rio$|^[ií]ndice$|^index$|^copyright|^all rights reserved|^also by\\b|^title page$|^cover$" +
            "|^about the (author|publisher)$|^notes?$|^footnotes$|^endnotes$|^half[- ]?title|^notas$|^sobre o autor$|^capa$|^imprint$|^colophon$|^uncopyright$|^titlepage$",
        ignoreCase = true,
    )
    val SCENE_BREAK = rx("^[\\s*•·⁂~#◆◇○●✦❧☙§=—–_-]{1,15}$")
    private val NUMBER_WORDS = ("one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen " +
        "eighteen nineteen twenty").split(" ").withIndex().associate { (i, w) -> w to i + 1 }
    private val ORDINAL_WORDS = "first second third fourth fifth sixth seventh eighth ninth tenth eleventh twelfth"
        .split(" ").withIndex().associate { (i, w) -> w to i + 1 }
    val LABEL_RE = rx(
        "^(?<label>$LABELS)\\s+(?<num>[IVXLCDM]+|\\d+|[a-z]+(?:[- ][a-z]+)?)\\b\\.?\\s*(?:[:.—–-]\\s*)?(?<title>.*)$",
        ignoreCase = true,
    )
    val NUM_ONLY_RE = rx("^(?<num>[IVXLCDM]+|\\d{1,3})\\.?$")
    private val TOC_LINE_RE = rx("(\\.{3,}|…|\\s{2,})\\s*\\d+$|\\s\\d{1,4}$")

    fun toRoman(n0: Int): String {
        val vals = listOf(1000 to "M", 900 to "CM", 500 to "D", 400 to "CD", 100 to "C", 90 to "XC", 50 to "L",
            40 to "XL", 10 to "X", 9 to "IX", 5 to "V", 4 to "IV", 1 to "I")
        var n = n0
        val out = StringBuilder()
        for ((v, s) in vals) while (n >= v) { out.append(s); n -= v }
        return out.toString()
    }

    private val R_ROMAN_LOWER = rx("[ivxlcdm]+")

    /** Chapter numbers become Roman numerals, as in SE. */
    fun normalizeNumber(num: String): String {
        val n = num.pyStrip().pyRstrip(".").lowercase()
        if (n.isDigitPy()) return n.toIntOrNull()?.let { toRoman(it) } ?: ""
        if (R_ROMAN_LOWER.matches(n)) return n.uppercase()
        val n2 = n.replace("-", " ")
        NUMBER_WORDS[n2]?.let { return toRoman(it) }
        ORDINAL_WORDS[n2]?.let { return toRoman(it) }
        if (n2.startsWith("twenty ")) {
            val w = n2.pySplit()
            if (w.size > 1) NUMBER_WORDS[w[1]]?.let { return toRoman(20 + it) }
        }
        return ""
    }

    class Heading(
        val idx: Int,
        var level: Int,
        var kind: String,
        var label: String = "",
        var number: String = "",
        var title: String = "",
        /** How many paragraphs the heading uses (e.g. "Chapter I" + "The Title"). */
        var consumed: Int = 1,
    )

    // ------------------------------------------------------------------ candidates

    private val R_B_TAGS = Regex("</?b>")
    private val R_SUP = Regex("$SUP_OPEN[^$SUP_CLOSE]*$SUP_CLOSE")

    fun plainHeadingHtml(p: Para): String {
        var h = R_B_TAGS.replace(p.html, "")
        h = R_SUP.replace(h, "")
        return if (!h.pyStrip().endsWith("..")) h.pyStrip().pyRstrip(".").pyStrip() else h.pyStrip()
    }

    private val R_DECIMAL_TOP = rx("^\\d{1,2}\\.?\\s")
    private val R_LOWER_FIRST = rx("[a-z]")

    fun headingScore(p: Para, body: Double): Double {
        if (p.isImage || p.verse || p.text.isEmpty() || p.text.length > 150 || p.nlines > 3) return 0.0
        val t = p.text.pyStrip()
        if (t.endsWithAny(",", ";") || (TOC_LINE_RE.find(t) != null && NUM_ONLY_RE.pyMatch(t) == null)) return 0.0
        val ratio = p.size / body
        var score = 0.0
        if (ratio >= 1.15) score += 2 + min(ratio - 1.15, 1.5)
        if (LABEL_RE.pyMatch(t) != null && t.length < 90) score += 2
        if (NUM_ONLY_RE.pyMatch(t) != null) score += 1.5
        if (DECIMAL_RE.pyMatch(t) != null && t.length < 90 && (p.bold || ratio >= 1.1 || t.isUpperPy())) {
            score += if (R_DECIMAL_TOP.pyMatch(t) != null) 2.0 else 1.5
        }
        if (t.lowercase().pyRstrip(".:") in SPECIAL || DROP.pyMatch(t) != null) score += 2
        if (p.headingTag in 1..3) score += 2.0 // ebook markup: a real heading element
        else if (p.headingTag in 4..6) score += 1.0
        if (p.centered) score += 0.8
        if (p.bold) score += 0.6
        if (t.isUpperPy() && t.length > 3) score += 0.5
        if (p.pageTop) score += 0.5
        if (p.gapBefore > body * 1.5) score += 0.5
        if (ratio < 0.95) score -= 1.5
        if (t.endsWithAny(".", "!", "?") && t.pySplit().size > 6) score -= 1.5
        if (R_LOWER_FIRST.find(t.take(1).ifEmpty { "x" }) != null && NUM_ONLY_RE.pyMatch(t) == null) score -= 1.5 // starts lowercase: running text
        return score
    }

    private fun parseHeading(paras: List<Para>, i: Int, level: Int): Heading {
        val p = paras[i]
        val t = stripTags(plainHeadingHtml(p)).pyStrip()
        val h = Heading(idx = i, level = level, kind = "chapter")
        val low = t.lowercase().pyRstrip(".:")
        val m = LABEL_RE.pyMatch(t)
        val numOnly = NUM_ONLY_RE.pyMatch(t)
        if (low in SPECIAL) {
            h.kind = SPECIAL.getValue(low)
            h.title = smartTitle(plainHeadingHtml(p))
        } else if (m != null && normalizeNumber(m.g("num")!!).isNotEmpty()) {
            h.label = m.g("label")!!.pyCapitalize()
            h.number = normalizeNumber(m.g("num")!!)
            val title = m.g("title")!!.pyStrip()
            h.title = if (title.isNotEmpty()) smartTitle(title) else ""
            if (h.label.lowercase() in setOf("part", "book", "volume", "parte", "livro") && level == 2) h.level = 1
            h.kind = if (h.level == 1) "part" else "chapter"
        } else if (numOnly != null) {
            h.number = normalizeNumber(numOnly.g("num")!!)
        } else {
            h.title = smartTitle(plainHeadingHtml(p))
            if (level == 1) h.kind = "part"
        }
        // title on the following line ("Chapter I" \n "The Beginning")
        if (h.title.isEmpty() && h.kind in setOf("chapter", "part") && i + 1 < paras.size) {
            val n = paras[i + 1]
            if (!n.isImage && !n.verse && n.short && n.page == p.page &&
                (n.centered || n.size > p.size * 0.85 && n.size >= paras[i].size * 0.7) &&
                !n.text.pyRstrip().endsWithAny(",", ";") && n.text.length < 120 && headingScore(n, p.size) > -1 &&
                (n.centered || n.bold || n.text.isUpperPy() || n.size > 1.05 * min(p.size, n.size))
            ) {
                h.title = smartTitle(plainHeadingHtml(n))
                h.consumed = 2
            }
        }
        return h
    }

    private val R_BY = rx("^by\\s+\\S", ignoreCase = true)
    private val R_SUBSECTION = rx("^\\d{1,2}\\.\\d")
    private val R_LEADING_NUMS = rx("^[\\d ]+")

    fun detectHeadings(paras: List<Para>, body: Double, outline: List<OutlineEntry>, report: MutableList<String>): List<Heading> {
        // 1) embedded table of contents (bookmarks): the most reliable source
        val fromOutline = fromOutline(paras, outline, report)
        if (fromOutline.isNotEmpty()) return fromOutline

        // 2) style heuristics
        val scored = paras.indices.map { it to headingScore(paras[it], body) }
        val cands = scored.filter { it.second >= 2.5 }.map { it.first }
        if (cands.isEmpty()) {
            report.add("No chapters detected: the book will come out as a single section.")
            return emptyList()
        }
        // visual "signature" of each candidate (rounded size + bold)
        fun sig(p: Para) = pyRound(p.size / body, 1) to p.bold
        val counts = Counter<Pair<Double, Boolean>>().also { c -> cands.forEach { c.add(sig(paras[it])) } }
        val labeled = cands.filter {
            val t = paras[it].text
            LABEL_RE.pyMatch(t) != null || NUM_ONLY_RE.pyMatch(t) != null ||
                t.lowercase().pyRstrip(".:") in SPECIAL || R_DECIMAL_TOP.pyMatch(t) != null
        }
        val chapterSig = if (labeled.isNotEmpty()) Counter<Pair<Double, Boolean>>().also { c -> labeled.forEach { c.add(sig(paras[it])) } }.mostCommon()!!
        else counts.mostCommon()!!
        val chapRatio = chapterSig.first
        val labeledSet = labeled.toSet()

        var heads = ArrayList<Heading?>()
        var skipUntil = -1
        for (i in cands) {
            if (i <= skipUntil) continue
            val p = paras[i]
            val r = pyRound(p.size / body, 1)
            var level = when {
                r > chapRatio + 0.15 && counts[sig(p)] < counts[chapterSig] -> 1
                r >= chapRatio - 0.05 || sig(p) == chapterSig || i in labeledSet -> 2
                else -> 3
            }
            if (R_SUBSECTION.pyMatch(p.text) != null) level = 3 // "2.1 Subsection" is inside chapter "2."
            val h = parseHeading(paras, i, level)
            heads.add(h)
            skipUntil = i + h.consumed - 1
        }
        // entries of a printed table of contents: the same title appears again later, with no text of its own here
        val original = heads.map { it!! }

        fun wordsAfter(k: Int): Int { // measured against the original list, before removals
            val end = if (k + 1 < original.size) original[k + 1].idx else paras.size
            return paras.subList(original[k].idx + original[k].consumed, maxOf(end, original[k].idx + original[k].consumed)).sumOf { it.text.pySplit().size }
        }

        val seenLater = HashMap<String, Int>()
        for (k in heads.indices.reversed()) {
            val key = R_LEADING_NUMS.replace(norm(paras[heads[k]!!.idx].text), "") // "16 referencias" == "referencias"
            if (key in seenLater && wordsAfter(k) < 60) heads[k] = null
            else seenLater.putIfAbsent(key, k)
        }
        heads = ArrayList(heads.filterNotNull())

        // title page: the first "headings" on the opening pages that have no text of their own (title,
        // "By So-and-so", publisher) are neither parts nor chapters; they're left for guessTitleAuthor
        val pos = java.util.IdentityHashMap<Heading, Int>().also { m -> original.forEachIndexed { k, h -> m[h] = k } }
        while (heads.isNotEmpty()) {
            val h = heads[0]!!
            val p = paras[h.idx]
            val byLine = R_BY.pyMatch(p.text.pyStrip()) != null
            val special = h.kind !in setOf("chapter", "part")
            if (p.page > 4 || special || LABEL_RE.pyMatch(p.text) != null || NUM_ONLY_RE.pyMatch(p.text.pyStrip()) != null ||
                (wordsAfter(pos.getValue(h)) >= 40 && !byLine) || heads.size == 1
            ) break
            heads.removeAt(0)
        }
        val result = heads.filterNotNull().filter {
            R_BY.pyMatch(paras[it.idx].text.pyStrip()) == null || wordsAfter(pos.getValue(it)) >= 150
        }
        // with no real chapters, level 1 becomes chapter
        if (result.none { it.level == 2 }) {
            for (h in result) if (h.level == 1) { h.level = 2; h.kind = if (h.kind == "part") "chapter" else h.kind }
        }
        return result
    }

    private val R_NON_ALNUM = rx("[^a-z0-9]+")
    fun norm(s: String): String = R_NON_ALNUM.replace(stripTags(s).lowercase(), " ").pyStrip()

    private fun fromOutline(paras: List<Para>, outline: List<OutlineEntry>, report: MutableList<String>): List<Heading> {
        var entries = outline.filter { it.title.isNotEmpty() && DROP.pyMatch(it.title.pyStrip()) == null && it.page > 0 }
        if (entries.size < 2) return emptyList()
        var levels = entries.map { it.level }.toSortedSet().toList()
        // a single top-level entry (with everything under it) is the book's title, not a part
        if (levels.size > 1 && entries.count { it.level == levels[0] } == 1) {
            entries = entries.filter { it.level != levels[0] }
            levels = levels.drop(1)
        }
        if (entries.size < 2) return emptyList()
        // front and back matter (preface, epilogue...) at the top level don't make it a list of chapters
        val n0 = entries.count { it.level == levels[0] && norm(it.title).pyRstrip(".:") !in SPECIAL }
        val hasParts = levels.size > 1 && n0 >= 2 && n0 < entries.count { it.level == levels[1] }
        val heads = ArrayList<Heading>()
        var hits = 0
        val used = HashSet<Int>()
        val normed = paras.map { norm(it.text) }
        for (e in entries) {
            val target = norm(e.title)
            var best: Int? = null
            var bestR = 0.0
            for ((i, p) in paras.withIndex()) {
                if (p.page < e.page - 1 || p.page > e.page || p.isImage || p.verse || i in used) continue
                val cand = normed[i]
                val cand2 = if (i + 1 < paras.size) norm(p.text + " " + paras[i + 1].text) else cand
                val r = maxOf(SequenceMatcher.ratio(target, cand), SequenceMatcher.ratio(target, cand2))
                if (r > bestR) { best = i; bestR = r }
            }
            if (best == null || bestR < 0.6) continue
            // the entry matched the title line, but the number line ("Chapter I", "IV") right above belongs to it
            if (best > 0 && best - 1 !in used) {
                val prev = paras[best - 1]
                val pt = stripTags(plainHeadingHtml(prev)).pyStrip()
                val lm = LABEL_RE.pyMatch(pt)
                val numberLine = NUM_ONLY_RE.pyMatch(pt) != null ||
                    (lm != null && lm.g("title")!!.isBlank() && normalizeNumber(lm.g("num")!!).isNotEmpty())
                if (numberLine && !prev.isImage && prev.short && prev.page == paras[best].page) best -= 1
            }
            hits++
            used.add(best)
            val level = if (hasParts && e.level == levels[0]) 1 else if (!hasParts || e.level == levels[1]) 2 else 3
            val h = parseHeading(paras, best, level)
            if (h.number.isEmpty() && norm(e.title).length > norm(h.title).length) {
                h.title = smartTitle(escapeHtml(e.title)) // the bookmark has the full title
            }
            heads.add(h)
        }
        if (hits < entries.size * 0.6) {
            report.add("The table of contents (bookmarks) matched only $hits/${entries.size} titles; using heuristics.")
            return emptyList()
        }
        report.add("Structure taken from the table of contents ($hits entries).")
        heads.sortBy { it.idx }
        return heads
    }

    // ------------------------------------------------------------------ assembly

    class NoteResolver(private val raw: Map<Pair<Int, String>, String>) {
        val notes = ArrayList<Note>()
        val used = HashSet<Pair<Int, String>>()

        fun resolve(html: String, page: Int, pages: Set<Int>): String = R_SUP_GROUP.replace(html) { m ->
            val marker = m.groupValues[1].pyStrip()
            for (pg in listOf(page) + pages.sorted()) {
                val key = pg to marker
                if (key in raw && key !in used) {
                    used.add(key)
                    val nid = notes.size + 1
                    notes.add(Note(id = nid, html = raw.getValue(key)))
                    return@replace "$NOTEREF_OPEN$nid$NOTEREF_CLOSE"
                }
            }
            "" // superscript with no matching note: drop it
        }

        companion object {
            private val R_SUP_GROUP = Regex("$SUP_OPEN([^$SUP_CLOSE]*)$SUP_CLOSE")
        }
    }

    /** `offset` is the global index of the first paragraph (subHeads uses global indices). */
    private fun blocks(paras: List<Para>, resolver: NoteResolver, subHeads: Set<Int>, offset: Int = 0): MutableList<Block> {
        val out = ArrayList<Block>()
        for ((k, p) in paras.withIndex()) {
            val i = k + offset
            if (p.isImage) {
                out.add(Block("figure", src = p.imageName, alt = "", page = p.page + 1)); continue
            }
            if (SCENE_BREAK.pyMatch(p.text) != null && p.text.pyStrip().length <= 15) {
                if (out.isNotEmpty() && out.last().kind != "break") out.add(Block("break", page = p.page + 1))
                continue
            }
            var h = resolver.resolve(p.html, p.page, p.pages())
            if (p.italic && !p.bold) h = "<i>$h</i>"
            out.add(
                when {
                    i in subHeads -> Block("heading", typogrify(smartTitle(plainHeadingHtml(p))), page = p.page + 1)
                    p.verse -> Block("verse", typogrify(h), page = p.page + 1, centered = p.centered)
                    p.quote -> Block("quote", typogrify(h), page = p.page + 1)
                    else -> Block("p", typogrify(h), page = p.page + 1)
                },
            )
        }
        return out
    }

    private val R_CONTENTS = rx("(table of )?contents|sum[aá]rio|[ií]ndice", ignoreCase = true)

    /** A printed table of contents at the end of the book (or of a section): "Contents" followed only by short lines. */
    private fun cutTrailingToc(body: List<Para>, report: MutableList<String>): List<Para> {
        for ((k, p) in body.withIndex()) {
            if (!p.isImage && R_CONTENTS.matches(p.text.pyStrip().pyRstrip(".:"))) {
                val rest = body.subList(k + 1, body.size)
                if (rest.filter { !it.isImage }.all { it.text.pySplit().size <= 12 }) {
                    report.add("Dropped a printed table of contents at the end (p. ${p.page + 1}, ${rest.size} lines).")
                    return body.subList(0, k)
                }
            }
        }
        return body
    }

    private val NAME_TITLES = setOf("Mr", "Mrs", "Dr", "St", "Sir", "Lady", "Lord", "Miss", "Mme", "Capt", "Col", "Prof")
    private val R_MID_SENTENCE_WORD = rx("(?<=[a-zà-ÿ,;:’’)] )([A-Za-zÀ-ÿ’']+)")

    /**
     * For each word, its most common spelling in mid-sentence (outside sentence starts and all-caps
     * passages): tells whether "FOSTER" should become "Foster" and "SQUAT" become "squat".
     */
    fun wordCasing(paras: List<Para>): Map<String, String> {
        val counts = HashMap<String, Counter<String>>()
        for (p in paras) {
            if (p.isImage || p.text.isUpperPy()) continue
            for (m in R_MID_SENTENCE_WORD.findAll(p.text)) {
                val w = m.groupValues[1]
                val form = when {
                    w.isUpperPy() && w.length > 1 -> "upper"
                    w[0].isUpperCase() -> "title"
                    else -> "lower"
                }
                counts.getOrPut(w.lowercase()) { Counter() }.add(form)
            }
        }
        return counts.mapValues { it.value.mostCommon()!! }
    }

    private val R_SPLIT_WS_KEEP = rx("(\\s+)")
    private val R_NON_LETTERS = rx("[^A-Za-zÀ-ÿ]")
    private val R_CAPS_DASH = rx("^(.*?[A-ZÀ-Ý])([-—–])([a-zà-ÿ].*)$")
    private val R_NON_UPPER = rx("[^A-ZÀ-Ý]")

    /**
     * Chapter openings in typographic all caps ("A SQUAT grey building", "THE Park Lane", "BY EIGHT
     * O’CLOCK the") go back to normal, as in SE: emphasizing the first line is the CSS's job. Each
     * word's spelling comes from the rest of the book (proper names keep their capital).
     */
    fun decapOpening(html: String, casing: Map<String, String>): String {
        val cut = html.indexOf('<')
        val head = if (cut < 0) html else html.substring(0, cut)
        val tail = if (cut < 0) "" else html.substring(cut)
        val tokens = splitKeep(R_SPLIT_WS_KEEP, head)
        val out = ArrayList<String>()
        var nWords = 0
        var strong = false
        var stopped = false
        for (tok in tokens) {
            if (stopped || tok.isBlank()) { out.add(tok); continue }
            val letters = R_NON_LETTERS.replace(tok, "")
            val m = R_CAPS_DASH.pyMatch(tok) // "SCIENCE-you"
            if (letters.isNotEmpty() && letters.isUpperPy()) {
                out.add(recase(tok, casing, first = nWords == 0))
                strong = strong || letters.count { it.isUpperCase() } >= 2
                nWords++
                continue
            }
            if (m != null && m.groupValues[1].uppercase() == m.groupValues[1]) {
                out.add(recase(m.groupValues[1], casing, first = nWords == 0) + m.groupValues[2] + m.groupValues[3])
                strong = strong || R_NON_UPPER.replace(m.groupValues[1], "").length >= 2
                nWords++
            }
            stopped = true
            if (!(m != null && out.last() != tok)) out.add(tok)
        }
        if (!stopped || !strong) return html // whole paragraph in caps (a sign, a letter) or no real caps
        return out.joinToString("") + tail
    }

    private val R_EDGE_NON_LETTERS = rx("^[^A-Za-zÀ-ÿ]+|[^A-Za-zÀ-ÿ]+$")
    private val R_I_CONTRACTION = rx("I[’']\\w+")

    private fun recase(word: String, casing: Map<String, String>, first: Boolean): String {
        val core = R_EDGE_NON_LETTERS.replace(word, "")
        if (core.isEmpty() || core == "I" || core == "O" || R_I_CONTRACTION.matches(core)) return word // I, I’M, I’LL
        val key = core.lowercase()
        val form = casing[key] ?: "lower"
        val new = when {
            core.pyRstrip(".").pyCapitalize() in NAME_TITLES || form == "title" || first -> key[0].uppercase() + key.substring(1)
            form == "upper" -> core
            else -> key
        }
        return word.replaceFirst(core, new)
    }

    fun splitKeep(re: Regex, s: String): List<String> {
        val out = ArrayList<String>()
        var last = 0
        for (m in re.findAll(s)) { out.add(s.substring(last, m.range.first)); out.add(m.value); last = m.range.last + 1 }
        out.add(s.substring(last))
        return out
    }

    fun assemble(paras: List<Para>, heads: List<Heading>, cl: Cleaned, meta: MutableMap<String, String>, report: MutableList<String>): Book {
        val book = Book()
        val resolver = NoteResolver(cl.notes)
        val topHeads = heads.filter { it.level <= 2 }
        val casing = wordCasing(paras)
        val subIdx = heads.filter { it.level == 3 }.map { it.idx }.toSet()

        // content before the first heading (title page, copyright, printed contents...)
        val first = topHeads.firstOrNull()?.idx ?: paras.size
        val front = paras.subList(0, first)
        val frontWords = front.filter { !it.isImage }.sumOf { it.text.pySplit().size }
        if (front.isNotEmpty()) {
            guessTitleAuthor(front, cl.bodySize, meta)
            if (frontWords > 400 && topHeads.isNotEmpty()) {
                book.sections.add(Section(kind = "preface", title = "", page = front[0].page + 1, blocks = blocks(front, resolver, subIdx, 0)))
                report.add("Text before the first chapter ($frontWords words) became an untitled section (edit book.json if it is a title or copyright page).")
            } else if (frontWords > 0) {
                report.add(
                    "Replaced the source opening material ($frontWords words) with the edition's front matter. Source begins: “" +
                        front.filter { it.text.isNotEmpty() }.joinToString(" ") { it.text }.take(160) + "…”",
                )
            }
        }
        if (topHeads.isEmpty()) book.sections.add(Section(kind = "chapter", title = "", blocks = blocks(paras, resolver, subIdx)))

        var currentPart: Section? = null
        for ((n, h) in topHeads.withIndex()) {
            val end = if (n + 1 < topHeads.size) topHeads[n + 1].idx else paras.size
            val start = minOf(h.idx + h.consumed, end)
            var body = cutTrailingToc(paras.subList(start, end), report)
            if (body.isNotEmpty() && !body[0].isImage) {
                val fixed = decapOpening(body[0].html, casing)
                if (fixed != body[0].html) body = listOf(body[0].copy(html = fixed, text = stripTags(fixed))) + body.drop(1)
            }
            val rawTitle = stripTags(paras[h.idx].text).pyStrip()
            if (h.kind == "drop" || DROP.pyMatch(rawTitle.pyRstrip(".:")) != null) {
                val words = body.sumOf { it.text.pySplit().size }
                report.add("Dropped section: “$rawTitle” ($words words) on p. ${paras[h.idx].page + 1}.")
                continue
            }
            val sec = Section(kind = h.kind, label = h.label, number = h.number, title = typogrify(h.title),
                page = paras[h.idx].page + 1, blocks = blocks(body, resolver, subIdx, start))
            if (h.level == 1 && h.kind in setOf("part", "chapter")) {
                currentPart = sec
                sec.kind = "part"
                book.sections.add(sec) // text between the part title and its first chapter stays in the part
            } else if (currentPart != null && sec.kind in setOf("chapter", "interlude")) {
                currentPart.children.add(sec)
            } else {
                if (sec.kind !in setOf("chapter", "interlude")) currentPart = null // a special section ends the current part
                book.sections.add(sec)
            }
        }

        book.notes = resolver.notes
        val unused = cl.notes.size - resolver.used.size
        if (unused > 0) report.add("$unused footnote(s) with no matching reference in the text were ignored.")
        book.title = meta["title"]?.ifEmpty { null } ?: "Untitled"
        book.author = meta["author"]?.ifEmpty { null } ?: "Unknown"
        book.firstPublication = meta["first_publication"].orEmpty()
        return book
    }

    private val R_URL = rx("https?://|www\\.|@")
    private val R_BY_NAME = rx("^by\\s+(.+)$", ignoreCase = true)
    private val R_YEAR = rx("\\b(1[5-9]\\d\\d|20\\d\\d)\\b")
    private const val MONTHS = "jan|feb|fev|mar|apr|abr|may|mai|jun|jul|aug|ago|sep|set|oct|out|nov|dec|dez"
    private val R_FULL_DATE = rx("\\b\\d{1,2}\\s*(de\\s+)?($MONTHS)\\w*|($MONTHS)\\w*\\.?\\s+\\d{1,2},", ignoreCase = true)
    private val R_PUB_LINE = rx("©|copyright|publish|edition|edição|printed|impresso|:.*,\\s*\\d{4}", ignoreCase = true)
    private val R_FIRST_PUB = rx("^(?:(?:first|originally) published|publicad[oa] (?:originalmente|pela primeira vez|por primera vez))\\b", ignoreCase = true)
    private val R_BY_START = rx("^(by|por)\\s", ignoreCase = true)

    /** With no metadata, the biggest text on the first pages is the title; "by X" is the author. */
    fun guessTitleAuthor(front: List<Para>, body: Double, meta: MutableMap<String, String>) {
        val firstPages = front.filter { it.page <= 3 && !it.isImage && it.text.isNotEmpty() }
        if (firstPages.isEmpty()) return
        val publication = firstPages.firstOrNull { p ->
            p.text.length <= 300 && R_FIRST_PUB.pyMatch(p.text) != null && R_YEAR.containsMatchIn(p.text)
        }?.text
        if (publication != null) {
            meta["first_publication"] = publication
            if (meta["year"].isNullOrEmpty()) R_YEAR.find(publication)?.let { meta["year"] = it.value }
        }
        if (meta["title"].isNullOrEmpty()) {
            val cands = firstPages.filter {
                R_BY_START.pyMatch(it.text.pyStrip()) == null && DROP.pyMatch(norm(it.text)) == null &&
                    R_FIRST_PUB.pyMatch(it.text) == null && !it.verse && R_URL.find(it.text) == null && it.text.pySplit().size <= 20
            }
            if (cands.isNotEmpty()) {
                val top = cands.maxOf { it.size }
                val biggest = cands.first { it.size == top } // the first of the biggest
                if (biggest.size > body * 1.2) meta["title"] = smartTitle(stripTags(biggest.text))
            }
        }
        if (meta["year"].isNullOrEmpty()) {
            // publication year: copyright/publisher line; full dates are usually the scan date, not the work's
            val scored = ArrayList<Pair<Int, String>>()
            for (p in firstPages) {
                val t = p.text
                val m = R_YEAR.find(t) ?: continue
                if (R_FULL_DATE.find(t) != null) continue
                scored.add((if (R_PUB_LINE.find(t) != null) 2 else 1) to m.groupValues[1])
            }
            if (scored.isNotEmpty()) meta["year"] = scored.maxBy { it.first }.second
        }
        if (meta["author"].isNullOrEmpty()) {
            for (p in firstPages) {
                val m = R_BY_NAME.pyMatch(p.text.pyStrip()) ?: continue
                meta["author"] = smartTitle(m.groupValues[1].pyStrip().pyRstrip("."))
                break
            }
        }
    }

    fun buildBook(cl: Cleaned, outline: List<OutlineEntry>, meta: MutableMap<String, String>, report: MutableList<String>): Book =
        assemble(cl.paras, detectHeadings(cl.paras, cl.bodySize, outline, report), cl, meta, report)
}
