package io.github.archydre.colophon.core.epub

import io.github.archydre.colophon.core.cover.Cover
import io.github.archydre.colophon.core.image.ImageCodec
import io.github.archydre.colophon.core.model.BACK_KINDS
import io.github.archydre.colophon.core.model.Book
import io.github.archydre.colophon.core.model.FRONT_KINDS
import io.github.archydre.colophon.core.model.Section
import io.github.archydre.colophon.core.structure.NOTEREF_CLOSE
import io.github.archydre.colophon.core.structure.NOTEREF_OPEN
import io.github.archydre.colophon.core.util.escapeAttr
import io.github.archydre.colophon.core.util.escapeHtml
import io.github.archydre.colophon.core.util.stripTags
import io.github.archydre.colophon.core.util.unescapeHtml
import java.security.MessageDigest
import java.text.Normalizer
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.UUID

const val APP_NAME = "Colophon"
const val EPUB_NS = "http://www.idpf.org/2007/ops"

class TocEntry(val label: String, val href: String, var children: MutableList<TocEntry> = mutableListOf())

/** The EPUB's file tree (paths relative to `epub/`), plus reading order and table of contents. */
class EpubTree(
    val files: LinkedHashMap<String, ByteArray>,
    val spine: List<String>,
    val toc: List<TocEntry>,
    val landmarks: List<Triple<String, String, String>>,
    val uid: String,
    val firstBody: String,
) {
    fun withFiles(files: LinkedHashMap<String, ByteArray>) = EpubTree(files, spine, toc, landmarks, uid, firstBody)
}

object Epub {
    private val ROLES = mapOf(
        "chapter" to "doc-chapter", "part" to "doc-part", "preface" to "doc-preface", "foreword" to "doc-foreword",
        "introduction" to "doc-introduction", "prologue" to "doc-prologue", "epilogue" to "doc-epilogue",
        "afterword" to "doc-afterword", "appendix" to "doc-appendix", "acknowledgments" to "doc-acknowledgments",
        "dedication" to "doc-dedication", "epigraph" to "doc-epigraph", "glossary" to "doc-glossary",
        "bibliography" to "doc-bibliography",
    )
    private val EPUB_TYPES = mapOf("interlude" to "chapter", "prologue-front" to "prologue", "acknowledgments-back" to "acknowledgments")
    private val DISPLAY = mapOf("acknowledgments" to "Acknowledgments", "prologue-front" to "Prologue", "acknowledgments-back" to "Acknowledgments")

    val MEDIA = mapOf(
        "xhtml" to "application/xhtml+xml", "css" to "text/css", "svg" to "image/svg+xml", "png" to "image/png",
        "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "gif" to "image/gif", "ncx" to "application/x-dtbncx+xml",
        "xml" to "application/xml", "webp" to "image/webp",
    )

    fun css(name: String): String = Resources.text("css/$name")

    private val R_COMBINING = Regex("\\p{M}+")
    private val R_APOS = Regex("['’]")
    private val R_NON_SLUG = Regex("[^a-z0-9]+")

    fun slugify(s: String): String {
        val plain = Normalizer.normalize(unescapeHtml(stripTags(s)), Normalizer.Form.NFKD)
        val ascii = R_COMBINING.replace(plain, "").filter { it.code < 128 }.lowercase()
        return R_NON_SLUG.replace(R_APOS.replace(ascii, ""), "-").trim('-').ifEmpty { "book" }
    }

    fun fileAsTitle(t: String): String =
        Regex("^(The|A|An)\\s+(.+)$").matchEntire(t)?.let { "${it.groupValues[2]}, ${it.groupValues[1]}" } ?: t

    fun fileAsName(n: String): String {
        val parts = n.trim().split(Regex("\\s+")).toMutableList()
        if (parts.size < 2) return n
        var suffix = ""
        if (parts.last().trimEnd('.') in setOf("Jr", "Sr", "II", "III", "IV")) suffix = ", " + parts.removeAt(parts.size - 1)
        return "${parts.last()}, ${parts.dropLast(1).joinToString(" ")}$suffix"
    }

