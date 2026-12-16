package io.github.archydre.colophon.core.cover

import io.github.archydre.colophon.core.font.TrueType
import io.github.archydre.colophon.core.graphics.Path
import io.github.archydre.colophon.core.graphics.Svg
import io.github.archydre.colophon.core.image.ImageCodec
import io.github.archydre.colophon.core.image.Png
import io.github.archydre.colophon.core.text.Typogrify
import io.github.archydre.colophon.core.util.stripTags
import io.github.archydre.colophon.core.util.unescapeHtml
import java.security.MessageDigest

/**
 * Cover, title page and logo as SVG with the text set as curves (as SE does), in the 2:3 ratio SE
 * uses. Fonts: League Spartan (titles) and Sorts Mill Goudy (the "by"), both bundled (OFL).
 */
object Cover {
    const val W = 1400.0
    const val H = 2100.0

    private fun plain(s: String) = unescapeHtml(stripTags(s)).replace(Typogrify.WJ, "").replace(Typogrify.HAIR, "")

    private fun wrap(text: String, font: TrueType, size: Double, width: Double): List<String> {
        val lines = ArrayList<String>()
        var cur = ""
        for (w in text.split(Regex("\\s+")).filter { it.isNotEmpty() }) {
            val t = "$cur $w".trim()
            if (font.width(t, size) <= width || cur.isEmpty()) cur = t else { lines.add(cur); cur = w }
        }
        if (cur.isNotEmpty()) lines.add(cur)
        return lines
    }

    private fun fit(text: String, font: TrueType, width: Double, start: Double, minimum: Double, maxLines: Int): Pair<Double, List<String>> {
        var size = start
        while (size > minimum) {
            val lines = wrap(text, font, size, width)
            if (lines.size <= maxLines && lines.all { font.width(it, size) <= width }) return size to lines
            size -= 4
        }
        return minimum to wrap(text, font, minimum, width)
    }

    /** HLS to RGB, as Python's colorsys. */
    private fun hls(h: Double, l: Double, s: Double): Int {
        fun v(m1: Double, m2: Double, hue0: Double): Double {
            val hue = ((hue0 % 1.0) + 1.0) % 1.0
            return when {
                hue < 1.0 / 6 -> m1 + (m2 - m1) * hue * 6
                hue < 0.5 -> m2
                hue < 2.0 / 3 -> m1 + (m2 - m1) * (2.0 / 3 - hue) * 6
                else -> m1
            }
        }
        val m2 = if (l <= 0.5) l * (1 + s) else l + s - l * s
        val m1 = 2 * l - m2
        val r = v(m1, m2, h + 1.0 / 3); val g = v(m1, m2, h); val b = v(m1, m2, h - 1.0 / 3)
        return (0xff shl 24) or ((r * 255).toInt() shl 16) or ((g * 255).toInt() shl 8) or (b * 255).toInt()
    }

    /** Base and accent colours derived from the title (stable for the same book). */
    fun palette(seed: String): Pair<Int, Int> {
        val d = MessageDigest.getInstance("SHA-1").digest(seed.toByteArray())
        val h = ((d[0].toLong() and 0xff) shl 24) or ((d[1].toLong() and 0xff) shl 16) or ((d[2].toLong() and 0xff) shl 8) or (d[3].toLong() and 0xff)
        val hue = (h % 360) / 360.0
        return hls(hue, 0.28, 0.45) to hls((hue + 0.08) % 1, 0.45, 0.35)
    }

    private fun mime(data: ByteArray): String? = when {
        data.size > 3 && data[0] == 0xff.toByte() && data[1] == 0xd8.toByte() -> "image/jpeg"
        data.size > 8 && data[0] == 0x89.toByte() && data[1] == 'P'.code.toByte() -> "image/png"
        else -> null
    }

