package io.github.archydre.colophon.app

import io.github.archydre.colophon.core.model.Book
import io.github.archydre.colophon.core.server.LanServer
import io.github.archydre.colophon.core.util.stripTags
import io.github.archydre.colophon.core.util.unescapeHtml
import java.io.File

/** A converted book in the library: a folder with its files, `book.json` and `report.txt`. */
class LibraryBook(val dir: File, val title: String, val author: String, val files: List<File>, val modified: Long) {
    val report: String get() = File(dir, "report.txt").takeIf { it.isFile }?.readText().orEmpty()
}

/** The app's book folder (private storage; files leave it only by sharing or saving). */
class Library(val root: File) {
    init { root.mkdirs() }

    fun books(): List<LibraryBook> = (root.listFiles() ?: emptyArray())
        .filter { it.isDirectory }
        .mapNotNull { d ->
            val files = (d.listFiles() ?: emptyArray()).filter { it.isFile && LanServer.isBookFile(it.name) }.sortedBy { order(it.name) }
            if (files.isEmpty()) return@mapNotNull null
            val meta = File(d, "book.json").takeIf { it.isFile }?.let { runCatching { Book.fromJson(it.readText()) }.getOrNull() }
            LibraryBook(
                d,
                meta?.title?.let { plain(it) } ?: d.name,
                meta?.author?.let { plain(it) }?.takeIf { it != "Unknown" }.orEmpty(),
                files,
                files.maxOf { it.lastModified() },
            )
        }
        .sortedByDescending { it.modified }

    fun delete(book: LibraryBook) { book.dir.deleteRecursively() }

    fun folderFor(slug: String): File = File(root, slug).apply { mkdirs() }

    private fun plain(s: String) = unescapeHtml(stripTags(s)).replace("⁠", "").trim()

    companion object {
        private val ORDER = listOf(".azw3", ".kepub.epub", "_advanced.epub", ".epub", ".pdf")
        fun order(name: String) = ORDER.indexOfFirst { name.endsWith(it) }.let { if (it < 0) ORDER.size else it }

        fun mime(name: String): String = LanServer.mimeType(name)

        fun label(name: String): String = when {
            name.endsWith(".azw3") -> "AZW3"
            name.endsWith(".kepub.epub") -> "KEPUB"
            name.endsWith("_advanced.epub") -> "EPUB 3"
            name.endsWith(".epub") -> "EPUB"
            name.endsWith(".pdf") -> "PDF"
            else -> name.substringAfterLast('.').uppercase()
        }
    }
}