    private fun esc(s: String) = escapeHtml(s)
    private fun cap(s: String) = s.replaceFirstChar { it.uppercase() }
    private fun display(kind: String) = DISPLAY[kind] ?: cap(kind)

    /** Plain text for <title>, OPF and NCX (tags removed, entities decoded, then escaped once). */
    fun plain(s: String): String = esc(unescapeHtml(stripTags(s)))

    // ------------------------------------------------------------------ markup

    fun headingHtml(sec: Section, level: Int): String {
        val h = "h$level"
        val etype = if (sec.isRoman) "ordinal z3998:roman" else "ordinal"
        val num = if (sec.number.isNotEmpty()) "<span epub:type=\"$etype\">${sec.number}</span>" else ""
        val head = when {
            sec.number.isNotEmpty() && sec.label.isNotEmpty() -> "<$h><span epub:type=\"label\">${esc(sec.label)}</span> $num</$h>"
            sec.number.isNotEmpty() -> "<$h epub:type=\"$etype\">${sec.number}</$h>"
            else -> ""
        }
        if (head.isNotEmpty() && sec.title.isNotEmpty()) return "<hgroup>\n$head\n<p epub:type=\"title\">${sec.title}</p>\n</hgroup>"
        if (head.isNotEmpty()) return head
        if (sec.title.isNotEmpty()) return "<$h epub:type=\"title\">${sec.title}</$h>"
        return ""
    }

    fun tocHtml(sec: Section): String {
        val num = sec.number
        if (num.isNotEmpty()) {
            val nspan = if (sec.isRoman) "<span epub:type=\"z3998:roman\">$num</span>" else num
            if (sec.title.isNotEmpty()) return "$nspan: ${sec.title}"
            return if (sec.label.isNotEmpty()) "${esc(sec.label)} $nspan" else nspan
        }
        return sec.title.ifEmpty { display(sec.kind) }
    }

    fun blocksHtml(sec: Section, level: Int, noteref: (String) -> String): String {
        val out = ArrayList<String>()
        var inQuote = false
        for (b in sec.blocks) {
            if (b.kind == "quote" && !inQuote) { out.add("<blockquote>"); inQuote = true }
            else if (b.kind != "quote" && inQuote) { out.add("</blockquote>"); inQuote = false }
            val content = if (b.html.isNotEmpty()) noteref(b.html) else ""
            when (b.kind) {
                "p", "quote" -> if (content.isNotEmpty()) out.add("<p>$content</p>")
                "break" -> out.add("<hr/>")
                "heading" -> { val l = minOf(level + 1, 6); out.add("<h$l epub:type=\"bridgehead\">$content</h$l>") }
                "figure" -> {
                    val fid = slugify(b.src.substringBeforeLast('.'))
                    out.add("<figure id=\"$fid\">\n<img alt=\"${escapeAttr(b.alt)}\" src=\"../images/${b.src}\" epub:type=\"z3998:illustration\"/>\n</figure>")
                }
                "verse" -> {
                    val alignment = if (b.centered) " class=\"centered-verse\"" else ""
                    out.add("<blockquote epub:type=\"z3998:verse\"><p$alignment>$content</p></blockquote>")
                }
            }
        }
        if (inQuote) out.add("</blockquote>")
        while (out.isNotEmpty() && out.last() == "<hr/>") out.removeAt(out.size - 1) // an <hr/> at the end of a section makes no sense
        return out.joinToString("\n")
    }

