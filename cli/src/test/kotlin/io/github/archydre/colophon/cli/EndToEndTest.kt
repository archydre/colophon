package io.github.archydre.colophon.cli

import io.github.archydre.colophon.core.ConvertOptions
import io.github.archydre.colophon.core.Colophon
import io.github.archydre.colophon.core.Pipeline
import io.github.archydre.colophon.core.epub.Zip
import io.github.archydre.colophon.core.layout.Extract
import io.github.archydre.colophon.core.model.Block
import io.github.archydre.colophon.core.model.Book
import io.github.archydre.colophon.core.model.Section
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import org.apache.pdfbox.Loader
import org.apache.pdfbox.cos.COSArray
import org.apache.pdfbox.cos.COSDictionary
import org.apache.pdfbox.cos.COSInteger
import org.apache.pdfbox.cos.COSName
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDResources
import org.apache.pdfbox.pdmodel.common.PDStream
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName
import org.apache.pdfbox.text.PDFTextStripper
import org.apache.pdfbox.text.TextPosition
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * End to end: a synthetic "novel" PDF (no bookmarks; parts, chapters with titles on the next line,
 * a footnote, a scene break, an image, running heads and page numbers) is converted and checked.
 */
class EndToEndTest {
    companion object {
        private val pdf = File(EndToEndTest::class.java.getResource("/novel.pdf")!!.toURI())
        val book: Book by lazy { PdfBoxSource(pdf).use { Pipeline.fromPdf(it, "novel.pdf", ConvertOptions()) } }
        val outputs: Map<String, ByteArray> by lazy {
            Colophon.build(Book.fromJson(book.toJson()), setOf("advanced", "epub", "kepub", "azw3", "pdf"), JvmImageCodec).toMap()
        }
    }

    @Test fun metadataAndSlug() {
        assertEquals("jane-example_the-silent-valley", Colophon.slug(book))
        assertEquals(
            setOf(
                "jane-example_the-silent-valley.epub", "jane-example_the-silent-valley_advanced.epub",
                "jane-example_the-silent-valley.kepub.epub", "jane-example_the-silent-valley.azw3", "jane-example_the-silent-valley.pdf",
            ),
            outputs.keys,
        )
    }

    @Test fun structure() {
        assertEquals(listOf("part", "part", "epilogue"), book.sections.map { it.kind })
        val (p1, p2, _) = book.sections
        assertEquals(listOf("I" to "The Arrival", "II" to "Old Friends"), p1.children.map { it.number to it.title })
        assertEquals(listOf("III" to "The Storm"), p2.children.map { it.number to it.title })
    }

    @Test fun footnoteSceneBreakAndImage() {
        assertEquals(1, book.notes.size)
        assertTrue("real place" in book.notes[0].html)
        assertTrue(book.sections[0].children[1].blocks.any { it.kind == "break" })
        assertEquals(1, book.images.size)
        assertTrue(book.sections[1].children.any { c -> c.blocks.any { it.kind == "figure" } })
    }

    @Test fun epubContainer() {
        for ((name, data) in outputs) {
            if (name.endsWith(".azw3") || name.endsWith(".pdf")) continue
            val first = ZipInputStream(data.inputStream()).use { it.nextEntry!! }
            assertEquals("mimetype", first.name)
            assertEquals(ZipEntry.STORED, first.method)
            val files = Zip.read(data)
            assertEquals("application/epub+zip", files.getValue("mimetype").toString(Charsets.UTF_8))
            assertTrue("epub/content.opf" in files && "epub/toc.xhtml" in files)
            val compat = !name.contains("_advanced") && !name.endsWith(".kepub.epub")
            assertEquals(compat, "epub/toc.ncx" in files, name)
            val opf = files.getValue("epub/content.opf").toString(Charsets.UTF_8)
            for (m in Regex("href=\"([^\"]+)\"").findAll(opf)) assertTrue("epub/${m.groupValues[1]}" in files, m.groupValues[1])
        }
    }

    @Test fun noterefRoundTrip() {
        val files = Zip.read(outputs.getValue("jane-example_the-silent-valley.epub"))
        assertTrue("href=\"endnotes.xhtml#note-1\"" in files.getValue("epub/text/chapter-1.xhtml").toString(Charsets.UTF_8))
        assertTrue("href=\"chapter-1.xhtml#noteref-1\"" in files.getValue("epub/text/endnotes.xhtml").toString(Charsets.UTF_8))
    }

    @Test fun kepubSpans() {
        val files = Zip.read(outputs.getValue("jane-example_the-silent-valley.kepub.epub"))
        assertTrue("class=\"koboSpan\"" in files.getValue("epub/text/chapter-1.xhtml").toString(Charsets.UTF_8))
    }

