package io.github.archydre.colophon.core.epub

import io.github.archydre.colophon.core.cover.Cover
import io.github.archydre.colophon.core.image.ImageCodec
import io.github.archydre.colophon.core.util.pySplit
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode

/**
 * The "compatible" EPUB, derived from the advanced tree with the same transformations SE applies
 * between `_advanced.epub` and `.epub`:
 * - SVG → PNG 1x/2x with srcset; cover → cover.jpg;
 * - modern selectors → classes (`[epub|type~="x"]` → `.epub-type-contains-word-x`, `:has(h2)` →
 *   `.has-h2`, `:nth-child(n)` → `.nth-child-n`, `:first-child` → `.first-child`...), with the matching
 *   classes written into the XHTML;
 * - margin/padding shorthands expanded; -webkit-/-moz-/adobe- prefixes and page-break-*;
 * - word joiner (U+2060) → U+FEFF, which older readers understand.
 */
object Compat {
    fun classForWord(word: String): String =
        "epub-type-contains-word-" + Regex("[^a-z0-9]+").replace(word.lowercase(), "-").trim('-')

    // ------------------------------------------------------------------ CSS

    private fun expandBox(prop: String, value0: String): List<Pair<String, String>> {
        var value = value0
        var important = ""
        if ("!important" in value) { value = value.replace("!important", "").trim(); important = " !important" }
        val v = value.pySplit()
        val (t, r, b, l) = when (v.size) {
            1 -> listOf(v[0], v[0], v[0], v[0])
            2 -> listOf(v[0], v[1], v[0], v[1])
            3 -> listOf(v[0], v[1], v[2], v[1])
            4 -> v
            else -> return listOf(prop to value + important)
        }
        return listOf("$prop-top" to t + important, "$prop-right" to r + important, "$prop-bottom" to b + important, "$prop-left" to l + important)
    }

    private fun compatDecls(body: String): String {
        val out = ArrayList<Pair<String, String>>()
        for (decl in body.split(";").map { it.trim() }.filter { it.isNotEmpty() }) {
            if (':' !in decl) continue
            val prop = decl.substringBefore(':').trim()
            val value = decl.substringAfter(':').trim()
            when {
                prop == "margin" || prop == "padding" -> out.addAll(expandBox(prop, value))
                prop == "hyphens" -> out += listOf("adobe-hyphenate" to (if (value == "none") "none" else "auto"),
                    "-webkit-hyphens" to value, "-moz-hyphens" to value, prop to value)
                prop in setOf("break-after", "break-before", "break-inside") -> {
                    out.add(prop to value)
                    mapOf("avoid" to "avoid", "page" to "always", "right" to "right", "left" to "left")[value]?.let { out.add("page-$prop" to it) }
                }
                else -> out.add(prop to value)
            }
        }
        return out.joinToString("") { (p, v) -> "\t$p: $v;\n" }
    }

    private val PSEUDOS = Regex(
        ":(first-child|last-child|nth-child\\((\\d+)\\)|nth-last-child\\((\\d+)\\)|nth-of-type\\((\\d+)\\)|" +
            "first-of-type|last-of-type|has\\(\\s*>?\\s*([a-z0-9]+)\\s*\\))",
    )
    private val ETYPE_SEL = Regex("\\[epub\\|type~=\"([^\"]+)\"\\]")

    private fun pseudoClass(m: MatchResult): String {
        val name = m.groupValues[1]
        return when {
            name.startsWith("nth-child") -> ".nth-child-${m.groupValues[2]}"
            name.startsWith("nth-last-child") -> ".nth-last-child-${m.groupValues[3]}"
            name.startsWith("nth-of-type") -> ".nth-of-type-${m.groupValues[4]}"
            name.startsWith("has") -> ".has-${m.groupValues[5]}"
            else -> ".$name"
        }
    }