    fun page(book: Book, title: String, content: String, bodyType: String, styles: List<String> = listOf("core.css", "local.css"), cssPrefix: String = "../"): ByteArray {
        val links = styles.joinToString("") { "\n\t\t<link href=\"${cssPrefix}css/$it\" rel=\"stylesheet\" type=\"text/css\"/>" }
        val xhtml = """<?xml version="1.0" encoding="utf-8"?>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" epub:prefix="z3998: http://www.daisy.org/z3998/2012/vocab/structure/, se: https://standardebooks.org/vocab/1.0" lang="${book.lang}" xml:lang="${book.lang}">
	<head>
		<title>${plain(title)}</title>$links
	</head>
	<body epub:type="$bodyType">
${Xml.pretty(content)}
	</body>
</html>
"""
        return xhtml.toByteArray()
    }

    // ------------------------------------------------------------------ assembling the book

    fun assignIds(book: Book) {
        val counters = HashMap<String, Int>()
        val kindsTotal = HashMap<String, Int>()
        for (s in book.allSections()) kindsTotal[s.kind] = (kindsTotal[s.kind] ?: 0) + 1
        for (s in book.allSections()) {
            val k = if (s.kind in setOf("chapter", "part")) s.kind else EPUB_TYPES[s.kind] ?: s.kind
            counters[k] = (counters[k] ?: 0) + 1
            s.id = if (k in setOf("chapter", "part") || (kindsTotal[s.kind] ?: 0) > 1) "$k-${counters[k]}" else k
        }
    }

    fun matter(kind: String) = when (kind) {
        in FRONT_KINDS -> "frontmatter"
        in BACK_KINDS -> "backmatter"
        else -> "bodymatter"
    }

    /** UUID version 5 (name-based, SHA-1), like Python's uuid.uuid5(NAMESPACE_URL, name). */
    fun uuid5(name: String): UUID {
        val ns = UUID.fromString("6ba7b811-9dad-11d1-80b4-00c04fd430c8")
        val md = MessageDigest.getInstance("SHA-1")
        val nsBytes = java.nio.ByteBuffer.allocate(16).putLong(ns.mostSignificantBits).putLong(ns.leastSignificantBits).array()
        md.update(nsBytes)
        md.update(name.toByteArray())
        val h = md.digest()
        h[6] = ((h[6].toInt() and 0x0f) or 0x50).toByte()
        h[8] = ((h[8].toInt() and 0x3f) or 0x80).toByte()
        val bb = java.nio.ByteBuffer.wrap(h, 0, 16)
        return UUID(bb.long, bb.long)
    }