    /** Every output format read back in gives the same book. */
    @Test fun roundTrips() {
        val base = book.allSections().map { it.title to it.blocks.size }
        for ((name, data) in outputs) {
            if (name.endsWith("_advanced.epub") || name.endsWith(".pdf")) continue
            val again = Pipeline.fromEbook(data, name)
            assertEquals(book.title, again.title, name)
            assertEquals(book.author, again.author, name)
            assertEquals(base.map { it.first }, again.allSections().map { it.title }, name)
            assertEquals(1, again.notes.size, name)
            assertTrue("real place" in again.notes[0].html, name)
        }
    }

    /** The typeset PDF, read back by the PDF heuristics, has the same parts and chapters. */
    @Test fun typesetPdf() {
        val pdf = outputs.getValue("jane-example_the-silent-valley.pdf")
        assertTrue(String(pdf, 0, 8, Charsets.ISO_8859_1).startsWith("%PDF-1.7"))
        val tmp = File.createTempFile("colophon", ".pdf").apply { writeBytes(pdf); deleteOnExit() }
        val again = PdfBoxSource(tmp).use { Pipeline.fromPdf(it, "again.pdf", ConvertOptions()) }
        fun shape(b: Book) = b.allSections().filter { it.kind in setOf("part", "chapter", "epilogue") }.map { Triple(it.kind, it.number, it.title) }
        assertEquals(shape(book), shape(again))
        assertEquals(book.title, again.title)
    }

    @Test fun customType1EncodingKeepsWordAndStyleBoundaries() {
        val file = File.createTempFile("colophon-type1", ".pdf")
        try {
            PDDocument().use { doc ->
                val roman = PDType1Font(FontName.TIMES_ROMAN)
                val italic = PDType1Font(FontName.TIMES_ITALIC)
                val customEncoding = COSDictionary().apply {
                    setItem(COSName.BASE_ENCODING, COSName.STANDARD_ENCODING)
                    setItem(COSName.DIFFERENCES, COSArray().apply {
                        add(COSInteger.get(2))
                        add(COSName.getPDFName("fi"))
                    })
                }
                val customFont = PDType1Font(COSDictionary(roman.cosObject).apply { setItem(COSName.ENCODING, customEncoding) })
                val page = PDPage().apply {
                    resources = PDResources().apply {
                        put(COSName.getPDFName("Roman"), customFont)
                        put(COSName.getPDFName("Italic"), italic)
                    }
                }
                doc.addPage(page)
                val secondRun = roman.getStringWidth("Transcribed fr") * 0.012f
                val emphasis = roman.getStringWidth("re") * 0.012f
                val commands = """
                    BT /Roman 12 Tf 1 0 0 1 72 700 Tm (Transcribed fr) Tj
                    $secondRun 0 Td [(om) -250] TJ /Italic 12 Tf (The Ledger) Tj
                    1 0 0 1 72 680 Tm /Roman 12 Tf (re) Tj $emphasis 0 Td /Italic 12 Tf (print) Tj
                    1 0 0 1 72 660 Tm /Roman 12 Tf (\002le) Tj ET
                """.trimIndent()
                page.setContents(PDStream(doc, commands.byteInputStream(Charsets.US_ASCII)))
                doc.save(file)
            }
            val lines = PdfBoxSource(file).use { Extract.extract(it).lines }
            assertEquals(listOf("Transcribed from The Ledger", "reprint", "file"), lines.map { it.text.trim() })
            assertEquals("Transcribed from <i>The Ledger</i>", lines[0].html)
            assertEquals("re<i>print</i>", lines[1].html)
        } finally {
            file.delete()
        }
    }

    @Test fun pdfTextHasSpacesAndPreservesOriginalPublicationCredit() {
        val chapter = Section(title = "The Ledger", blocks = mutableListOf(
            Block("p", "Transcribed from <i>The Ledger</i> and <i>The Archive</i> in re<i>print</i>."),
            Block("verse", "<i>First verse<br/>Second verse</i>", centered = true),
        ))
        val b = Book(title = "A short book", author = "Jane Example", sections = mutableListOf(chapter),
            firstPublication = "First published in the Annual Review, November 1909")
        val outputs = Colophon.build(b, setOf("pdf", "epub"), JvmImageCodec).toMap()
        Loader.loadPDF(outputs.getValue("jane-example_a-short-book.pdf")).use { doc ->
            val text = PDFTextStripper().getText(doc).replace(Regex("\\s+"), " ")
            assertTrue("Transcribed from The Ledger and The Archive in reprint." in text, text)
            assertTrue("First verse Second verse" in text, text)
            assertTrue(b.firstPublication in text, text)
            val encodedText = StringBuilder()
            val stripper = object : PDFTextStripper() {
                override fun processTextPosition(text: TextPosition) {
                    encodedText.append(text.unicode)
                }
            }
            stripper.getText(doc)
            assertTrue("Transcribed from The Ledger and The Archive in reprint." in encodedText, encodedText.toString())
        }
        val files = Zip.read(outputs.getValue("jane-example_a-short-book.epub"))
        assertTrue(files.getValue("epub/text/colophon.xhtml").toString(Charsets.UTF_8).contains(b.firstPublication))
        assertFalse("title" in Pipeline.cleanMeta(mapOf("title" to "A-short-book.dvi")))
    }
}
