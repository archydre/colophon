package io.github.archydre.colophon.cli

import io.github.archydre.colophon.core.Log
import io.github.archydre.colophon.core.Report
import io.github.archydre.colophon.core.Colophon
import io.github.archydre.colophon.core.model.Book
import java.io.File

object Outputs {
    fun slug(book: Book): String = Colophon.slug(book)

    fun buildAll(book: Book, outdir: File, formats: Set<String>, log: Log): List<File> =
        Colophon.build(book, formats, JvmImageCodec, log).map { (name, data) ->
            File(outdir, name).also { it.writeBytes(data) }
        }

    fun writeReport(book: Book, outdir: File): File = File(outdir, "report.txt").also { it.writeText(Report.text(book)) }
}
