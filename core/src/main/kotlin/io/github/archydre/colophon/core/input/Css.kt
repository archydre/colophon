package io.github.archydre.colophon.core.input

import org.jsoup.nodes.Element
import java.util.IdentityHashMap

/**
 * Just enough CSS to read an ebook's styling: rules whose last compound selector is `tag`, `.class`,
 * `tag.class` or `#id` (ancestors are ignored), later rules win, inline styles win over rules.
 * Resolves the properties that matter for structure: size, weight, style, alignment, spacing, breaks.
 */
class Css(sheets: List<String>) {
    private class Compound(val tag: String?, val classes: List<String>, val id: String?, val attrs: List<Triple<String, String, String>>) {
        fun matches(e: Element): Boolean {
            if (tag != null && tag != e.tagName().lowercase().substringAfter(':')) return false
            if (id != null && id != e.id()) return false
            if (classes.isNotEmpty() && !e.classNames().containsAll(classes)) return false
            for ((name, op, value) in attrs) {
                val v = e.attr(name.replace('|', ':')).ifEmpty { if (e.hasAttr(name.replace('|', ':'))) "" else return false }
                when (op) {
                    "~=" -> if (value !in v.split(' ')) return false
                    "=" -> if (v != value) return false
                    "^=" -> if (!v.startsWith(value)) return false
                    "*=" -> if (value !in v) return false
                }
            }
            return true
        }
    }

    /** A selector: compounds from the outermost ancestor to the element; `child` marks `>` links. */
    private class Rule(val parts: List<Compound>, val child: List<Boolean>, val decls: Map<String, String>) {
        fun matches(e: Element): Boolean {
            if (!parts.last().matches(e)) return false
            var cur: Element? = e.parent()
            for (k in parts.size - 2 downTo 0) {
                if (child[k + 1]) {
                    if (cur == null || !parts[k].matches(cur)) return false
                    cur = cur.parent()
                } else {
                    while (cur != null && !parts[k].matches(cur)) cur = cur.parent()
                    if (cur == null) return false
                    cur = cur.parent()
                }
            }
            return true
        }
    }

    private val rules = ArrayList<Rule>()

    init {
        for (sheet in sheets) {
            val css = COMMENT.replace(sheet, "")
            for (m in RULE.findAll(stripAtBlocks(css))) {
                val decls = parseDecls(m.groupValues[2])
                if (decls.isEmpty()) continue
                for (sel0 in m.groupValues[1].split(",")) parseSelector(sel0.trim())?.let { (parts, child) -> rules.add(Rule(parts, child, decls)) }
            }
        }
    }

    private fun parseSelector(sel: String): Pair<List<Compound>, List<Boolean>>? {
        if (sel.isEmpty() || ':' in sel.replace("epub|", "").replace(Regex("\\[[^\\]]*\\]"), "")) return null // pseudo-classes: skip the rule
        val tokens = Regex("\\s*([>+~])\\s*|\\s+").split(sel.trim()).filter { it.isNotEmpty() }
        val seps = Regex("\\s*([>+~])\\s*|\\s+").findAll(sel.trim()).map { it.value.trim() }.toList()
        if (seps.any { it == "+" || it == "~" }) return null // sibling combinators: skip
        val parts = tokens.map { t ->
            val cm = COMPOUND.matchEntire(t) ?: return null
            val tag = cm.groupValues[1].lowercase().ifEmpty { null }?.takeIf { it != "*" }
            val id = cm.groupValues[2].ifEmpty { null }?.substring(1)
            val classes = Regex("\\.([\\w-]+)").findAll(cm.groupValues[3]).map { it.groupValues[1] }.toList()
            val attrs = ATTR.findAll(cm.groupValues[4]).map { Triple(it.groupValues[1], it.groupValues[2], it.groupValues[3]) }.toList()
            Compound(tag, classes, id, attrs)
        }
        if (parts.isEmpty()) return null
        val child = listOf(false) + seps.map { it == ">" }
        return parts to child
    }

    /** Media queries etc.: keep their inner rules (Kindle/print media blocks still describe the book). */
    private fun stripAtBlocks(css: String): String = Regex("@(media|supports)[^\\{]*\\{").replace(css, "").let { s ->
        Regex("@(font-face|page)[^\\{]*\\{[^\\}]*\\}").replace(s, "")
    }

    data class Style(
        val size: Double, // relative to the root (1.0 = body text)
        val bold: Boolean,
        val italic: Boolean,
        val align: String,
        val marginTopEm: Double,
        val breakBefore: Boolean,
        val hidden: Boolean,
        val indentEm: Double,
    )

    private val cache = IdentityHashMap<Element, Style>()

    fun declared(e: Element): Map<String, String> {
        val out = HashMap<String, String>()
        for (r in rules) if (r.matches(e)) out.putAll(r.decls)
        e.attr("style").takeIf { it.isNotBlank() }?.let { out.putAll(parseDecls(it)) }
        return out
    }

    fun style(e: Element): Style = cache[e] ?: compute(e).also { cache[e] = it }