    fun buildAdvanced(book: Book, codec: ImageCodec, now: ZonedDateTime = ZonedDateTime.now(ZoneOffset.UTC)): EpubTree {
        assignIds(book)
        val files = LinkedHashMap<String, ByteArray>()
        val spine = ArrayList<String>()
        val toc = ArrayList<TocEntry>()
        val landmarks = ArrayList<Triple<String, String, String>>()
        val fiction = when (book.fiction) { true -> " z3998:fiction"; false -> " z3998:non-fiction"; null -> "" }
        val nowS = now.truncatedTo(ChronoUnit.SECONDS)
        val uid = "urn:uuid:" + uuid5("colophon:${book.author}:${book.title}")

        files["css/core.css"] = css("core.css").toByteArray()
        files["css/pages.css"] = css("pages.css").toByteArray()
        files["css/local.css"] = css("local.css").toByteArray()
        files["images/cover.svg"] = Cover.coverSvg(book.title, book.author, book.coverImage, codec).toByteArray()
        files["images/titlepage.svg"] = Cover.titlepageSvg(book.title, book.author).toByteArray()
        files["images/logo.svg"] = Cover.logoSvg(book.publisher.ifEmpty { APP_NAME }).toByteArray()
        for ((name, data) in book.images) files["images/$name"] = data

        fun add(name: String, data: ByteArray, tocLabel: String?, children: MutableList<TocEntry> = mutableListOf()): TocEntry? {
            val path = "text/$name.xhtml"
            files[path] = data
            spine.add(path)
            return tocLabel?.let { TocEntry(it, path, children).also { e -> toc.add(e) } }
        }

        val pagesStyles = listOf("core.css", "pages.css")

        // --- title page
        val hasAuthor = book.author.isNotEmpty() && book.author != "Unknown"
        val byline = if (hasAuthor) "<p>By <b epub:type=\"z3998:author z3998:personal-name\">${book.author}</b>.</p>" else ""
        add("titlepage", page(book, "Titlepage", """<section id="titlepage" epub:type="titlepage">
<h1 epub:type="title">${book.title}</h1>
$byline
<img alt="" src="../images/titlepage.svg" epub:type="se:image.color-depth.black-on-transparent"/>
</section>""", "frontmatter", pagesStyles), "Titlepage")

        // --- imprint
        val pub = if (book.publisher.isNotEmpty()) esc(book.publisher) else APP_NAME
        val src = if (book.source.isNotEmpty()) " from <i>${esc(book.source)}</i>" else ""
        add("imprint", page(book, "Imprint", """<section id="imprint" epub:type="imprint">
<header>
<h2 epub:type="title">Imprint</h2>
<img alt="The $pub logo." src="../images/logo.svg" epub:type="z3998:publisher-logo se:image.color-depth.black-on-transparent"/>
</header>
<p>This ebook edition was produced with $APP_NAME$src. Its text was cleaned, restructured, and typeset following the conventions of modern, carefully produced public-domain ebooks: semantic markup, careful typography, and full navigation.</p>
<p>${rightsHtml(book)}</p>
</section>""", "frontmatter", pagesStyles), "Imprint")

        // --- notes: the noteref points to endnotes.xhtml; the backlink returns to the source file
        var currentFile = ""
        val notesById = book.notes.associateBy { it.id }
        val noteRe = Regex("$NOTEREF_OPEN(\\d+)$NOTEREF_CLOSE")
        val noteref: (String) -> String = { h ->
            noteRe.replace(h) { m ->
                val nid = m.groupValues[1].toInt()
                notesById[nid]?.refFile = currentFile
                "<a href=\"endnotes.xhtml#note-$nid\" id=\"noteref-$nid\" epub:type=\"noteref\" role=\"doc-noteref\">$nid</a>"
            }
        }

        fun sectionMarkup(s: Section, level: Int, parent: Section?): String {
            val etype = EPUB_TYPES[s.kind] ?: s.kind
            val role = ROLES[etype]?.let { " role=\"$it\"" } ?: ""
            val heading = headingHtml(s, level)
            var inner = listOf(heading, blocksHtml(s, level, noteref)).filter { it.isNotEmpty() }.joinToString("\n")
            if (inner.isEmpty()) inner = "<h$level epub:type=\"title\">${display(s.kind)}</h$level>"
            val aria = if (s.title.isNotEmpty() || s.number.isNotEmpty() || heading.isNotEmpty()) "" else " aria-label=\"${display(s.kind)}\""
            var x = "<section id=\"${s.id}\" epub:type=\"$etype\"$role$aria>\n$inner\n</section>"
            if (parent != null) x = "<section id=\"${parent.id}\" epub:type=\"part\" role=\"doc-part\">\n$x\n</section>" // chapter inside a part reopens the parent, as SE does
            return x
        }

        val front = book.sections.filter { matter(it.kind) == "frontmatter" }
        val body = book.sections.filter { matter(it.kind) == "bodymatter" }
        val back = book.sections.filter { matter(it.kind) == "backmatter" }

        for (s in front) {
            currentFile = "${s.id}.xhtml"
            add(s.id, page(book, tocHtml(s), sectionMarkup(s, 2, null), "frontmatter"), tocHtml(s))
        }

        // half title page: only when there's front matter before the body (SE convention)
        val bodyEntries = ArrayList<TocEntry>()
        var half: TocEntry? = null
        if (front.isNotEmpty()) {
            half = add("halftitlepage", page(book, book.title, """<section id="halftitlepage" epub:type="halftitlepage">
<h2 epub:type="fulltitle">${book.title}</h2>
</section>""", "frontmatter", pagesStyles), book.title)
        }

        for (s in body) {
            currentFile = "${s.id}.xhtml"
            val entry = TocEntry(tocHtml(s), "text/${s.id}.xhtml")
            files["text/${s.id}.xhtml"] = page(book, tocHtml(s), sectionMarkup(s, 2, null), "bodymatter$fiction")
            spine.add("text/${s.id}.xhtml")
            bodyEntries.add(entry)
            for (c in s.children) {
                currentFile = "${c.id}.xhtml"
                files["text/${c.id}.xhtml"] = page(book, tocHtml(c), sectionMarkup(c, 3, s), "bodymatter$fiction")
                spine.add("text/${c.id}.xhtml")
                entry.children.add(TocEntry(tocHtml(c), "text/${c.id}.xhtml"))
            }
        }
        if (half != null) half.children = bodyEntries else toc.addAll(bodyEntries)
        val firstBody = if (body.isNotEmpty()) "text/${body[0].id}.xhtml" else spine.getOrElse(2) { spine[0] }
        landmarks.add(Triple(firstBody, "bodymatter$fiction", book.title))

        for (s in back) {
            currentFile = "${s.id}.xhtml"
            add(s.id, page(book, tocHtml(s), sectionMarkup(s, 2, null), "backmatter"), tocHtml(s))
        }

        // --- endnotes
        if (book.notes.isNotEmpty()) {
            val items = book.notes.joinToString("\n") { n ->
                val backHref = n.refFile.ifEmpty { "endnotes.xhtml" }
                "<li id=\"note-${n.id}\" epub:type=\"endnote\" role=\"doc-endnote\">\n<p>${n.html} " +
                    "<a href=\"$backHref#noteref-${n.id}\" epub:type=\"backlink\" role=\"doc-backlink\">↩</a></p>\n</li>"
            }
            add("endnotes", page(book, "Endnotes", """<section id="endnotes" epub:type="endnotes" role="doc-endnotes">
<h2 epub:type="title">Endnotes</h2>
<ol>
$items
</ol>
</section>""", "backmatter"), "Endnotes")
            landmarks.add(Triple("text/endnotes.xhtml", "endnotes", "Endnotes"))
        }

        // --- colophon
        val year = if (book.year.isNotEmpty()) " in <time>${esc(book.year)}</time>" else ""
        val ampm = if (nowS.hour < 12) "a" else "p"
        val released = nowS.format(DateTimeFormatter.ofPattern("MMMM d, yyyy, h:mm ", Locale.ENGLISH)) + "<abbr class=\"eoc\">$ampm.m.</abbr>"
        val iso = nowS.format(DateTimeFormatter.ISO_INSTANT)
        val by = if (hasAuthor) " by<br/>\n<b epub:type=\"z3998:personal-name\">${book.author}</b>" else ""
        val forPub = if (book.publisher.isNotEmpty()) " for<br/>\n$pub" else ""
        val fromSrc = if (book.source.isNotEmpty()) "<br/>\nfrom <i>${esc(book.source)}</i>" else ""
        val publication = if (book.firstPublication.isEmpty()) "was published$year$by."
        else {
            val sourceCredit = esc(book.firstPublication)
            if (hasAuthor) "${by.trimStart()}.<br/>\n$sourceCredit" else sourceCredit
        }
        add("colophon", page(book, "Colophon", """<section id="colophon" epub:type="colophon" role="doc-colophon">
<header>
<h2 epub:type="title">Colophon</h2>
<img alt="The $pub logo." src="../images/logo.svg" epub:type="z3998:publisher-logo se:image.color-depth.black-on-transparent"/>
</header>
<p><i epub:type="se:name.publication.book">${book.title}</i><br/>
$publication</p>
<p>This ebook was produced$forPub<br/>
with <b>$APP_NAME</b>$fromSrc.</p>
<p>The cover and title pages feature the<br/>
<b epub:type="se:name.visual-art.typeface">League Spartan</b> and <b epub:type="se:name.visual-art.typeface">Sorts Mill Goudy</b><br/>
typefaces.</p>
<p>This edition was released on<br/>
<b><time datetime="$iso">$released</time></b>.</p>
</section>""", "backmatter", pagesStyles), "Colophon")

        // --- rights
        if (book.publicDomain) {
            add("uncopyright", page(book, "Uncopyright", """<section id="uncopyright" epub:type="copyright-page">
<h2 epub:type="title">Uncopyright</h2>
<p>The source text of this ebook is believed to be in the public domain in the United States. It may still be copyrighted in other countries; readers located outside of the United States must check their local laws before using this ebook.</p>
<p>The producers of this edition dedicate their own contributions to the worldwide public domain via the terms in the <a href="https://creativecommons.org/publicdomain/zero/1.0/">CC0 1.0 Universal Public Domain Dedication</a>.</p>
</section>""", "backmatter", pagesStyles), "Uncopyright")
        } else if (book.rights.isNotEmpty()) {
            add("copyright", page(book, "Copyright", """<section id="copyright" epub:type="copyright-page">
<h2 epub:type="title">Copyright</h2>
<p>${esc(book.rights)}</p>
</section>""", "backmatter", pagesStyles), "Copyright")
        }

        files["toc.xhtml"] = nav(book, toc, landmarks)
        return EpubTree(files, spine, toc, landmarks, uid, firstBody)
    }