    /** The compatible CSS, plus the pseudo-classes that must become classes in the XHTML. */
    fun compatCss(css: String): Pair<String, Set<String>> {
        val needed = HashSet<String>()
        fun sel(s: String): String {
            for (m in PSEUDOS.findAll(s)) needed.add(pseudoClass(m).substring(1))
            val s2 = PSEUDOS.replace(s) { pseudoClass(it) }
            return ETYPE_SEL.replace(s2) { "." + classForWord(it.groupValues[1]) }
        }

        fun block(i0: Int, depth: Int): Pair<String, Int> {
            var i = i0
            val out = StringBuilder()
            val ind = "\t".repeat(depth)
            while (i < css.length) {
                while (i < css.length && css[i].isWhitespace()) i++
                if (i >= css.length) break
                if (css.startsWith("/*", i)) {
                    val j = css.indexOf("*/", i) + 2
                    out.append(ind).append(css, i, j).append("\n\n")
                    i = j; continue
                }
                if (css[i] == '}') return out.toString() to i + 1
                val brace = css.indexOf('{', i)
                val semi = css.indexOf(';', i)
                if (css[i] == '@' && semi != -1 && (brace == -1 || semi < brace)) { i = semi + 1; continue } // @charset/@namespace: re-added at the top
                val prelude = css.substring(i, brace).pySplit().joinToString(" ")
                if (prelude.startsWith("@media") || prelude.startsWith("@supports") || prelude.startsWith("@layer")) {
                    val (inner, ni) = block(brace + 1, depth + 1)
                    out.append(ind).append(prelude).append("{\n").append(inner).append(ind).append("}\n\n")
                    i = ni; continue
                }
                val end = css.indexOf('}', brace)
                var decls = compatDecls(css.substring(brace + 1, end)).replace("\n\t", "\n\t$ind")
                decls = if (decls.isNotEmpty()) "\t" + ind + decls.substring(1) else ""
                val selectors = prelude.split(",").joinToString(",\n") { ind + sel(it.trim()) }
                out.append(selectors).append("{\n").append(decls).append(ind).append("}\n\n")
                i = end + 1
            }
            return out.toString() to i
        }

        val (body, _) = block(0, 0)
        return "@charset \"utf-8\";\n@namespace epub \"http://www.idpf.org/2007/ops\";\n\n" + body.trimEnd() + "\n" to needed
    }

    // ------------------------------------------------------------------ XHTML

    private fun addClass(el: Element, cls: String) {
        val cur = el.attr("class").pySplit().toMutableList()
        if (cls !in cur) cur.add(cls)
        el.attr("class", cur.joinToString(" "))
    }

    fun compatXhtml(data: ByteArray, needed: Set<String>, pngNames: Map<String, Pair<String, String>>): ByteArray {
        val doc = Xml.parse(data.toString(Charsets.UTF_8))
        val root = doc.children().first() ?: return data
        for (el in root.getAllElements()) {
            el.attr("epub:type").takeIf { it.isNotEmpty() }?.pySplit()?.forEach { addClass(el, classForWord(it)) }
            val parent = el.parent()
            if (parent != null && parent !== doc && el.tagName() !in setOf("html", "head", "body")) {
                val sibs = parent.children()
                val i = sibs.indexOf(el)
                val same = sibs.filter { it.tagName() == el.tagName() }
                val j = same.indexOf(el)
                if ("first-child" in needed && i == 0) addClass(el, "first-child")
                if ("last-child" in needed && i == sibs.size - 1) addClass(el, "last-child")
                if ("nth-child-${i + 1}" in needed) addClass(el, "nth-child-${i + 1}")
                if ("nth-last-child-${sibs.size - i}" in needed) addClass(el, "nth-last-child-${sibs.size - i}")
                if ("nth-of-type-${j + 1}" in needed) addClass(el, "nth-of-type-${j + 1}")
                if ("first-of-type" in needed && j == 0) addClass(el, "first-of-type")
                if ("last-of-type" in needed && j == same.size - 1) addClass(el, "last-of-type")
            }
            for (n in needed) if (n.startsWith("has-") && el.getElementsByTag(n.substring(4)).any { it !== el }) addClass(el, n)
            if (el.tagName() == "img") { // SVG images → PNG with a 2x srcset
                val src = el.attr("src")
                for ((svg, pngs) in pngNames) if (src.endsWith(svg)) {
                    val base = src.removeSuffix(svg)
                    el.attr("src", base + pngs.first)
                    el.attr("srcset", "${base}${pngs.second} 2x, ${base}${pngs.first} 1x")
                }
            }
        }
        replaceText(root)
        return Xml.document(doc).toByteArray()
    }

    private fun replaceText(e: Element) {
        for (n in e.childNodes()) {
            if (n is TextNode) { val w = n.wholeText; if ('⁠' in w) n.text(w.replace('⁠', '﻿')) }
            else if (n is Element) replaceText(n)
        }
    }

