package io.github.archydre.colophon.core.input

import io.github.archydre.colophon.core.epub.Xml
import io.github.archydre.colophon.core.epub.Zip
import io.github.archydre.colophon.core.input.HtmlFrontend.Companion.resolvePath
import org.jsoup.nodes.Element

/** Reads an EPUB (2 or 3): spine documents, CSS, images, table of contents and metadata. */
object EpubReader {
    fun read(data: ByteArray): EbookContent {
        val files = Zip.read(data)
        files["META-INF/encryption.xml"]?.let { enc ->
            val refs = Regex("URI=\"([^\"]+)\"").findAll(enc.toString(Charsets.UTF_8)).map { it.groupValues[1] }.toList()
            if (refs.any { !it.lowercase().matches(Regex(".*\\.(otf|ttf|woff2?)$")) }) {
                throw DrmException("This EPUB is DRM-protected (encrypted). Colophon can only read DRM-free books.")
            }
        }
        val container = files["META-INF/container.xml"]?.toString(Charsets.UTF_8) ?: error("not an EPUB: no META-INF/container.xml")
        val opfPath = Regex("full-path=\"([^\"]+)\"").find(container)?.groupValues?.get(1) ?: error("not an EPUB: no rootfile")
        val opf = Xml.parse(files[opfPath]?.toString(Charsets.UTF_8) ?: error("missing $opfPath"))

        fun dc(name: String): List<String> = opf.getElementsByTag("dc:$name").map { it.text().trim() }.filter { it.isNotEmpty() }
        val meta = HashMap<String, String>()
        dc("title").firstOrNull()?.let { meta["title"] = it }
        val creators = opf.getElementsByTag("dc:creator")
        (creators.firstOrNull { c -> c.attr("opf:role").let { it.isEmpty() || it == "aut" } } ?: creators.firstOrNull())
            ?.text()?.trim()?.let { meta["author"] = it }
        dc("language").firstOrNull()?.let { meta["lang"] = it }
        dc("description").firstOrNull()?.let { meta["description"] = org.jsoup.Jsoup.parse(it).text() }
        dc("publisher").firstOrNull()?.let { meta["publisher"] = it }
        // dc:date is usually the ebook's own release date, not the work's: don't use it as the year
        dc("subject").takeIf { it.isNotEmpty() }?.let { meta["subjects"] = it.joinToString("\n") }

        class Item(val id: String, val path: String, val media: String, val props: String)
        val manifest = opf.getElementsByTag("item").map {
            Item(it.attr("id"), resolvePath(opfPath, it.attr("href")), it.attr("media-type"), it.attr("properties"))
        }
        val byId = manifest.associateBy { it.id }
        val nav = manifest.firstOrNull { "nav" in it.props.split(" ") }

        val docs = ArrayList<HtmlDoc>()
        for (ref in opf.getElementsByTag("itemref")) {
            val item = byId[ref.attr("idref")] ?: continue
            if (ref.attr("linear") == "no" || item === nav) continue
            if ("html" !in item.media && !item.path.endsWith("html")) continue
            val bytes = files[item.path] ?: continue
            docs.add(HtmlDoc(item.path, bytes.toString(Charsets.UTF_8)))
        }
        val css = manifest.filter { it.media == "text/css" }.mapNotNull { files[it.path]?.toString(Charsets.UTF_8) }
        val resources = manifest.filter { it.media.startsWith("image/") }.mapNotNull { i -> files[i.path]?.let { i.path to it } }.toMap()

        val coverItem = manifest.firstOrNull { "cover-image" in it.props.split(" ") }
            ?: opf.getElementsByTag("meta").firstOrNull { it.attr("name") == "cover" }?.attr("content")?.let { byId[it] }
        val cover = coverItem?.let { files[it.path] }?.takeIf { coverItem.media.startsWith("image/") }

        val toc = ArrayList<TocItem>()
        if (nav != null) files[nav.path]?.let { navToc(nav.path, it.toString(Charsets.UTF_8), toc) }
        if (toc.isEmpty()) {
            val ncxId = opf.getElementsByTag("spine").firstOrNull()?.attr("toc")
            val ncx = byId[ncxId] ?: manifest.firstOrNull { it.media == "application/x-dtbncx+xml" }
            if (ncx != null) files[ncx.path]?.let { ncxToc(ncx.path, it.toString(Charsets.UTF_8), toc) }
        }
        return EbookContent(docs, css, resources, toc, meta, cover)
    }

    private fun navToc(path: String, xml: String, out: MutableList<TocItem>) {
        val doc = org.jsoup.Jsoup.parse(xml)
        val nav = doc.getElementsByTag("nav").firstOrNull { "toc" in it.attr("epub:type") } ?: doc.getElementsByTag("nav").firstOrNull() ?: return
        fun walk(ol: Element, level: Int) {
            for (li in ol.children().filter { it.tagName() == "li" }) {
                val a = li.children().firstOrNull { it.tagName() == "a" || it.tagName() == "span" }
                val href = a?.attr("href").orEmpty()
                if (a != null && href.isNotEmpty()) out.add(TocItem(level, a.text().trim(), resolvePath(path, href.substringBefore('#')), href.substringAfter('#', "")))
                li.children().firstOrNull { it.tagName() == "ol" }?.let { walk(it, level + 1) }
            }
        }
        nav.getElementsByTag("ol").firstOrNull()?.let { walk(it, 1) }
    }

    private fun ncxToc(path: String, xml: String, out: MutableList<TocItem>) {
        val doc = Xml.parse(xml)
        fun walk(parent: Element, level: Int) {
            for (np in parent.children().filter { it.tagName() == "navPoint" }) {
                val title = np.getElementsByTag("text").firstOrNull()?.text()?.trim().orEmpty()
                val src = np.getElementsByTag("content").firstOrNull()?.attr("src").orEmpty()
                if (src.isNotEmpty()) out.add(TocItem(level, title, resolvePath(path, src.substringBefore('#')), src.substringAfter('#', "")))
                walk(np, level + 1)
            }
        }
        doc.getElementsByTag("navMap").firstOrNull()?.let { walk(it, 1) }
    }
}
