package io.github.archydre.colophon.core.text

import io.github.archydre.colophon.core.util.pyMatch
import io.github.archydre.colophon.core.util.pyStrip
import io.github.archydre.colophon.core.util.rx
import io.github.archydre.colophon.core.util.isUpperPy

/**
 * Standard Ebooks–style typography (SE Manual of Style, ch. 8), applied to inline HTML.
 *
 * Only the text between tags changes, but the character context crosses tags (so `<i>"Hello"</i>`
 * gets the right quotes):
 * - curly quotes and apostrophes;
 * - em dash without spaces, preceded by a word joiner (U+2060);
 * - en dash in number ranges;
 * - ellipses as "…" with a hair space before when they follow a word;
 * - `<abbr>` on name titles (Mr., Dr.) followed by a no-break space;
 * - hair space between consecutive nested quotes.
 */
object Typogrify {
    const val WJ = "⁠"
    const val NBSP = " "
    const val HAIR = " "

    val TAG_RE = Regex("(<[^>]+>)")

    private val NAME_TITLES = listOf(
        "Mr", "Mrs", "Messrs", "Mssrs", "Dr", "Drs", "Prof", "Rev", "Revd", "Capt", "Col", "Gen", "Lt",
        "Sgt", "Hon", "Gov", "Supt", "Insp", "Fr", "Mme", "Mlle", "Esq", "Jr", "Sr", "Bros",
    )
    private val OPEN_CONTEXT: Set<Char> = (" \t\n" + NBSP + "([{—–‘“" + HAIR + WJ + "-/").toSet()

    /** Common leading apostrophes in English ('tis, 'em, '90s...). */
    private val ELISIONS =
        rx("^(?:tis|twas|twere|twill|em|n|cause|bout|neath|round|til|till|ere|e|im|er|ow|ave|appen|ad|\\d\\d)s?\\b", ignoreCase = true)

    /** Python's `re.split` with one capturing group: text and tags alternate, starting with text. */
    fun splitTags(html: String): MutableList<String> {
        val out = mutableListOf<String>()
        var last = 0
        for (m in TAG_RE.findAll(html)) {
            out.add(html.substring(last, m.range.first))
            out.add(m.value)
            last = m.range.last + 1
        }
        out.add(html.substring(last))
        return out
    }

    private fun smartQuotes(segments: List<String>): List<String> {
        var prev = ' '
        val out = ArrayList<String>(segments.size)
        for (seg in segments) {
            if (seg.startsWith("<")) {
                out.add(seg); continue
            }
            val chars = seg.toCharArray()
            for (i in chars.indices) {
                when (chars[i]) {
                    '"' -> chars[i] = if (prev in OPEN_CONTEXT) '“' else '”'
                    '\'' -> chars[i] = if (prev in OPEN_CONTEXT) {
                        val rest = String(chars, i + 1, minOf(7, chars.size - i - 1))
                        if (ELISIONS.pyMatch(rest) != null) '’' else '‘'
                    } else '’'
                    '`' -> chars[i] = '‘'
                }
                prev = chars[i]
            }
            out.add(String(chars))
        }
        return out
    }

    private val R_WS = rx("[ \\t\\r\\n]+")
    private val R_ELLIPSIS = rx("\\.\\s?\\.\\s?\\.")
    private val R_DDASH = rx("\\s*---?\\s*")
    private val R_SPACED_HYPHEN = rx("(?<=\\w) - (?=\\w)")
    private val R_SPACED_DASH = rx("\\s+[–—]\\s+")
    private val R_SPACE_BEFORE_DASH = rx("\\s+—")
    private val R_SPACE_AFTER_DASH = rx("—\\s+(?=[\\w‘“])")
    private val R_RANGE = rx("(?<=\\d)-(?=\\d)")
    private val R_SPACE_PUNCT = rx(" +([,.;:!?])")

    private fun textRules(t0: String): String {
        var t = t0.replace("­", "").replace("―", "—")
        t = R_WS.replace(t, " ")
        t = R_ELLIPSIS.replace(t, "…")
        t = R_DDASH.replace(t, "—")
        t = R_SPACED_HYPHEN.replace(t, "—")
        t = R_SPACED_DASH.replace(t, "—")
        t = R_SPACE_BEFORE_DASH.replace(t, "—")
        t = R_SPACE_AFTER_DASH.replace(t, "—")
        t = R_RANGE.replace(t, "–")
        t = R_SPACE_PUNCT.replace(t) { it.groupValues[1] }
        return t
    }

    private val R_ABBR_TITLE = rx("\\b(" + NAME_TITLES.joinToString("|") + ")\\.(\\s+|" + NBSP + ")?")
    private val R_ABBR_LATIN = rx("\\b(etc|i\\.e|e\\.g|viz|cf|vs)\\.")
    private val R_ABBR_TIME = rx("\\b([AP])\\.\\s?M\\.")

