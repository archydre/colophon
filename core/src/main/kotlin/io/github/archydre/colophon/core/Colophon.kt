package io.github.archydre.colophon.core

import io.github.archydre.colophon.core.epub.Compat
import io.github.archydre.colophon.core.epub.Epub
import io.github.archydre.colophon.core.epub.Kepub
import io.github.archydre.colophon.core.image.ImageCodec
import io.github.archydre.colophon.core.kindle.Azw3
import io.github.archydre.colophon.core.model.Book
import io.github.archydre.colophon.core.pdf.PdfBook

/** Entry point shared by the command line and the Android app. */
object Colophon {
    val FORMATS = listOf("epub", "advanced", "kepub", "azw3", "pdf")

    fun slug(book: Book): String = "${Epub.slugify(book.author)}_${Epub.slugify(book.title)}"

    /** Builds the requested formats; returns (file name, bytes) in a stable order. */
    fun build(book: Book, formats: Set<String>, codec: ImageCodec, log: Log = Log.NONE): List<Pair<String, ByteArray>> {
        val slug = slug(book)
        val out = ArrayList<Pair<String, ByteArray>>()
        log.info("Building the advanced EPUB…")
        val adv = Epub.buildAdvanced(book, codec)
        if ("advanced" in formats) out.add("${slug}_advanced.epub" to Epub.write(book, adv, compat = false, ncx = false))
        if (formats.any { it in setOf("epub", "kepub", "azw3", "pdf") }) {
            log.info("Building the compatible EPUB…")
            val compat = Compat.build(adv, codec)
            if ("epub" in formats) out.add("$slug.epub" to Epub.write(book, compat, compat = true, ncx = true))
            if ("kepub" in formats) {
                log.info("Building the KEPUB…")
                out.add("$slug.kepub.epub" to Epub.write(book, Kepub.build(compat), compat = true, ncx = false))
            }
            if ("azw3" in formats) {
                log.info("Building the AZW3 (Kindle)…")
                out.add("$slug.azw3" to Azw3.build(book, compat, codec))
            }
            if ("pdf" in formats) {
                log.info("Typesetting the PDF…")
                out.add("$slug.pdf" to PdfBook.build(book, compat, codec))
            }
        }
        return out
    }
}
