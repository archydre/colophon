package io.github.archydre.colophon.core.input

import io.github.archydre.colophon.core.image.Png
import io.github.archydre.colophon.core.layout.Cleaned
import io.github.archydre.colophon.core.layout.OutlineEntry
import io.github.archydre.colophon.core.layout.Para
import io.github.archydre.colophon.core.layout.SUP_CLOSE
import io.github.archydre.colophon.core.layout.SUP_OPEN
import io.github.archydre.colophon.core.util.Counter
import io.github.archydre.colophon.core.util.escapeHtml
import io.github.archydre.colophon.core.util.pyRound
import io.github.archydre.colophon.core.util.stripTags
import io.github.archydre.colophon.core.util.unescapeHtml
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import java.net.URLDecoder
import java.util.IdentityHashMap

class DrmException(msg: String) : Exception(msg)

/** One XHTML/HTML file of an ebook, by its path inside the container. */
class HtmlDoc(val path: String, val html: String)

class TocItem(val level: Int, val title: String, val path: String, val fragment: String = "")

/** What every ebook reader (EPUB, MOBI, AZW3, plain HTML) hands to [HtmlFrontend]. */
class EbookContent(
    val docs: List<HtmlDoc>,
    val css: List<String>,
    /** Images and other resources by path. */
    val resources: Map<String, ByteArray>,
    val toc: List<TocItem>,
    /** title, author, lang, description, publisher, year; subjects as "subject1\nsubject2". */
    val meta: Map<String, String>,
    val cover: ByteArray?,
    val warnings: List<String> = emptyList(),
)

class FrontendResult(val cleaned: Cleaned, val outline: List<OutlineEntry>, val images: LinkedHashMap<String, ByteArray>)

/**
 * Turns an ebook's HTML into the same paragraph stream the PDF pipeline produces, so the same
 * structure heuristics (and the same typography) apply to everything. "Pages" are spine files.
 */
class HtmlFrontend(private val content: EbookContent) {
    private val css = Css(content.css)
    private val docs = content.docs.map { Jsoup.parse(it.html) }
    private val byId = HashMap<String, Element>()
    private val skip = IdentityHashMap<Element, Boolean>()
    private val noteRefs = IdentityHashMap<Element, String>() // <a> → note marker
    private val notes = LinkedHashMap<Pair<Int, String>, String>()
    private val images = LinkedHashMap<String, ByteArray>()
    private val imageNames = HashMap<String, String>()
    private val paras = ArrayList<Para>()
    private var docIndex = 0
    private var pageTop = true
    private var pendingGap = 0.0

    fun run(): FrontendResult {
        for ((i, d) in docs.withIndex()) for (e in d.getElementsByAttribute("id")) {
            byId.putIfAbsent("${content.docs[i].path}#${e.id()}", e)
            byId.putIfAbsent("*#${e.id()}", e) // books split by page breaks link across "files"
        }
        for ((i, d) in docs.withIndex()) findNotes(i, d)
        for ((i, d) in docs.withIndex()) {
            docIndex = i
            pageTop = true
            pendingGap = 0.0
            walk(d.body(), ArrayList())
        }
        val body = bodySize()
        // TOC entries pointing at files we skipped (cover, title page, imprint...) go away, and their
        // children move up a level
        val withText = paras.map { it.page }.toSet()
        val outline = ArrayList<OutlineEntry>()
        val stack = ArrayList<Pair<Int, Boolean>>() // (original level, kept)
        for (t in content.toc) {
            while (stack.isNotEmpty() && stack.last().first >= t.level) stack.removeAt(stack.size - 1)
            val idx = content.docs.indexOfFirst { it.path == t.path }
            val keep = idx >= 0 && idx in withText
            if (keep) outline.add(OutlineEntry(1 + stack.count { it.second }, t.title, idx + 1))
            stack.add(t.level to keep)
        }
        return FrontendResult(Cleaned(paras, body, notes, emptyList(), mapOf("footnotes" to notes.size)), outline, images)
    }

