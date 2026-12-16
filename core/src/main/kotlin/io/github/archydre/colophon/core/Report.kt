package io.github.archydre.colophon.core

import io.github.archydre.colophon.core.model.Book
import io.github.archydre.colophon.core.util.stripTags

/** The human-readable review report (sections found, warnings, things to check). */
object Report {
    fun text(book: Book): String {
        val lines = mutableListOf(
            "${book.title} — ${book.author}", "Source: ${book.source}", "Words: ${"%,d".format(book.wordCount())}", "",
            "SECTIONS FOUND",
        )
        for (s in book.sections) {
            val words = s.blocks.sumOf { Book.wordsIn(it.html) }
            lines.add("  [${s.kind}] ${stripTags(s.tocLabel())}  (p. ${s.page}, $words words)")
            for (c in s.children) {
                val w = c.blocks.sumOf { Book.wordsIn(it.html) }
                lines.add("      [${c.kind}] ${stripTags(c.tocLabel())}  (p. ${c.page}, $w words)")
            }
        }
        lines += listOf("", "Notes: ${book.notes.size}", "Images: ${book.images.size}", "", "WARNINGS AND THINGS TO REVIEW")
        lines += book.report.map { "  - $it" }.ifEmpty { listOf("  (none)") }
        val long = book.allSections().flatMap { s -> s.blocks.filter { it.html.length > 4000 } }
        for (b in long.take(10)) lines.add("  - Very long paragraph on p. ${b.page} (${b.html.length} characters): maybe wrongly joined.")
        lines += listOf("", "To fix: edit book.json (titles, section kinds, blocks) and rebuild from it.")
        return lines.joinToString("\n") + "\n"
    }
}
