package io.github.archydre.colophon.cli

import io.github.archydre.colophon.core.ConvertOptions
import io.github.archydre.colophon.core.Log
import io.github.archydre.colophon.core.Pipeline
import io.github.archydre.colophon.core.model.Book
import java.io.File
import kotlin.system.exitProcess

private const val USAGE = """colophon: turns a PDF, EPUB, MOBI or AZW3 into a carefully typeset ebook in the
style of Standard Ebooks (EPUB, advanced EPUB, KEPUB, AZW3) plus a typeset PDF.

Usage:
  colophon book.pdf                      # writes everything to ./out/<author>_<title>/
  colophon book.epub --title "X" --author "Y" --public-domain
  colophon out/<slug>/book.json          # rebuild after editing the JSON by hand
  colophon serve [dir] [--port 8451]     # share the books on the local network (Kindle browser)

Options:
  -o, --output DIR       output folder (default: ./out)
  --title, --subtitle, --author, --lang, --year, --publisher, --description, --rights TEXT
  --subject TEXT         subject (repeatable)
  --public-domain        public-domain work (adds a CC0 Uncopyright page)
  --fiction / --non-fiction
  --cover IMAGE          background image for the cover (jpg/png)
  --cover-from-pdf       use the PDF's first page as the cover background
  --formats LIST         comma-separated: epub,advanced,kepub,azw3,pdf (default: all)
  --json-only            only write book.json and report.txt
"""

class Args(
    val input: File,
    val output: File,
    val opts: ConvertOptions,
    val formats: Set<String>,
    val jsonOnly: Boolean,
)

fun parseArgs(argv: List<String>): Args {
    var input: File? = null
    var output = File("out")
    var o = ConvertOptions()
    val subjects = mutableListOf<String>()
    var formats = ALL_FORMATS.toSet()
    var jsonOnly = false
    var coverPath: File? = null
    var i = 0
    fun value(): String = argv.getOrNull(++i) ?: fail("missing value for ${argv[i - 1]}")
    while (i < argv.size) {
        when (val a = argv[i]) {
            "-h", "--help" -> { print(USAGE); exitProcess(0) }
            "-o", "--output" -> output = File(value())
            "--title" -> o = o.copy(title = value())
            "--subtitle" -> o = o.copy(subtitle = value())
            "--author" -> o = o.copy(author = value())
            "--lang" -> o = o.copy(lang = value())
            "--year" -> o = o.copy(year = value())
            "--publisher" -> o = o.copy(publisher = value())
            "--description" -> o = o.copy(description = value())
            "--rights" -> o = o.copy(rights = value())
            "--subject" -> subjects.add(value())
            "--public-domain" -> o = o.copy(publicDomain = true)
            "--fiction" -> o = o.copy(fiction = true)
            "--non-fiction" -> o = o.copy(fiction = false)
            "--cover" -> coverPath = File(value())
            "--cover-from-pdf" -> o = o.copy(coverFromFirstPage = true)
            "--formats" -> formats = value().split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet()
            "--json-only" -> jsonOnly = true
            else -> if (a.startsWith("-")) fail("unknown option: $a") else input = File(a)
        }
        i++
    }
    val bad = formats - ALL_FORMATS.toSet()
    if (bad.isNotEmpty()) fail("unknown formats: ${bad.sorted().joinToString()}")
    val inp = input ?: fail("no input file\n\n$USAGE")
    if (!inp.exists()) fail("file not found: $inp")
    coverPath?.let { o = o.copy(cover = it.readBytes()) }
    return Args(inp, output, o.copy(subjects = subjects), formats, jsonOnly)
}

val ALL_FORMATS = listOf("epub", "advanced", "kepub", "azw3", "pdf")

fun fail(msg: String): Nothing {
    System.err.println("colophon: $msg")
    exitProcess(1)
}

val stderrLog = Log { System.err.println("\u001b[2m›\u001b[0m $it") }

fun main(argv: Array<String>) {
    if (argv.firstOrNull() == "debug-lines") { debugLines(argv.drop(1)); return }
    if (argv.firstOrNull() == "debug-html") { debugHtml(argv.drop(1)); return }
    if (argv.firstOrNull() == "serve") {
        serveMain(argv.drop(1))
        return
    }
    val args = parseArgs(argv.toList())
    val src = args.input
    val book: Book
    val outdir: File
    if (src.extension.lowercase() == "json") {
        book = Book.fromJson(src.readText())
        Pipeline.applyOptions(book, args.opts)
        outdir = src.absoluteFile.parentFile
    } else {
        book = Inputs.load(src, args.opts, stderrLog)
        outdir = File(args.output, Outputs.slug(book))
    }
    outdir.mkdirs()
    File(outdir, "book.json").writeText(book.toJson())
    val made = if (args.jsonOnly) emptyList() else Outputs.buildAll(book, outdir, args.formats, stderrLog)
    val report = Outputs.writeReport(book, outdir)
    println("\n${book.title} — ${book.author}: ${book.allSections().size} sections, ${"%,d".format(book.wordCount())} words")
    for (p in made) println("  $p  (${p.length() / 1024} KB)")
    println("  $report")
    println("  ${File(outdir, "book.json")}  (edit it and run `colophon ${File(outdir, "book.json")}` to rebuild)")
}