    private fun compute(e: Element): Style {
        val parent = e.parent()?.let { if (it.tagName() == "#root") null else style(it) }
            ?: Style(1.0, false, false, "left", 0.0, false, false, 1.0)
        val tag = e.tagName().lowercase().substringAfter(':')
        val d = declared(e)
        var size = parent.size * (UA_SIZE[tag] ?: 1.0)
        if (tag == "font") e.attr("size").trim().takeIf { it.isNotEmpty() }?.let { size = parent.size * fontTagSize(it) }
        d["font-size"]?.let { size = parent.size * fontSize(it) }
        var bold = parent.bold || tag in UA_BOLD
        d["font-weight"]?.let { w -> bold = w.startsWith("bold") || (w.toIntOrNull() ?: 400) >= 600 || (w == "bolder") }
        var italic = parent.italic || tag in UA_ITALIC
        d["font-style"]?.let { italic = it.startsWith("italic") || it.startsWith("oblique") }
        val align = d["text-align"]?.lowercase()?.trim() ?: e.attr("align").lowercase().ifEmpty { null }
            ?: if (tag == "center") "center" else parent.align
        val font = d["font"]
        if (font != null) {
            if ("bold" in font) bold = true
            if ("italic" in font) italic = true
        }
        val mt = (d["margin-top"] ?: d["margin"]?.trim()?.split(Regex("\\s+"))?.firstOrNull() ?: e.attr("height").ifEmpty { null })
            ?.let { length(it, size) } ?: 0.0
        val brk = listOf("page-break-before", "break-before").any { d[it]?.let { v -> v.startsWith("always") || v == "page" || v == "left" || v == "right" } == true }
        val hidden = d["display"]?.trim() == "none" || d["visibility"]?.trim() == "hidden"
        val indent = d["text-indent"]?.let { length(it, size) } ?: parent.indentEm
        return Style(size, bold, italic, align, mt, brk, hidden, indent)
    }

    companion object {
        private val COMMENT = Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL)
        private val RULE = Regex("([^\\{\\}@;]+)\\{([^\\{\\}]*)\\}")
        private val COMPOUND = Regex("([a-zA-Z0-9*|]*)(#[\\w-]+)?((?:\\.[\\w-]+)*)((?:\\[[^\\]]+\\])*)")
        private val ATTR = Regex("\\[([\\w|:-]+)(?:([~^*]?=)\"?([^\"\\]]*)\"?)?\\]")

        val UA_SIZE = mapOf("h1" to 2.0, "h2" to 1.5, "h3" to 1.17, "h4" to 1.0, "h5" to 0.83, "h6" to 0.67, "small" to 0.83, "big" to 1.17, "sup" to 0.83, "sub" to 0.83)
        val UA_BOLD = setOf("h1", "h2", "h3", "h4", "h5", "h6", "b", "strong", "th")
        val UA_ITALIC = setOf("i", "em", "cite", "var", "dfn", "address")

        /** Old HTML `<font size="5">` / `size="+1"` (Mobipocket markup). */
        fun fontTagSize(v: String): Double {
            val n = when {
                v.startsWith("+") -> 3 + (v.drop(1).toIntOrNull() ?: 0)
                v.startsWith("-") -> 3 - (v.drop(1).toIntOrNull() ?: 0)
                else -> v.toIntOrNull() ?: 3
            }
            return mapOf(1 to 0.63, 2 to 0.82, 3 to 1.0, 4 to 1.13, 5 to 1.5, 6 to 2.0, 7 to 3.0)[n.coerceIn(1, 7)]!!
        }

        fun parseDecls(s: String): Map<String, String> {
            val out = HashMap<String, String>()
            for (d in s.split(';')) {
                val i = d.indexOf(':')
                if (i <= 0) continue
                out[d.substring(0, i).trim().lowercase()] = d.substring(i + 1).replace("!important", "").trim().lowercase()
            }
            return out
        }

        fun fontSize(v: String): Double {
            val s = v.trim()
            KEYWORDS[s]?.let { return it }
            return length(s, 1.0)?.takeIf { it > 0.2 && it < 6 } ?: 1.0
        }

        private val KEYWORDS = mapOf(
            "xx-small" to 0.6, "x-small" to 0.75, "small" to 0.89, "medium" to 1.0, "large" to 1.2, "x-large" to 1.5,
            "xx-large" to 2.0, "xxx-large" to 3.0, "smaller" to 0.83, "larger" to 1.2, "inherit" to 1.0,
        )
        private val LEN = Regex("(-?[\\d.]+)\\s*(em|rem|%|pt|px|ex)?")

        /** A length in em (relative to the element's own font size for margins). */
        fun length(v: String, @Suppress("UNUSED_PARAMETER") size: Double): Double? {
            val m = LEN.matchEntire(v.trim()) ?: return if (v.trim() == "0") 0.0 else null
            val n = m.groupValues[1].toDoubleOrNull() ?: return null
            return when (m.groupValues[2]) {
                "em", "rem" -> n
                "%" -> n / 100
                "pt" -> n / 12
                "px" -> n / 16
                "ex" -> n / 2
                else -> if (n == 0.0) 0.0 else n / 16
            }
        }
    }
}