    fun rightsHtml(book: Book): String = when {
        book.publicDomain -> "The source text is believed to be in the public domain in the United States. The producers of this " +
            "edition dedicate their contributions to the worldwide public domain via the terms in the " +
            "<a href=\"https://creativecommons.org/publicdomain/zero/1.0/\">CC0 1.0 Universal Public Domain Dedication</a>."
        book.rights.isNotEmpty() -> esc(book.rights)
        else -> "All rights in the original work remain with their respective holders. This edition is intended for personal reading."
    }

    private fun nav(book: Book, toc: List<TocEntry>, landmarks: List<Triple<String, String, String>>): ByteArray {
        fun ol(entries: List<TocEntry>): String = "<ol>\n" + entries.joinToString("\n") { e ->
            var inner = "<a href=\"${e.href}\">${e.label}</a>"
            if (e.children.isNotEmpty()) inner += "\n" + ol(e.children)
            "<li>\n$inner\n</li>"
        } + "\n</ol>"
        val lm = landmarks.joinToString("\n") { (h, t, l) -> "<li>\n<a href=\"$h\" epub:type=\"$t\">$l</a>\n</li>" }
        val content = """<nav id="toc" role="doc-toc" epub:type="toc" aria-labelledby="toc-title">
<h2 id="toc-title" epub:type="title">Table of Contents</h2>
${ol(toc)}
</nav>
<nav id="landmarks" epub:type="landmarks" aria-labelledby="landmarks-title">
<h2 id="landmarks-title" epub:type="title">Landmarks</h2>
<ol>
$lm
</ol>
</nav>"""
        return page(book, "Table of Contents", content, "frontmatter", emptyList(), "")
    }

