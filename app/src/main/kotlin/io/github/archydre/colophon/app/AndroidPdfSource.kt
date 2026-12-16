package io.github.archydre.colophon.app

import android.graphics.Bitmap
import com.tom_roush.pdfbox.contentstream.PDFStreamEngine
import com.tom_roush.pdfbox.contentstream.operator.DrawObject
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.contentstream.operator.state.Concatenate
import com.tom_roush.pdfbox.contentstream.operator.state.Restore
import com.tom_roush.pdfbox.contentstream.operator.state.Save
import com.tom_roush.pdfbox.contentstream.operator.state.SetGraphicsStateParameters
import com.tom_roush.pdfbox.contentstream.operator.state.SetMatrix
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.font.encoding.DictionaryEncoding
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode
import com.tom_roush.pdfbox.rendering.PDFRenderer
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import io.github.archydre.colophon.core.layout.Glyph
import io.github.archydre.colophon.core.layout.OutlineEntry
import io.github.archydre.colophon.core.layout.PageContent
import io.github.archydre.colophon.core.layout.PageImage
import io.github.archydre.colophon.core.layout.PdfSource
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.math.abs

/**
 * [PdfSource] on PdfBox-Android. A twin of the desktop `PdfBoxSource` (cli module): the same
 * glyph and image collection, on the Android port of PDFBox 2.
 */
class AndroidPdfSource(file: File) : PdfSource {
    private val doc: PDDocument = PDDocument.load(file)
    private val checkedFonts = Collections.newSetFromMap(IdentityHashMap<COSDictionary, Boolean>())

    override val pageCount: Int get() = doc.numberOfPages

    override fun page(index: Int): PageContent {
        val page = doc.getPage(index)
        val box = page.cropBox
        val glyphs = GlyphCollector(checkedFonts).collect(doc, index)
        val images = ImageCollector(page, box.height.toDouble(), box.lowerLeftY.toDouble()).collect()
        return PageContent(box.width.toDouble(), box.height.toDouble(), glyphs, images)
    }

    override val outline: List<OutlineEntry> by lazy {
        val out = ArrayList<OutlineEntry>()
        fun walk(node: PDOutlineNode, level: Int) {
            for (item in node.children()) {
                val pg = runCatching { item.findDestinationPage(doc)?.let { doc.pages.indexOf(it) + 1 } }.getOrNull() ?: 0
                out.add(OutlineEntry(level, item.title.orEmpty(), pg))
                walk(item, level + 1)
            }
        }
        doc.documentCatalog.documentOutline?.let { walk(it, 1) }
        out
    }

    override val metadata: Map<String, String> by lazy {
        val info = doc.documentInformation
        mapOf("title" to info.title.orEmpty(), "author" to info.author.orEmpty(), "subject" to info.subject.orEmpty())
    }

    override fun firstPagePng(): ByteArray? = runCatching {
        if (pageCount == 0) return null
        val bmp = PDFRenderer(doc).renderImageWithDPI(0, 150f)
        ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }.getOrNull()

    override fun close() = doc.close()
}

private class GlyphCollector(private val checkedFonts: MutableSet<COSDictionary>) : PDFTextStripper() {
    private val out = ArrayList<Glyph>()

    init {
        sortByPosition = false
        setSuppressDuplicateOverlappingText(false)
    }

    fun collect(doc: PDDocument, index: Int): List<Glyph> {
        startPage = index + 1
        endPage = index + 1
        getText(doc)
        return out
    }

    override fun processOperator(operator: Operator, operands: List<COSBase>) {
        if (operator.name == "Tf") {
            val name = operands.firstOrNull() as? COSName
            if (name != null) repairType1Widths(runCatching { resources.getFont(name) }.getOrNull() as? PDType1Font)
        }
        super.processOperator(operator, operands)
    }

    private fun repairType1Widths(font: PDType1Font?) {
        val dictionary = font?.cosObject ?: return
        if (!checkedFonts.add(dictionary) || dictionary.containsKey(COSName.WIDTHS) || font.isEmbedded) return
        val encoding = font.encoding as? DictionaryEncoding ?: return
        if (encoding.differences.isEmpty() || font.isStandard14) return
        // A custom encoding can send PDFBox to a substitute font for its advances.
        // Use the original font's metrics before the text matrix advances past any glyph.
        val metrics = runCatching { Type1Metrics(dictionary).standardMetrics() }.getOrNull() ?: return
        val widths = COSArray()
        for (code in 0..255) {
            val glyph = encoding.getName(code)
            val advance = metrics.getCharacterWidth(glyph).takeIf { it > 0 }
                ?: runCatching { font.getWidthFromFont(code) }.getOrDefault(metrics.averageCharacterWidth)
            widths.add(COSFloat(advance))
        }
        dictionary.setInt(COSName.FIRST_CHAR, 0)
        dictionary.setInt(COSName.LAST_CHAR, 255)
        dictionary.setItem(COSName.WIDTHS, widths)
    }

