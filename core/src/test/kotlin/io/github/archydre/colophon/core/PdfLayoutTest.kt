package io.github.archydre.colophon.core

import io.github.archydre.colophon.core.layout.Clean
import io.github.archydre.colophon.core.layout.Line
import io.github.archydre.colophon.core.model.Book
import io.github.archydre.colophon.core.pdf.Align
import io.github.archydre.colophon.core.pdf.Faces
import io.github.archydre.colophon.core.pdf.ParaStyle
import io.github.archydre.colophon.core.pdf.Typesetter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PdfLayoutTest {
    private val typesetter = Typesetter(Faces.gentium(), null)

    @Test fun wordSpacingAcrossFontChanges() {
        val style = ParaStyle(align = Align.LEFT)
        val text = "From <i>The Ledger</i> and a re<i>print</i>."
        val line = typesetter.setParagraph(text, style, 270.0).single()
        assertEquals("From The Ledger and a reprint.", line.frags.joinToString("") { it.second.text })
        assertTrue(line.frags.filter { it.second.text == " " }.all { it.second.width > 0 })
    }

    @Test fun finalJustifiedLineUsesTheShrinkUsedToFitIt() {
        val html = "The last line stays inside the margin."
        val natural = typesetter.setParagraph(html, ParaStyle(align = Align.LEFT), 270.0).single().width
        val available = natural - 1.0
        val line = typesetter.setParagraph(html, ParaStyle(), available).single()
        assertEquals(available, line.width, 0.001)
        assertTrue(line.frags.filter { it.second.text != " " }.all { it.second.horizontalScale == 1.0 })
    }

    @Test fun indivisibleTokenFitsWithoutLosingAnExplicitLineBreak() {
        val token = "W".repeat(50)
        val lines = typesetter.setParagraph("$token<br/>Next line", ParaStyle(align = Align.LEFT), 120.0)
        assertEquals(listOf(token, "Next line"), lines.map { line -> line.frags.joinToString("") { it.second.text } })
        assertTrue(lines.all { it.width <= 120.001 })
    }

    @Test fun centeredStanzaInsideProseKeepsItsTwoLines() {
        fun line(x0: Double, x1: Double, y: Double, text: String) =
            Line(0, x0, y, x1, y + 10, 12.0, false, false, text, text, 0, 600.0, 800.0)
        val lines = listOf(
            line(90.0, 510.0, 100.0, "The prose continues along the full width of the page"),
            line(90.0, 310.0, 114.0, "and arrives at the quotation"),
            line(257.0, 343.0, 140.0, "Along the shore"),
            line(246.0, 354.0, 154.0, "The evening settles"),
            line(90.0, 510.0, 180.0, "and the narrator continues speaking along the column"),
            line(90.0, 510.0, 194.0, "without any further interruption to the running prose"),
            line(90.0, 309.0, 208.0, "until the end of the paragraph."),
        )
        val paragraphs = Clean.clean(lines).paras
        assertEquals(listOf(false, true, false), paragraphs.map { it.verse })
        assertEquals("Along the shore<br/>The evening settles", paragraphs[1].html)
        assertTrue(paragraphs[1].centered)
    }

    @Test fun legacyBookJsonDefaultsNewFields() {
        val book = Book.fromJson("""{"sections":[{"blocks":[{"kind":"verse","html":"First<br/>Second"}]}]}""")
        assertEquals("", book.firstPublication)
        assertEquals(false, book.sections.single().blocks.single().centered)
    }
}