    private fun bodySize(): Double {
        val c = Counter<Double>()
        for (p in paras) if (!p.isImage) c.add(pyRound(p.size * 2) / 2, p.text.length)
        return c.mostCommon() ?: 10.0
    }

    // ------------------------------------------------------------------ notes

    // KF8 (Calibre/KindleGen) renames epub:type to type
    private fun epubType(e: Element) = (e.attr("epub:type") + " " + e.attr("role") + " " + (if (e.tagName() in setOf("a", "aside", "section", "li", "div", "p", "span", "nav", "body")) e.attr("type") else "")).lowercase()

    private fun findNotes(i: Int, d: Document) {
        val path = content.docs[i].path
        for (a in d.getElementsByTag("a")) {
            val href = a.attr("href")
            if ('#' !in href || href.startsWith("http")) continue
            val target = resolveTarget(path, href) ?: continue
            val text = a.text().trim()
            val explicit = "noteref" in epubType(a)
            val looksLikeRef = text.length <= 4 && NOTE_TEXT.matches(text) &&
                (a.parents().any { it.tagName() == "sup" } || a.getElementsByTag("sup").isNotEmpty() ||
                    a.classNames().any { "note" in it.lowercase() } || a.parent()?.classNames()?.any { "note" in it.lowercase() } == true)
            if (!explicit && !looksLikeRef) continue
            val bodyEl = noteBody(target) ?: continue
            if (bodyEl.tagName() in setOf("h1", "h2", "h3", "h4", "h5", "h6", "body", "section") && "note" !in epubType(bodyEl)) continue
            val marker = "n${noteRefs.size + 1}"
            noteRefs[a] = marker
            skip[bodyEl] = true
            notes[i to marker] = noteHtml(bodyEl, a)
        }
    }

    private fun resolveTarget(fromPath: String, href: String): Element? {
        val file = href.substringBefore('#')
        val frag = URLDecoder.decode(href.substringAfter('#'), "UTF-8")
        val path = if (file.isEmpty()) fromPath else resolvePath(fromPath, file)
        val t = byId["$path#$frag"] ?: (if (file.isEmpty()) byId["*#$frag"] else null) ?: return null
        // an empty anchor just before the note (MOBI): the note is what follows it
        if (t.tagName() == "a" && t.text().isBlank()) return t.nextElementSibling() ?: t.parent()
        return t
    }

    private fun noteBody(target: Element): Element? {
        var e: Element? = target
        while (e != null && e.tagName() != "body") {
            if ("footnote" in epubType(e) || "endnote" in epubType(e) || "rearnote" in epubType(e) || e.tagName() == "aside") return e
            if (e.tagName() in setOf("li", "p", "div", "dd", "aside", "blockquote") && e.text().length < 4000) return e
            e = e.parent()
        }
        return null
    }

    private fun noteHtml(el: Element, ref: Element): String {
        val refId = ref.id()
        val copy = el.clone()
        // drop backlinks and the leading marker ("1.", "[1]")
        for (a in copy.getElementsByTag("a")) {
            val h = a.attr("href")
            val txt = a.text().trim()
            if ("backlink" in epubType(a) || (refId.isNotEmpty() && h.endsWith("#$refId")) || txt == "↩" || txt == "↑" ||
                (NOTE_TEXT.matches(txt) && h.contains('#'))
            ) a.remove()
        }
        var html = inline(copy.childNodes(), css.style(el)).trim()
        html = Regex("^\\s*[\\[(]?[\\d*†‡§¶]{1,3}[\\])]?[.:]?\\s+").replace(html, "")
        return html
    }

    // ------------------------------------------------------------------ blocks

