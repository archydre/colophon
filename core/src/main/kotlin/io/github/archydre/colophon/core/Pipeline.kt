package io.github.archydre.colophon.core

import io.github.archydre.colophon.core.input.EbookContent
import io.github.archydre.colophon.core.input.EpubReader
import io.github.archydre.colophon.core.input.HtmlDoc
import io.github.archydre.colophon.core.input.HtmlFrontend
import io.github.archydre.colophon.core.input.MobiReader
import io.github.archydre.colophon.core.layout.Clean
import io.github.archydre.colophon.core.layout.Extract
import io.github.archydre.colophon.core.layout.PdfSource
import io.github.archydre.colophon.core.model.Book
import io.github.archydre.colophon.core.structure.Structure
import io.github.archydre.colophon.core.util.pyStrip
import io.github.archydre.colophon.core.util.rx

/** User-supplied metadata and choices; anything left null keeps what was detected. */
data class ConvertOptions(
    val title: String? = null,
    val subtitle: String? = null,
    val author: String? = null,
    val lang: String? = null,
    val year: String? = null,
    val publisher: String? = null,
    val description: String? = null,
    val subjects: List<String> = emptyList(),
    val rights: String? = null,
    val publicDomain: Boolean = false,
    val fiction: Boolean? = null,
    val cover: ByteArray? = null,
    val coverFromFirstPage: Boolean = false,
)

fun interface Log {
    fun info(msg: String)

    companion object {
        val NONE = Log { }
    }
}

object Pipeline {
    private val JUNK_TITLES = rx("^(untitled|microsoft word|document\\d*|.*\\.(docx?|indd|pdf|tex|dvi)$)", ignoreCase = true)

    fun cleanMeta(meta: Map<String, String>): MutableMap<String, String> {
        val out = HashMap<String, String>()
        val t = meta["title"].orEmpty().pyStrip()
        if (t.isNotEmpty() && JUNK_TITLES.find(t)?.range?.first != 0) out["title"] = t
        val a = meta["author"].orEmpty().pyStrip()
        if (a.isNotEmpty() && a.lowercase() !in setOf("unknown", "author", "admin", "user")) out["author"] = a
        meta["subject"]?.pyStrip()?.takeIf { it.isNotEmpty() }?.let { out["description"] = it }
        return out
    }

    fun fromPdf(src: PdfSource, sourceName: String, opts: ConvertOptions = ConvertOptions(), log: Log = Log.NONE): Book {
        val report = mutableListOf<String>()
        log.info("Extracting $sourceName…")
        val ex = Extract.extract(src)
        report += ex.warnings
        log.info("${ex.pageCount} pages, ${ex.lines.size} lines, ${ex.images.size} images")

        val cl = Clean.clean(ex.lines)
        log.info("Body at ${cl.bodySize}pt; ${cl.paras.size} paragraphs; ${cl.stats["removed_running_heads"]} running heads removed; ${cl.stats["footnotes"]} notes")

        val meta = cleanMeta(ex.metadata)
        opts.title?.let { meta["title"] = it }
        opts.author?.let { meta["author"] = it }

        val heads = Structure.detectHeadings(cl.paras, cl.bodySize, ex.outline, report)
        val book = Structure.assemble(cl.paras, heads, cl, meta, report)
        book.images = ex.images
        book.source = sourceName
        book.subtitle = meta["subtitle"].orEmpty()
        book.year = meta["year"].orEmpty()
        book.description = meta["description"].orEmpty()
        book.lang = guessLang(cl.paras)
        if (opts.coverFromFirstPage) book.coverImage = ex.firstPagePng
        val removedSample = cl.removed.filter { it.pyStrip().any { c -> !c.isDigit() } }.toSortedSet().take(12)
        book.report = (report + "Removed as running head/footer (sample): $removedSample").toMutableList()
        applyOptions(book, opts)
        return book
    }