    // ------------------------------------------------------------------ OPF / NCX / ZIP

    fun renderOpf(book: Book, tree: EpubTree, compat: Boolean, ncx: Boolean, now: ZonedDateTime = ZonedDateTime.now(ZoneOffset.UTC)): ByteArray {
        data class Item(val href: String, val id: String, val mediaType: String, val properties: String)
        val manifest = ArrayList<Item>()
        val usedIds = HashSet<String>()
        for (path in tree.files.keys.sorted()) {
            if (path == "content.opf") continue
            val ext = path.substringAfterLast('.', "").lowercase()
            var mid = if (path.endsWith(".ncx")) "ncx" else path.substringAfterLast('/')
            while (mid in usedIds) mid = "x-$mid"
            usedIds.add(mid)
            val props = buildList {
                if (path == "images/cover.svg" || path == "images/cover.jpg") add("cover-image")
                if (path == "toc.xhtml") add("nav")
            }
            manifest.add(Item(path, mid, MEDIA[ext] ?: "application/octet-stream", props.joinToString(" ")))
        }
        val idOf = manifest.associate { it.href to it.id }
        val nowS = now.truncatedTo(ChronoUnit.SECONDS).format(DateTimeFormatter.ISO_INSTANT)
        val title = plain(book.title)
        val author = esc(unescapeHtml(stripTags(book.author)))
        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="utf-8"?>
<package xmlns="http://www.idpf.org/2007/opf" dir="ltr" prefix="se: https://standardebooks.org/vocab/1.0" unique-identifier="uid" version="3.0" xml:lang="${book.lang}">
	<metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
		<dc:identifier id="uid">${tree.uid}</dc:identifier>
		<dc:date>$nowS</dc:date>
		<meta property="dcterms:modified">$nowS</meta>
		<dc:rights>${esc(unescapeHtml(stripTags(rightsHtml(book))))}</dc:rights>""")
        if (book.publisher.isNotEmpty()) {
            sb.append("""
		<dc:publisher id="publisher">${esc(book.publisher)}</dc:publisher>
		<meta property="file-as" refines="#publisher">${esc(book.publisher)}</meta>
		<meta property="role" refines="#publisher" scheme="marc:relators">pbl</meta>""")
        }
        sb.append("""
		<meta property="schema:accessMode">textual</meta>""")
        if (book.images.isNotEmpty()) sb.append("""
		<meta property="schema:accessMode">visual</meta>""")
        sb.append("""
		<meta property="schema:accessModeSufficient">textual</meta>
		<meta property="schema:accessibilityFeature">displayTransformability</meta>
		<meta property="schema:accessibilityFeature">readingOrder</meta>
		<meta property="schema:accessibilityFeature">structuralNavigation</meta>
		<meta property="schema:accessibilityFeature">tableOfContents</meta>
		<meta property="schema:accessibilityFeature">unlocked</meta>
		<meta property="schema:accessibilityHazard">none</meta>
		<meta property="schema:accessibilitySummary">This publication uses semantic markup, a navigable table of contents, and reflowable text.</meta>
		<dc:title id="title">$title</dc:title>
		<meta property="file-as" refines="#title">${esc(fileAsTitle(unescapeHtml(stripTags(book.title))))}</meta>
		<meta property="title-type" refines="#title">main</meta>""")
        if (book.subtitle.isNotEmpty()) sb.append("""
		<dc:title id="subtitle">${esc(book.subtitle)}</dc:title>
		<meta property="title-type" refines="#subtitle">subtitle</meta>""")
        book.subjects.forEachIndexed { i, s -> sb.append("\n\t\t<dc:subject id=\"subject-${i + 1}\">${esc(s)}</dc:subject>") }
        if (book.description.isNotEmpty()) sb.append("\n\t\t<dc:description>${esc(book.description)}</dc:description>")
        sb.append("""
		<dc:language>${book.lang}</dc:language>
		<dc:source>${esc(book.source)}</dc:source>
		<dc:creator id="author">$author</dc:creator>
		<meta property="file-as" refines="#author">${esc(fileAsName(unescapeHtml(stripTags(book.author))))}</meta>
		<meta property="role" refines="#author" scheme="marc:relators">aut</meta>
		<dc:contributor id="producer">$APP_NAME</dc:contributor>
		<meta property="role" refines="#producer" scheme="marc:relators">bkp</meta>""")
        if (compat) sb.append("\n\t\t<meta content=\"cover.jpg\" name=\"cover\"/>")
        sb.append("\n\t</metadata>\n\t<manifest>")
        for (it in manifest) {
            val props = if (it.properties.isNotEmpty()) " properties=\"${it.properties}\"" else ""
            sb.append("\n\t\t<item href=\"${it.href}\" id=\"${it.id}\" media-type=\"${it.mediaType}\"$props/>")
        }
        sb.append("\n\t</manifest>\n\t<spine${if (ncx) " toc=\"ncx\"" else ""}>")
        for (p in tree.spine) sb.append("\n\t\t<itemref idref=\"${idOf.getValue(p)}\"/>")
        sb.append("\n\t</spine>")
        if (compat) sb.append("""
	<guide>
		<reference href="text/titlepage.xhtml" title="Titlepage" type="title-page"/>
		<reference href="${tree.firstBody}" title="Text" type="text"/>
	</guide>""")
        sb.append("\n</package>\n")
        return sb.toString().toByteArray()
    }

    fun renderNcx(book: Book, tree: EpubTree): ByteArray {
        var order = 0
        var depth = 1
        fun nav(entries: List<TocEntry>, level: Int): String {
            depth = maxOf(depth, level)
            return entries.joinToString("\n") { e ->
                order++
                val ind = "\t".repeat(level + 1)
                val kids = if (e.children.isNotEmpty()) "\n" + nav(e.children, level + 1) else ""
                "$ind<navPoint id=\"navpoint-$order\" playOrder=\"$order\">\n$ind\t<navLabel>\n$ind\t\t<text>${plain(e.label)}</text>\n" +
                    "$ind\t</navLabel>\n$ind\t<content src=\"${e.href}\"/>$kids\n$ind</navPoint>"
            }
        }
        val points = nav(tree.toc, 1)
        return """<?xml version="1.0" encoding="utf-8"?>
<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1" xml:lang="${book.lang}">
	<head>
		<meta content="${tree.uid}" name="dtb:uid"/>
		<meta content="$depth" name="dtb:depth"/>
		<meta content="0" name="dtb:totalPageCount"/>
		<meta content="0" name="dtb:maxPageNumber"/>
	</head>
	<docTitle>
		<text>${plain(book.title)}</text>
	</docTitle>
	<navMap>
$points
	</navMap>
</ncx>
""".toByteArray()
    }

    private val CONTAINER = """<?xml version="1.0" encoding="utf-8"?>
<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container" version="1.0">
	<rootfiles>
		<rootfile full-path="epub/content.opf" media-type="application/oebps-package+xml"/>
	</rootfiles>
</container>
""".toByteArray()

    /** Zips the tree into an .epub (mimetype first and stored, as the spec requires). */
    fun write(book: Book, tree: EpubTree, compat: Boolean, ncx: Boolean): ByteArray {
        val files = LinkedHashMap(tree.files)
        if (ncx) files["toc.ncx"] = renderNcx(book, tree)
        val opf = renderOpf(book, tree.withFiles(files), compat, ncx)
        return Zip.write(buildList {
            add("mimetype" to "application/epub+zip".toByteArray())
            add("META-INF/container.xml" to CONTAINER)
            add("epub/content.opf" to opf)
            for (p in files.keys.sorted()) add("epub/$p" to files.getValue(p))
        }, storedFirst = true)
    }
}

object Zip {
    fun write(entries: List<Pair<String, ByteArray>>, storedFirst: Boolean = false): ByteArray {
        val bos = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(bos).use { z ->
            for ((i, e) in entries.withIndex()) {
                val (name, data) = e
                val entry = java.util.zip.ZipEntry(name)
                entry.time = 315532800000L + 86400000L // fixed timestamp: reproducible files
                if (storedFirst && i == 0) {
                    entry.method = java.util.zip.ZipEntry.STORED
                    entry.size = data.size.toLong()
                    entry.compressedSize = data.size.toLong()
                    entry.crc = java.util.zip.CRC32().also { it.update(data) }.value
                } else entry.method = java.util.zip.ZipEntry.DEFLATED
                z.putNextEntry(entry)
                z.write(data)
                z.closeEntry()
            }
        }
        return bos.toByteArray()
    }

    fun read(data: ByteArray): LinkedHashMap<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        java.util.zip.ZipInputStream(data.inputStream()).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                if (!e.isDirectory) out[e.name] = z.readBytes()
            }
        }
        return out
    }
}