    private fun walk(e: Element, buffer: MutableList<Node>) {
        for (child in e.childNodes().toList()) {
            when (child) {
                is TextNode -> if (!child.isBlank || buffer.isNotEmpty()) buffer.add(child)
                is Element -> {
                    val tag = child.tagName().lowercase().substringAfter(':')
                    if (skip.containsKey(child) || tag in DROP_TAGS || css.style(child).hidden) continue
                    if (GENERATED.containsMatchIn(epubType(child))) continue // regenerated by us (title page, imprint, colophon...)
                    when {
                        tag == "img" || tag == "image" || (tag == "svg" && child.getElementsByTag("image").isNotEmpty()) -> {
                            flush(e, buffer); figures(child)
                        }
                        tag == "hr" -> { flush(e, buffer); addScene() }
                        tag == "br" && buffer.isEmpty() -> pendingGap += 1.2
                        isInline(child) -> buffer.add(child)
                        isLeafBlock(child) -> { flush(e, buffer); para(child, child.childNodes()) }
                        else -> {
                            flush(e, buffer)
                            if (css.style(child).breakBefore) pageTop = true
                            walk(child, ArrayList())
                        }
                    }
                }
            }
        }
        flush(e, buffer)
    }

    private fun isInline(e: Element): Boolean {
        val tag = e.tagName().lowercase().substringAfter(':')
        if (tag !in INLINE_TAGS) return false
        return e.getAllElements().drop(1).none { it.tagName().lowercase().substringAfter(':') in BLOCK_TAGS }
    }

    private fun isLeafBlock(e: Element): Boolean = e.getAllElements().drop(1).none {
        val t = it.tagName().lowercase().substringAfter(':')
        t in BLOCK_TAGS || t == "hr"
    }

    private fun flush(container: Element, buffer: MutableList<Node>) {
        if (buffer.isEmpty()) return
        val nodes = ArrayList(buffer)
        buffer.clear()
        para(container, nodes)
    }

    private fun addScene() {
        paras.add(newPara("* * *", "* * *", 10.0, false, false, centered = true))
    }

    private fun figures(e: Element) {
        val srcs = if (e.tagName().lowercase() == "img") listOf(e.attr("src"))
        else (listOf(e) + e.getAllElements()).mapNotNull { el -> el.attr("xlink:href").ifEmpty { el.attr("href") }.ifEmpty { null } }
        for (src in srcs) {
            val name = imageFor(src) ?: continue
            paras.add(newPara("", "", 0.0, false, false).also { it.isImage = true; it.imageName = name })
        }
    }

    private fun imageFor(src0: String): String? {
        if (src0.isBlank() || src0.startsWith("data:")) return null
        val path = resolvePath(content.docs[docIndex].path, src0.substringBefore('#'))
        imageNames[path]?.let { return it }
        val data = content.resources[path] ?: return null
        if (content.cover != null && data.contentEquals(content.cover)) return null // the cover is generated anew
        val (w, h) = Png.size(data) ?: (0 to 0)
        if (w in 1..59 || h in 1..59) return null // icons, ornaments, spacer GIFs
        val ext = when {
            data.size > 3 && data[0] == 0xff.toByte() && data[1] == 0xd8.toByte() -> "jpg"
            data.size > 8 && data[0] == 0x89.toByte() && data[1] == 'P'.code.toByte() -> "png"
            data.size > 3 && data[0] == 'G'.code.toByte() && data[1] == 'I'.code.toByte() -> "gif"
            else -> return null
        }
        val name = "illustration-${images.size + 1}.$ext"
        images[name] = data
        imageNames[path] = name
        return name
    }

    private fun newPara(html: String, text: String, size: Double, bold: Boolean, italic: Boolean, centered: Boolean = false): Para {
        val p = Para(html, text, size, bold, italic, docIndex, 0.0, 1000.0, 0.0, 1000.0,
            nlines = 1 + text.length / 75, centered = centered, gapBefore = pendingGap * 10, pageTop = pageTop)
        pageTop = false
        pendingGap = 0.0
        return p
    }