    private fun abbr(html: String): String {
        val parts = splitTags(html)
        var insideAbbr = false
        for (i in parts.indices) {
            val p = parts[i]
            if (p.startsWith("<")) {
                if (p.startsWith("<abbr")) insideAbbr = true
                else if (p.startsWith("</abbr")) insideAbbr = false
                continue
            }
            if (!insideAbbr) {
                var q = R_ABBR_TITLE.replace(p) { m ->
                    val space = if (m.groups[2] != null) NBSP else ""
                    "<abbr epub:type=\"z3998:name-title\">${m.groupValues[1]}.</abbr>$space"
                }
                q = R_ABBR_LATIN.replace(q) { "<abbr>${it.groupValues[1]}.</abbr>" }
                q = R_ABBR_TIME.replace(q) { "<abbr>${it.groupValues[1].lowercase()}.m.</abbr>" }
                parts[i] = q
            }
        }
        return parts.joinToString("")
    }

    private val R_WJ_DASH = Regex("$WJ?—")
    private val R_NESTED_OPEN = Regex("([“‘])[    ]([“‘’])")
    private val R_NESTED_CLOSE = Regex("([”’])[   ]([”])")
    private val R_DQ_SQ = Regex("“([‘’])")
    private val R_SQ_DQ = Regex("‘([“])")
    private val R_CLOSE_CLOSE = Regex("([”’])([”’])")
    private val R_ELLIPSIS_SPACE = rx("(?<=[^\\s“‘(\\[$WJ$HAIR])[ $HAIR$WJ]*…")
    private val R_MULTISPACE = Regex(" {2,}")

    fun typogrify(html: String): String {
        if (html.isEmpty()) return html
        val segs = splitTags(html).map { if (it.startsWith("<")) it else textRules(it) }
        var out = smartQuotes(segs).joinToString("")
        out = R_WJ_DASH.replace(out, "$WJ—")
        out = R_NESTED_OPEN.replace(out) { it.groupValues[1] + it.groupValues[2] }
        out = R_NESTED_CLOSE.replace(out) { it.groupValues[1] + it.groupValues[2] }
        out = R_DQ_SQ.replace(out) { "“$HAIR" + it.groupValues[1] }
        out = R_SQ_DQ.replace(out) { "‘$HAIR" + it.groupValues[1] }
        out = R_CLOSE_CLOSE.replace(out) { it.groupValues[1] + HAIR + it.groupValues[2] }
        out = R_ELLIPSIS_SPACE.replace(out, "$WJ$HAIR$WJ…")
        out = abbr(out)
        out = R_MULTISPACE.replace(out, " ")
        return out.pyStrip()
    }

    private val SMALL_WORDS = setOf(
        "a", "an", "the", "and", "but", "or", "nor", "for", "so", "yet", "at", "by", "in", "of", "on", "to",
        "up", "as", "from", "into", "with", "over",
        // Portuguese/Spanish, for all-caps titles in those languages
        "de", "da", "do", "das", "dos", "e", "em", "no", "na", "nos", "nas", "o", "os", "um", "uma", "por",
        "para", "com", "del", "la", "las", "el", "los", "y",
    )
    private val R_ROMAN_WORD = Regex("[IVXLCDM]+[.:]?")
    private val R_NON_ASCII_LETTER = Regex("[^A-Za-z]")
    private val R_SPLIT_WS = rx("(\\s+)")
    private val R_FIRST_LOWER = Regex("\\p{Ll}")

    /** All-caps titles become Title Case (SE never uses all caps in titles). */
    fun smartTitle(text: String): String {
        val letters = R_NON_ASCII_LETTER.replace(TAG_STRIP.replace(text, ""), "")
        if (letters.length < 3 || !letters.isUpperPy()) return text
        val parts = splitTags(text)
        var first = true
        for (i in parts.indices) {
            val p = parts[i]
            if (p.startsWith("<")) continue
            val words = splitKeepingWhitespace(p)
            for (j in words.indices) {
                val w = words[j]
                if (w.isBlank()) continue
                val lw = w.lowercase()
                words[j] = when {
                    R_ROMAN_WORD.matches(w) -> w
                    !first && lw in SMALL_WORDS -> lw
                    else -> R_FIRST_LOWER.find(lw)?.let { lw.replaceRange(it.range, it.value.uppercase()) } ?: lw
                }
                first = false
            }
            parts[i] = words.joinToString("")
        }
        return parts.joinToString("")
    }

    private val TAG_STRIP = Regex("<[^>]+>")

    private fun splitKeepingWhitespace(s: String): MutableList<String> {
        val out = mutableListOf<String>()
        var last = 0
        for (m in R_SPLIT_WS.findAll(s)) {
            out.add(s.substring(last, m.range.first)); out.add(m.value); last = m.range.last + 1
        }
        out.add(s.substring(last))
        return out
    }
}