    override fun processTextPosition(tp: TextPosition) {
        val text = tp.unicode ?: return
        val m = tp.textMatrix
        val det = abs(m.scaleX.toDouble() * m.scaleY - m.shearX.toDouble() * m.shearY)
        val size = Math.sqrt(det).takeIf { it > 0.1 } ?: tp.fontSizeInPt.toDouble()
        val x = tp.xDirAdj.toDouble()
        val base = tp.yDirAdj.toDouble()
        val last = out.lastOrNull()
        if (last != null && last.text == text && abs(last.x - x) < size * 0.15 && abs(last.baseline - base) < size * 0.15) return
        val font = tp.font
        val desc = font?.fontDescriptor
        val name = font?.name.orEmpty().substringAfter('+')
        val lname = name.lowercase()
        val bold = (desc?.isForceBold == true) || (desc != null && desc.fontWeight >= 600f) ||
            listOf("bold", "black", "heavy", "semibold", "demi").any { it in lname }
        val italic = (desc?.isItalic == true) || "italic" in lname || "oblique" in lname
        val ascent = desc?.ascent?.let { it / 1000.0 }?.takeIf { it in 0.5..1.2 } ?: 0.8
        val descent = desc?.descent?.let { -it / 1000.0 }?.takeIf { it in 0.05..0.5 } ?: 0.2
        val space = runCatching { font?.spaceWidth?.let { it / 1000.0 * size } }.getOrNull()?.takeIf { it > 0 } ?: size * 0.25
        out.add(
            Glyph(text, x, base, tp.widthDirAdj.toDouble(), size, name, bold, italic, ascent, descent, space,
                rotated = tp.dir != 0f),
        )
    }
}

/** PdfBox-Android exposes the AFM lookup through PDFont's protected API. */
private class Type1Metrics(dictionary: COSDictionary) : PDType1Font(dictionary) {
    fun standardMetrics() = getStandard14AFM()
}

private class ImageCollector(private val page: PDPage, private val pageH: Double, private val lowerY: Double) : PDFStreamEngine() {
    private val out = ArrayList<PageImage>()

    init {
        addOperator(Concatenate())
        addOperator(DrawObject())
        addOperator(SetGraphicsStateParameters())
        addOperator(Save())
        addOperator(Restore())
        addOperator(SetMatrix())
    }

    fun collect(): List<PageImage> {
        runCatching { processPage(page) }
        return out
    }

    override fun processOperator(operator: Operator, operands: List<COSBase>) {
        if (operator.name == "Do") {
            val name = operands.firstOrNull() as? COSName ?: return
            val xobj = runCatching { resources.getXObject(name) }.getOrNull()
            if (xobj is PDImageXObject) {
                val ctm = graphicsState.currentTransformationMatrix
                val w = abs(ctm.scalingFactorX.toDouble())
                val h = abs(ctm.scalingFactorY.toDouble())
                val x0 = ctm.translateX.toDouble()
                val yBottom = ctm.translateY.toDouble() - lowerY
                val y0 = pageH - (yBottom + h)
                out.add(PageImage(x0, y0, x0 + w, y0 + h, xobj.cosObject) { encode(xobj) })
                return
            } else if (xobj is PDFormXObject) {
                showForm(xobj)
                return
            }
        }
        super.processOperator(operator, operands)
    }

    private fun encode(img: PDImageXObject): Pair<ByteArray, String>? = runCatching {
        val cs = img.colorSpace?.name
        if (img.suffix == "jpg" && img.softMask == null && (cs == "DeviceRGB" || cs == "DeviceGray")) {
            val raw = img.createInputStream(listOf(COSName.DCT_DECODE.name)).use { it.readBytes() }
            return@runCatching raw to "jpg"
        }
        val bmp = img.image ?: return@runCatching null
        ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray() to "png"
    }.getOrNull()
}
