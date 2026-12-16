package io.github.archydre.colophon.cli

import java.io.File

/** `colophon serve [dir] [--port 8451]`: shares the converted books on the local network. */
fun serveMain(args: List<String>) {
    var dir = File("out")
    var port = io.github.archydre.colophon.core.server.LanServer.DEFAULT_PORT
    var i = 0
    while (i < args.size) {
        when (val a = args[i]) {
            "--port", "-p" -> port = args.getOrNull(++i)?.toIntOrNull() ?: fail("--port needs a number")
            else -> dir = File(a)
        }
        i++
    }
    if (!dir.isDirectory) fail("not a folder: $dir")
    val server = io.github.archydre.colophon.core.server.LanServer(
        io.github.archydre.colophon.core.server.LanServer.folderShelf(dir), port, log = { System.err.println("  $it") },
    ).start()
    println("Open this in the e-reader's browser (on the Kindle: Experimental Browser), on the same Wi-Fi:")
    for (u in server.urls()) println("  $u")
    println("Ctrl+C to stop.")
    Thread.currentThread().join()
}

/** `colophon debug-lines file.pdf FIRST LAST`: prints extracted lines (for tuning the heuristics). */
fun debugLines(args: List<String>) {
    val src = PdfBoxSource(java.io.File(args[0]))
    val first = args.getOrNull(1)?.toInt() ?: 0
    val last = args.getOrNull(2)?.toInt() ?: first
    val ex = io.github.archydre.colophon.core.layout.Extract.extract(object : io.github.archydre.colophon.core.layout.PdfSource by src {
        override val pageCount get() = last + 1
        override fun page(index: Int) = if (index < first) io.github.archydre.colophon.core.layout.PageContent(1.0, 1.0, emptyList(), emptyList()) else src.page(index)
    })
    for (l in ex.lines) println("p%d b%d x%.1f-%.1f y%.1f-%.1f s%.2f %s%s %s".format(l.page, l.block, l.x0, l.x1, l.y0, l.y1, l.size, if (l.bold) "B" else "", if (l.italic) "I" else "", l.html))
}

/** `colophon debug-html book.azw3 outdir`: dumps the HTML files an ebook is read as. */
fun debugHtml(args: List<String>) {
    val data = File(args[0]).readBytes()
    val content = if (io.github.archydre.colophon.core.input.MobiReader.isMobi(data)) io.github.archydre.colophon.core.input.MobiReader.read(data)
    else io.github.archydre.colophon.core.input.EpubReader.read(data)
    val out = File(args[1]).apply { mkdirs() }
    for (d in content.docs) File(out, d.path.replace('/', '_')).writeText(d.html)
    for (t in content.toc) println("${"  ".repeat(t.level - 1)}${t.title} -> ${t.path}#${t.fragment}")
}