    fun coverSvg(title0: String, author0: String, background: ByteArray?, codec: ImageCodec): String {
        val title = plain(title0); val author = plain(author0)
        val svg = Svg(W, H, "The cover for $title, by $author")
        val bgMime = background?.let { mime(it) }
        if (background != null && bgMime != null && (Png.size(background) != null)) {
            // re-encode very large photos so the SVG stays reasonable
            val data = codec.decode(background)?.takeIf { it.width > 1600 }?.let { img ->
                val s = 1600.0 / img.width
                codec.encodeJpeg(img.scaled(1600, (img.height * s).toInt()), 88)
            }
            svg.coverImage(data ?: background, if (data != null) "image/jpeg" else bgMime)
        } else {
            val (base, accent) = palette(title + author)
            svg.rect(0.0, 0.0, W, H, base)
            // a quiet geometric pattern: concentric rings, as one path (outer edge clockwise, inner one counter-clockwise)
            val rings = Path()
            var r = 120.0
            while (r < 2600) {
                rings.circle(W * 0.85, H * 0.15, r + 3, true).circle(W * 0.85, H * 0.15, r - 3, false)
                r += 70
            }
            svg.fill(rings, accent, 0.35)
        }
        val font = TrueType.TITLE
        val (size, tlines) = fit(title.uppercase(), font, W - 200, 120.0, 56.0, 4)
        val asize = minOf(size * 0.55, 64.0)
        val alines = if (author.isNotEmpty() && author != "Unknown") wrap(author.uppercase(), font, asize, W - 200) else emptyList()
        val gap = size * 0.25
        val boxH = tlines.size * size * 1.05 + gap * 3 + alines.size * asize * 1.1 + 120
        val boxTop = H * 0.80 - boxH / 2
        svg.rect(0.0, boxTop, W, boxH, 0xff000000.toInt(), 0.75)
        val text = Path()
        var y = boxTop + 60 + size * 0.82
        for (l in tlines) {
            font.textPath(l, (W - font.width(l, size)) / 2, y, size, text)
            y += size * 1.05
        }
        y += gap * 2
        for (l in alines) {
            font.textPath(l, (W - font.width(l, asize)) / 2, y + asize * 0.6, asize, text)
            y += asize * 1.1
        }
        svg.fill(text, 0xffffffff.toInt())
        return svg.toString()
    }

    fun titlepageSvg(title0: String, author0: String): String {
        val title = plain(title0); val author = plain(author0)
        val font = TrueType.TITLE
        val (size, tlines) = fit(title.uppercase(), font, 1300.0, 100.0, 50.0, 5)
        val asize = 60.0
        val hasAuthor = author.isNotEmpty() && author != "Unknown"
        val alines = if (hasAuthor) wrap(author.uppercase(), font, asize, 1300.0) else emptyList()
        val height = 80 + size * 0.8 + tlines.size * size * 1.05 + (if (hasAuthor) 150 + alines.size * asize * 1.1 else 0.0) + 30
        val svg = Svg(W, Math.round(height).toDouble(), "The titlepage for $title, by $author")
        val text = Path()
        var y = 80 + size * 0.8
        for (l in tlines) {
            font.textPath(l, (W - font.width(l, size)) / 2, y, size, text)
            y += size * 1.05
        }
        if (hasAuthor) {
            y += 50
            val serif = TrueType.SERIF
            serif.textPath("BY", (W - serif.width("BY", 40.0)) / 2, y + 10, 40.0, text)
            y += 100
        }
        for (l in alines) {
            font.textPath(l, (W - font.width(l, asize)) / 2, y + asize * 0.6, asize, text)
            y += asize * 1.1
        }
        svg.fill(text, 0xff000000.toInt())
        return svg.toString()
    }

    /** Generic logo: a stylized open book plus the imprint's name. */
    fun logoSvg(name0: String): String {
        val name = plain(name0).ifEmpty { "Colophon" }
        val svg = Svg(400.0, 330.0, "The $name logo")
        val book = Path()
            .moveTo(40.0, 60.0).curveTo(120.0, 30.0, 170.0, 40.0, 200.0, 70.0).lineTo(200.0, 230.0)
            .curveTo(170.0, 200.0, 120.0, 190.0, 40.0, 220.0).lineTo(40.0, 60.0)
            .moveTo(360.0, 60.0).curveTo(280.0, 30.0, 230.0, 40.0, 200.0, 70.0)
            .moveTo(200.0, 230.0).curveTo(230.0, 200.0, 280.0, 190.0, 360.0, 220.0).lineTo(360.0, 60.0)
        svg.stroke(book, 0xff000000.toInt(), 10.0)
        val font = TrueType.TITLE
        val (size, lines) = fit(name.uppercase(), font, 380.0, 44.0, 20.0, 1)
        val text = Path()
        font.textPath(lines[0], (400 - font.width(lines[0], size)) / 2, 300.0, size, text)
        svg.fill(text, 0xff000000.toInt())
        return svg.toString()
    }

    fun svgToPng(svg: String, width: Int, codec: ImageCodec): ByteArray = codec.encodePng(Svg.render(svg, width, codec))

    /** JPEG if the platform can encode it, PNG otherwise (the caller names the file by the result). */
    fun svgToJpeg(svg: String, width: Int, codec: ImageCodec, quality: Int = 90): Pair<ByteArray, String> {
        val r = Svg.render(svg, width, codec, background = 0xffffffff.toInt())
        return codec.encodeJpeg(r, quality)?.let { it to "jpg" } ?: (codec.encodePng(r) to "png")
    }
}