    fun build(tree: EpubTree, codec: ImageCodec): EpubTree {
        val files = LinkedHashMap<String, ByteArray>()
        val needed = HashSet<String>()
        for ((path, data) in tree.files) if (path.endsWith(".css")) {
            val (css, n) = compatCss(data.toString(Charsets.UTF_8))
            files[path] = css.toByteArray()
            needed += n
        }
        val pngNames = HashMap<String, Pair<String, String>>()
        for ((path, data) in tree.files) {
            if (path == "images/cover.svg") {
                val (jpg, _) = Cover.svgToJpeg(data.toString(Charsets.UTF_8), 1400, codec)
                files["images/cover.jpg"] = jpg
            } else if (path.endsWith(".svg")) {
                val name = path.substringAfterLast('/').removeSuffix(".svg")
                val svg = data.toString(Charsets.UTF_8)
                val big = name == "titlepage"
                files["images/$name.png"] = Cover.svgToPng(svg, if (big) 700 else 220, codec)
                files["images/$name-2x.png"] = Cover.svgToPng(svg, if (big) 1400 else 440, codec)
                pngNames["images/$name.svg"] = "images/$name.png" to "images/$name-2x.png"
            }
        }
        for ((path, data) in tree.files) {
            if (path.endsWith(".xhtml")) files[path] = compatXhtml(data, needed, pngNames)
            else if (!path.endsWith(".css") && !path.endsWith(".svg")) files[path] = data
        }
        return tree.withFiles(files)
    }
}

/**
 * KEPUB (Kobo): the compatible EPUB with every sentence wrapped in
 * `<span class="koboSpan" id="kobo.P.S">`, which enables highlights, reading stats and precise
 * navigation on Kobo readers. No toc.ncx, as in SE.
 */
object Kepub {
    private val BLOCKS = setOf("p", "h1", "h2", "h3", "h4", "h5", "h6", "li", "figcaption", "td", "th", "dt", "dd", "blockquote", "header")
    private val CONTAINERS = BLOCKS + setOf("section", "article", "div", "ol", "ul", "figure", "hgroup")
    private val SKIP = setOf("img", "br", "hr", "svg", "math", "script", "style")
    private val SENTENCE = Regex("[^.!?…]*[.!?…]+[”’\"')\\]]*\\s*|[^.!?…]+$")

    private class Kobo {
        var para = 0
        var seg = 0

        /** Replaces a text node by spans (whitespace between sentences stays outside the spans). */
        fun wrapText(node: TextNode) {
            val pieces = SENTENCE.findAll(node.wholeText).map { it.value }.filter { it.isNotEmpty() }.toList()
            if (pieces.isEmpty()) return
            var anchor: org.jsoup.nodes.Node = node
            var isFirst = true // like the Python original, each text run's first span keeps its leading space
            for (piece in pieces) {
                if (piece.isBlank()) {
                    val t = TextNode(piece); anchor.after(t); anchor = t; continue
                }
                val lead = piece.substring(0, piece.length - piece.trimStart().length)
                val content = if (isFirst) piece else piece.trimStart()
                if (!isFirst && lead.isNotEmpty()) { val t = TextNode(lead); anchor.after(t); anchor = t }
                seg++
                val sp = Element("span").attr("id", "kobo.$para.$seg").attr("class", "koboSpan")
                sp.appendChild(TextNode(content))
                anchor.after(sp); anchor = sp
                isFirst = false
            }
            node.remove()
        }

        fun wrap(el: Element) {
            for (n in el.childNodes().toList()) {
                if (n is TextNode) {
                    if (n.wholeText.isNotBlank()) wrapText(n)
                } else if (n is Element && n.tagName() !in SKIP) wrap(n)
            }
        }

        fun walk(el: Element) {
            for (child in el.children()) {
                val hasBlockChild = child.children().any { it.tagName() in CONTAINERS }
                if (child.tagName() in BLOCKS && !hasBlockChild) {
                    if (child.text().isNotBlank()) { para++; seg = 0; wrap(child) }
                } else walk(child)
            }
        }
    }

    fun kepubify(data: ByteArray): ByteArray {
        val doc = Xml.parse(data.toString(Charsets.UTF_8))
        val body = doc.getElementsByTag("body").firstOrNull() ?: return data
        Kobo().walk(body)
        return Xml.document(doc).toByteArray()
    }

    fun build(compat: EpubTree): EpubTree {
        val files = LinkedHashMap<String, ByteArray>()
        for ((path, data) in compat.files) {
            if (path.endsWith(".ncx")) continue
            files[path] = if (path.startsWith("text/") && path.endsWith(".xhtml")) kepubify(data) else data
        }
        return compat.withFiles(files)
    }
}