    /** EPUB, MOBI, AZW3/KF8 or a plain HTML file. */
    fun fromEbook(data: ByteArray, sourceName: String, opts: ConvertOptions = ConvertOptions(), log: Log = Log.NONE): Book {
        log.info("Reading $sourceName…")
        val content = when {
            data.size > 4 && data[0] == 'P'.code.toByte() && data[1] == 'K'.code.toByte() -> EpubReader.read(data)
            MobiReader.isMobi(data) -> MobiReader.read(data)
            looksLikeHtml(data) -> EbookContent(listOf(HtmlDoc("index.html", data.toString(Charsets.UTF_8))), emptyList(), emptyMap(), emptyList(), emptyMap(), null)
            else -> throw IllegalArgumentException("Unsupported file: $sourceName (expected PDF, EPUB, MOBI, AZW3 or HTML)")
        }
        val report = content.warnings.toMutableList()
        val fe = HtmlFrontend(content).run()
        val cl = fe.cleaned
        log.info("${content.docs.size} files, ${cl.paras.size} paragraphs, ${fe.images.size} images, ${cl.notes.size} notes")
        val meta = HashMap<String, String>()
        content.meta["title"]?.takeIf { it.isNotBlank() && JUNK_TITLES.find(it)?.range?.first != 0 }?.let { meta["title"] = it }
        content.meta["author"]?.takeIf { it.isNotBlank() && it.lowercase() !in setOf("unknown", "author") }?.let { meta["author"] = it }
        opts.title?.let { meta["title"] = it }
        opts.author?.let { meta["author"] = it }
        val heads = Structure.detectHeadings(cl.paras, cl.bodySize, fe.outline, report)
        val book = Structure.assemble(cl.paras, heads, cl, meta, report)
        // a leftover half-title page (just the book's title, nothing under it)
        book.sections.removeAll { s -> s.blocks.isEmpty() && s.children.isEmpty() && s.number.isEmpty() && Structure.norm(s.title) == Structure.norm(book.title) }
        book.images = fe.images
        book.source = sourceName
        book.year = content.meta["year"] ?: meta["year"].orEmpty()
        book.description = content.meta["description"].orEmpty()
        book.publisher = ""
        content.meta["subjects"]?.let { s -> book.subjects = s.split("\n").filter { it.isNotBlank() }.toMutableList() }
        book.lang = content.meta["lang"]?.takeIf { it.isNotBlank() } ?: guessLang(cl.paras)
        if (content.cover != null) book.coverImage = content.cover
        book.report = report
        applyOptions(book, opts)
        return book
    }

    private fun looksLikeHtml(data: ByteArray): Boolean {
        val head = String(data, 0, minOf(data.size, 1024), Charsets.UTF_8).lowercase()
        return "<html" in head || "<!doctype html" in head || "<body" in head
    }

    private val EN = setOf("the", "and", "of", "to", "was", "he", "that", "it", "his", "with", "had", "you")
    private val PT = setOf("de", "que", "não", "uma", "com", "para", "os", "se", "na", "ele", "mas", "foi", "como", "você")
    private val ES = setOf("que", "los", "las", "del", "por", "una", "con", "para", "pero", "él", "fue", "como", "usted")

    /** A cheap guess from the most common words (only en, pt and es are told apart). */
    fun guessLang(paras: List<io.github.archydre.colophon.core.layout.Para>): String {
        var en = 0; var pt = 0; var es = 0
        for (p in paras.take(400)) for (w in p.text.lowercase().split(Regex("[^\\p{L}]+"))) {
            if (w in EN) en++
            if (w in PT) pt++
            if (w in ES) es++
        }
        return when {
            pt > en && pt >= es -> "pt-BR"
            es > en && es > pt -> "es"
            else -> "en-US"
        }
    }


    fun applyOptions(book: Book, o: ConvertOptions) {
        o.title?.let { book.title = it }
        o.subtitle?.let { book.subtitle = it }
        o.author?.let { book.author = it }
        o.year?.let { book.year = it }
        o.publisher?.let { book.publisher = it }
        o.description?.let { book.description = it }
        o.rights?.let { book.rights = it }
        o.lang?.let { book.lang = it }
        if (o.subjects.isNotEmpty()) book.subjects = o.subjects.toMutableList()
        if (o.publicDomain) book.publicDomain = true
        o.fiction?.let { book.fiction = it }
        o.cover?.let { book.coverImage = it }
    }
}