    private fun para(el: Element, nodes: List<Node>) {
        val st = css.style(el)
        if (st.breakBefore) pageTop = true
        var html = inline(nodes, st)
        html = WS.replace(html, " ").trim()
        html = ADJ_B.replace(ADJ_I.replace(html) { it.groupValues[1] }) { it.groupValues[1] } // <b>T</b><b>HE</b>: emulated small caps
        val imgs = nodes.flatMap { n -> if (n is Element) (listOf(n) + n.getAllElements()).filter { it.tagName().lowercase().substringAfter(':') in setOf("img", "image") } else emptyList() }
        val text = unescapeHtml(stripTags(SUP.replace(html, ""))).replace(' ', ' ').trim()
        if (text.isEmpty() && SUP_OPEN !in html) {
            if (imgs.isEmpty()) pendingGap += 1.2 // empty paragraph used as vertical space
            imgs.forEach { figures(it) }
            return
        }
        var bold = st.bold
        var italic = st.italic
        // a paragraph entirely in <b>/<i> gets the style as a paragraph attribute
        while (true) {
            val m = WHOLE.matchEntire(html) ?: break
            if (m.groupValues[1] == "b") bold = true else italic = true
            html = m.groupValues[2].trim()
        }
        val tag = el.tagName().lowercase().substringAfter(':')
        val hTag = if (tag.length == 2 && tag[0] == 'h' && tag[1] in '1'..'6') tag[1] - '0' else 0
        // short paragraphs (headings) take their biggest text size, as the eye does (e.g. emulated small caps)
        val sizes = ArrayList<Pair<Int, Double>>()
        runSizes(nodes, st, sizes)
        val maxSize = sizes.filter { it.first > 0 }.maxOfOrNull { it.second } ?: st.size
        val size = if (text.length < 150) maxOf(maxSize, st.size.takeIf { sizes.isEmpty() } ?: 0.0) else st.size
        val anc = listOf(el) + el.parents()
        // inside <hgroup> (number + title), every line is part of the heading
        val hgroup = anc.firstOrNull { it.tagName().lowercase() == "hgroup" }
        val groupTag = hgroup?.children()?.map { it.tagName().lowercase() }?.firstOrNull { it.length == 2 && it[0] == 'h' && it[1] in '1'..'6' }
        val p = newPara(html, text, 10.0 * size, bold, italic, centered = st.align == "center" || hgroup != null)
        p.headingTag = if (hTag == 0 && groupTag != null) groupTag[1] - '0' else hTag
        if (st.marginTopEm >= 1.5 && p.gapBefore == 0.0) p.gapBefore = st.marginTopEm * 10
        p.verse = anc.any { a -> VERSE.containsMatchIn(a.className() + " " + epubType(a)) }
        p.quote = !p.verse && anc.any { it.tagName().lowercase() == "blockquote" }
        if (p.verse) p.html = html // keep the <br/> line breaks
        paras.add(p)
        imgs.forEach { figures(it) }
    }

    private fun runSizes(nodes: List<Node>, parent: Css.Style, out: MutableList<Pair<Int, Double>>) {
        for (n in nodes) when (n) {
            is TextNode -> out.add(n.wholeText.trim().length to parent.size)
            is Element -> if (!skip.containsKey(n) && n.tagName().lowercase() !in setOf("sup", "sub")) runSizes(n.childNodes(), css.style(n), out)
        }
    }

    // ------------------------------------------------------------------ inline

