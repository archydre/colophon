package io.github.archydre.colophon.cli

import io.github.archydre.colophon.core.ConvertOptions
import io.github.archydre.colophon.core.Log
import io.github.archydre.colophon.core.Pipeline
import io.github.archydre.colophon.core.model.Book
import java.io.File

object Inputs {
    fun load(file: File, opts: ConvertOptions, log: Log): Book = when (file.extension.lowercase()) {
        "pdf" -> PdfBoxSource(file).use { Pipeline.fromPdf(it, file.name, opts, log) }
        else -> Pipeline.fromEbook(file.readBytes(), file.name, opts, log)
    }
}
