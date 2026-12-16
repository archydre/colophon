package io.github.archydre.colophon.core.epub

import org.jsoup.Jsoup
import org.jsoup.nodes.Comment
import org.jsoup.nodes.DataNode
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.nodes.XmlDeclaration
import org.jsoup.parser.Parser

/**
 * XML helpers on top of jsoup's XML parser, which behaves the same on the JVM and on Android.
 * The serializer writes compact, canonical XHTML (`<br/>`, attributes in source order, minimal escaping).
 */
object Xml {
    fun parse(xml: String): Document = Jsoup.parse(xml, "", Parser.xmlParser()).also {
        it.outputSettings().prettyPrint(false)
    }

    fun parseFragment(xml: String): Element = parse("<root>$xml</root>").child(0)

    fun escText(s: String): String = buildString(s.length) {
        for (c in s) when (c) {
            '&' -> append("&amp;"); '<' -> append("&lt;"); '>' -> append("&gt;")
            else -> append(c)
        }
    }

    fun escAttr(s: String): String = escText(s).replace("\"", "&quot;")

    /** Serializes a node (and its subtree) without any added whitespace. */
    fun write(n: Node, sb: StringBuilder = StringBuilder()): StringBuilder {
        when (n) {
            is TextNode -> sb.append(escText(n.wholeText))
            is DataNode -> sb.append(n.wholeData)
            is Comment -> sb.append("<!--").append(n.data).append("-->")
            is XmlDeclaration -> {}
            is Element -> {
                sb.append('<').append(n.tagName())
                for (a in n.attributes()) sb.append(' ').append(a.key).append("=\"").append(escAttr(a.value)).append('"')
                if (n.childNodeSize() == 0) sb.append("/>")
                else {
                    sb.append('>')
                    for (c in n.childNodes()) write(c, sb)
                    sb.append("</").append(n.tagName()).append('>')
                }
            }
            else -> for (c in n.childNodes()) write(c, sb)
        }
        return sb
    }

    fun inner(e: Element): String = StringBuilder().also { sb -> e.childNodes().forEach { write(it, sb) } }.toString()

    private val INLINE_BLOCK_TAGS = setOf("p", "h1", "h2", "h3", "h4", "h5", "h6", "li", "a", "figcaption")

    /** Pretty-prints blocks on their own lines with tabs, leaving inline content untouched. */
    fun pretty(xml: String, base: Int = 2): String {
        val root = parseFragment(xml)
        stripBlankText(root)
        val sb = StringBuilder()
        val kids = root.children()
        for ((i, c) in kids.withIndex()) {
            sb.append("\t".repeat(base))
            prettyNode(c, base, sb)
            if (i < kids.size - 1) sb.append('\n')
        }
        return sb.toString()
    }

    private fun stripBlankText(e: Element) {
        if (e.tagName() in INLINE_BLOCK_TAGS || e.childrenSize() == 0) return
        val hasOwnText = e.childNodes().any { it is TextNode && !it.isBlank }
        if (hasOwnText) return // mixed content: leave it as it is
        e.childNodes().filter { it is TextNode && it.isBlank }.forEach { it.remove() }
        e.children().forEach { stripBlankText(it) }
    }

    private fun prettyNode(e: Element, depth: Int, sb: StringBuilder) {
        val children = e.children()
        val mixed = e.childNodes().any { it is TextNode && !it.isBlank }
        if (e.tagName() in INLINE_BLOCK_TAGS || children.isEmpty() || mixed) {
            write(e, sb); return
        }
        sb.append('<').append(e.tagName())
        for (a in e.attributes()) sb.append(' ').append(a.key).append("=\"").append(escAttr(a.value)).append('"')
        sb.append('>')
        for (c in e.childNodes()) {
            sb.append('\n').append("\t".repeat(depth + 1))
            if (c is Element) prettyNode(c, depth + 1, sb) else write(c, sb)
        }
        sb.append('\n').append("\t".repeat(depth)).append("</").append(e.tagName()).append('>')
    }

    /** Serializes a whole document with an XML declaration. */
    fun document(doc: Document): String {
        val root = doc.children().firstOrNull() ?: return ""
        return "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" + write(root) + "\n"
    }
}

object Resources {
    fun bytes(path: String): ByteArray =
        (Resources::class.java.getResourceAsStream("/colophon/$path") ?: error("missing resource $path")).use { it.readBytes() }

    fun text(path: String): String = bytes(path).toString(Charsets.UTF_8)
}