    private fun inline(nodes: List<Node>, parent: Css.Style): String {
        val sb = StringBuilder()
        for (n in nodes) when (n) {
            is TextNode -> sb.append(escapeHtml(n.wholeText.replace("\u00ad", "").replace("\uFEFF", "").replace("\u2060", "")))
            is Element -> {
                val tag = n.tagName().lowercase().substringAfter(':')
                if (skip.containsKey(n) || tag in DROP_TAGS || tag == "img" || tag == "image" || tag == "svg") continue
                val st = css.style(n)
                if (st.hidden) continue
                if (tag == "br") { sb.append("<br/>"); continue }
                val marker = noteRefs[n]
                if (marker != null) { sb.append(SUP_OPEN).append(marker).append(SUP_CLOSE); continue }
                var inner = inline(n.childNodes(), st)
                if (tag == "sup" || tag == "sub") {
                    if (inner.isNotBlank() && SUP_OPEN !in inner) inner = "<$tag>$inner</$tag>"
                } else {
                    if (st.italic && !parent.italic && inner.isNotBlank()) inner = wrapKeepingSpace(inner, "i")
                    if (st.bold && !parent.bold && inner.isNotBlank()) inner = wrapKeepingSpace(inner, "b")
                }
                sb.append(inner)
            }
        }
        return sb.toString()
    }

    private fun wrapKeepingSpace(s: String, tag: String): String {
        val lead = s.substring(0, s.length - s.trimStart().length)
        val trail = s.substring(s.trimEnd().length)
        return "$lead<$tag>${s.trim()}</$tag>$trail"
    }

    companion object {
        private val GENERATED = Regex("\\b(titlepage|halftitlepage|imprint|colophon|copyright-page|toc|landmarks|loi|cover|doc-toc|doc-colophon|endnotes|footnotes|rearnotes|doc-endnotes)\\b")
        private val ADJ_I = Regex("</i>(\\s*)<i>")
        private val ADJ_B = Regex("</b>(\\s*)<b>")
        private val NOTE_TEXT = Regex("[\\[(]?[\\d*†‡§¶a-zA-Z]{1,3}[\\])]?")
        private val WS = Regex("[ \\t\\r\\n]+")
        private val SUP = Regex("$SUP_OPEN[^$SUP_CLOSE]*$SUP_CLOSE")
        private val WHOLE = Regex("^<(b|i)>(.*)</\\1>$", RegexOption.DOT_MATCHES_ALL)
        private val VERSE = Regex("verse|poem|poetry|stanza|linegroup|line-group|z3998:song", RegexOption.IGNORE_CASE)
        private val DROP_TAGS = setOf("script", "style", "head", "title", "meta", "link", "nav", "noscript", "template", "object", "audio", "video", "math", "iframe")
        val INLINE_TAGS = setOf(
            "a", "abbr", "acronym", "b", "bdi", "bdo", "big", "br", "cite", "code", "data", "dfn", "em", "font", "i", "kbd",
            "mark", "q", "s", "samp", "small", "span", "strike", "strong", "sub", "sup", "time", "tt", "u", "var", "wbr", "del", "ins",
        )
        val BLOCK_TAGS = setOf(
            "p", "div", "h1", "h2", "h3", "h4", "h5", "h6", "blockquote", "li", "ul", "ol", "dl", "dt", "dd", "section", "article",
            "aside", "header", "footer", "figure", "figcaption", "table", "tr", "td", "th", "tbody", "thead", "pre", "hgroup", "center",
            "address", "main", "nav", "body", "html", "img", "svg", "hr", "image",
        )

        /** Resolves a relative href against the file that contains it (paths inside the container). */
        fun resolvePath(from: String, href: String): String {
            val h = runCatching { URLDecoder.decode(href.replace("+", "%2B"), "UTF-8") }.getOrDefault(href)
            if (h.startsWith("/")) return normalize(h.trimStart('/'))
            val dir = from.substringBeforeLast('/', "")
            return normalize(if (dir.isEmpty()) h else "$dir/$h")
        }

        fun normalize(p: String): String {
            val out = ArrayList<String>()
            for (s in p.split('/')) when (s) {
                "", "." -> {}
                ".." -> if (out.isNotEmpty()) out.removeAt(out.size - 1)
                else -> out.add(s)
            }
            return out.joinToString("/")
        }
    }
}
