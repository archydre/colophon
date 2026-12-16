package io.github.archydre.colophon.core.graphics

import io.github.archydre.colophon.core.image.ImageCodec
import io.github.archydre.colophon.core.image.Raster
import java.util.Base64
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** A vector path with absolute commands (y grows down). */
class Path {
    sealed class Cmd {
        data class M(val x: Double, val y: Double) : Cmd()
        data class L(val x: Double, val y: Double) : Cmd()
        data class Q(val cx: Double, val cy: Double, val x: Double, val y: Double) : Cmd()
        data class C(val c1x: Double, val c1y: Double, val c2x: Double, val c2y: Double, val x: Double, val y: Double) : Cmd()
        data object Z : Cmd()
    }

    val cmds = ArrayList<Cmd>()
    fun moveTo(x: Double, y: Double) = apply { cmds.add(Cmd.M(x, y)) }
    fun lineTo(x: Double, y: Double) = apply { cmds.add(Cmd.L(x, y)) }
    fun quadTo(cx: Double, cy: Double, x: Double, y: Double) = apply { cmds.add(Cmd.Q(cx, cy, x, y)) }
    fun curveTo(c1x: Double, c1y: Double, c2x: Double, c2y: Double, x: Double, y: Double) = apply { cmds.add(Cmd.C(c1x, c1y, c2x, c2y, x, y)) }
    fun close() = apply { cmds.add(Cmd.Z) }
    fun isEmpty() = cmds.isEmpty()

    fun rect(x: Double, y: Double, w: Double, h: Double) = moveTo(x, y).lineTo(x + w, y).lineTo(x + w, y + h).lineTo(x, y + h).close()

    fun circle(cx: Double, cy: Double, r: Double, clockwise: Boolean = true) = apply {
        val k = 0.5522847498 * r
        if (clockwise) {
            moveTo(cx + r, cy)
            curveTo(cx + r, cy + k, cx + k, cy + r, cx, cy + r)
            curveTo(cx - k, cy + r, cx - r, cy + k, cx - r, cy)
            curveTo(cx - r, cy - k, cx - k, cy - r, cx, cy - r)
            curveTo(cx + k, cy - r, cx + r, cy - k, cx + r, cy)
        } else {
            moveTo(cx + r, cy)
            curveTo(cx + r, cy - k, cx + k, cy - r, cx, cy - r)
            curveTo(cx - k, cy - r, cx - r, cy - k, cx - r, cy)
            curveTo(cx - r, cy + k, cx - k, cy + r, cx, cy + r)
            curveTo(cx + k, cy + r, cx + r, cy + k, cx + r, cy)
        }
        close()
    }

    /** SVG path data, compact (one decimal place). */
    fun svg(): String = buildString {
        fun n(v: Double): String {
            val r = Math.round(v * 10) / 10.0
            return if (r == floor(r)) r.toLong().toString() else r.toString()
        }
        for (c in cmds) when (c) {
            is Cmd.M -> append('M').append(n(c.x)).append(' ').append(n(c.y))
            is Cmd.L -> append('L').append(n(c.x)).append(' ').append(n(c.y))
            is Cmd.Q -> append('Q').append(n(c.cx)).append(' ').append(n(c.cy)).append(' ').append(n(c.x)).append(' ').append(n(c.y))
            is Cmd.C -> append('C').append(n(c.c1x)).append(' ').append(n(c.c1y)).append(' ').append(n(c.c2x)).append(' ')
                .append(n(c.c2y)).append(' ').append(n(c.x)).append(' ').append(n(c.y))
            Cmd.Z -> append('Z')
        }
    }

    /** Polylines approximating the path (each subpath becomes one list of x,y pairs). */
    fun flatten(tolerance: Double = 0.25): List<DoubleArray> {
        val out = ArrayList<DoubleArray>()
        var cur = ArrayList<Double>()
        var x = 0.0; var y = 0.0; var sx = 0.0; var sy = 0.0
        fun flush() { if (cur.size >= 4) out.add(cur.toDoubleArray()); cur = ArrayList() }
        for (c in cmds) when (c) {
            is Cmd.M -> { flush(); x = c.x; y = c.y; sx = x; sy = y; cur.add(x); cur.add(y) }
            is Cmd.L -> { x = c.x; y = c.y; cur.add(x); cur.add(y) }
            is Cmd.Q -> {
                val d = hypot(c.cx - (x + c.x) / 2, c.cy - (y + c.y) / 2)
                val n = max(1, ceil(Math.sqrt(d / tolerance)).toInt()).coerceAtMost(64)
                for (i in 1..n) {
                    val t = i.toDouble() / n; val mt = 1 - t
                    cur.add(mt * mt * x + 2 * mt * t * c.cx + t * t * c.x); cur.add(mt * mt * y + 2 * mt * t * c.cy + t * t * c.y)
                }
                x = c.x; y = c.y
            }
            is Cmd.C -> {
                val d = max(hypot(c.c1x - x, c.c1y - y) + hypot(c.c2x - c.c1x, c.c2y - c.c1y) + hypot(c.x - c.c2x, c.y - c.c2y), 1.0)
                val n = max(2, ceil(Math.sqrt(d / tolerance) * 0.6).toInt()).coerceAtMost(128)
                for (i in 1..n) {
                    val t = i.toDouble() / n; val mt = 1 - t
                    val a = mt * mt * mt; val b = 3 * mt * mt * t; val cc = 3 * mt * t * t; val dd = t * t * t
                    cur.add(a * x + b * c.c1x + cc * c.c2x + dd * c.x); cur.add(a * y + b * c.c1y + cc * c.c2y + dd * c.y)
                }
                x = c.x; y = c.y
            }
            Cmd.Z -> { if (cur.isNotEmpty() && (x != sx || y != sy)) { cur.add(sx); cur.add(sy) }; x = sx; y = sy; flush() }
        }
        flush()
        return out
    }

    /**
     * Outline of the stroke of this path as a fillable path: a quad per segment plus a disc at
     * every vertex (round caps and joins). All pieces wind the same way, so nonzero fill unions them.
     */
    fun strokeOutline(width: Double, closedOnly: Boolean = false): Path {
        val out = Path()
        val r = width / 2
        for (poly in flatten(0.2)) {
            val n = poly.size / 2
            for (i in 0 until n - 1) {
                val x0 = poly[i * 2]; val y0 = poly[i * 2 + 1]; val x1 = poly[i * 2 + 2]; val y1 = poly[i * 2 + 3]
                val len = hypot(x1 - x0, y1 - y0)
                if (len < 1e-9) continue
                val nx = -(y1 - y0) / len * r; val ny = (x1 - x0) / len * r
                // clockwise in y-down coordinates, like circle(clockwise = true)
                out.moveTo(x0 + nx, y0 + ny).lineTo(x0 - nx, y0 - ny).lineTo(x1 - nx, y1 - ny).lineTo(x1 + nx, y1 + ny).close()
                if (signedArea(x0 + nx, y0 + ny, x0 - nx, y0 - ny, x1 - nx, y1 - ny) < 0) {
                    out.cmds.subList(out.cmds.size - 5, out.cmds.size).clear()
                    out.moveTo(x0 + nx, y0 + ny).lineTo(x1 + nx, y1 + ny).lineTo(x1 - nx, y1 - ny).lineTo(x0 - nx, y0 - ny).close()
                }
            }
            if (!closedOnly) for (i in 0 until n) discPoly(out, poly[i * 2], poly[i * 2 + 1], r)
        }
        return out
    }

    private fun signedArea(ax: Double, ay: Double, bx: Double, by: Double, cx: Double, cy: Double) = (bx - ax) * (cy - ay) - (by - ay) * (cx - ax)

    private fun discPoly(out: Path, cx: Double, cy: Double, r: Double) {
        val n = max(8, (r * 1.5).toInt()).coerceAtMost(48)
        for (i in 0..n) {
            val a = 2 * PI * i / n
            val x = cx + r * cos(a); val y = cy + r * sin(a)
            if (i == 0) out.moveTo(x, y) else out.lineTo(x, y)
        }
        out.close()
    }
}

/** Anti-aliased polygon filler (signed-area accumulation, like font-rs), nonzero-ish winding. */
object Rasterizer {
    fun fill(r: Raster, path: Path, argb: Int, scale: Double = 1.0, opacity: Double = 1.0) {
        val polys = path.flatten(0.25 / scale).map { p -> DoubleArray(p.size) { p[it] * scale } }
        if (polys.isEmpty()) return
        var minX = Double.MAX_VALUE; var minY = Double.MAX_VALUE; var maxX = -Double.MAX_VALUE; var maxY = -Double.MAX_VALUE
        for (p in polys) for (i in p.indices step 2) {
            minX = min(minX, p[i]); maxX = max(maxX, p[i]); minY = min(minY, p[i + 1]); maxY = max(maxY, p[i + 1])
        }
        val x0 = floor(minX).toInt().coerceIn(0, r.width); val x1 = ceil(maxX).toInt().coerceIn(0, r.width)
        val y0 = floor(minY).toInt().coerceIn(0, r.height); val y1 = ceil(maxY).toInt().coerceIn(0, r.height)
        val w = x1 - x0; val h = y1 - y0
        if (w <= 0 || h <= 0) return
        val acc = FloatArray(w * h + 2)
        for (p in polys) {
            val n = p.size / 2
            for (i in 0 until n) {
                val j = (i + 1) % n
                line(acc, w, h, (p[i * 2] - x0).coerceIn(0.0, w - 1e-3), p[i * 2 + 1] - y0,
                    (p[j * 2] - x0).coerceIn(0.0, w - 1e-3), p[j * 2 + 1] - y0)
            }
        }
        var a = 0f
        for (yy in 0 until h) for (xx in 0 until w) {
            a += acc[yy * w + xx]
            val cov = min(abs(a), 1f)
            if (cov > 0.002f) r.blend(x0 + xx, y0 + yy, argb, cov * opacity)
        }
    }

    private fun line(a: FloatArray, w: Int, h: Int, px0: Double, py0: Double, px1: Double, py1: Double) {
        if (abs(py0 - py1) <= 1e-9) return
        val dir: Float
        val ax: Double; val ay: Double; val bx: Double; val by: Double
        if (py0 < py1) { dir = 1f; ax = px0; ay = py0; bx = px1; by = py1 } else { dir = -1f; ax = px1; ay = py1; bx = px0; by = py0 }
        val dxdy = (bx - ax) / (by - ay)
        var x = ax
        val ystart = max(0, floor(ay).toInt())
        if (ay < 0) x -= ay * dxdy
        val yend = min(h, ceil(by).toInt())
        for (y in ystart until yend) {
            val line = y * w
            val dy = min((y + 1).toDouble(), by) - max(y.toDouble(), ay)
            val xnext = x + dxdy * dy
            val d = (dy * dir).toFloat()
            val (lo, hi) = if (x < xnext) x to xnext else xnext to x
            val lof = floor(lo); val loi = lof.toInt()
            val hic = ceil(hi); val hii = hic.toInt()
            if (hii <= loi + 1) {
                val xmf = (0.5 * (x + xnext) - lof).toFloat()
                val idx = line + loi
                if (idx >= 0 && idx + 1 < a.size) { a[idx] += d - d * xmf; a[idx + 1] += d * xmf }
            } else {
                val s = (1.0 / (hi - lo)).toFloat()
                val x0f = (lo - lof).toFloat()
                val a0 = 0.5f * s * (1 - x0f) * (1 - x0f)
                val x1f = (hi - hic + 1).toFloat()
                val am = 0.5f * s * x1f * x1f
                val idx = line + loi
                if (idx < 0) { x = xnext; continue }
                a[idx] += d * a0
                if (hii == loi + 2) a[idx + 1] += d * (1 - a0 - am)
                else {
                    val a1 = s * (1.5f - x0f)
                    a[idx + 1] += d * (a1 - a0)
                    for (xi in loi + 2 until hii - 1) a[line + xi] += d * s
                    val a2 = a1 + (hii - loi - 3) * s
                    a[line + hii - 1] += d * (1 - a2 - am)
                }
                if (line + hii < a.size) a[line + hii] += d * am
            }
            x = xnext
        }
    }
}

/**
 * The tiny SVG dialect our covers, title pages and logos use: rect, path (fill or stroke), circle
 * (stroke) and an embedded background image. [Svg.render] rasterizes exactly that dialect.
 */
class Svg(val width: Double, val height: Double, val title: String) {
    private val body = StringBuilder()

    private fun color(argb: Int) = "#%06x".format(argb and 0xffffff)
    private fun num(v: Double) = if (v == floor(v)) v.toLong().toString() else "%.2f".format(java.util.Locale.ROOT, v).trimEnd('0').trimEnd('.')

    fun rect(x: Double, y: Double, w: Double, h: Double, argb: Int, opacity: Double = 1.0) {
        body.append("<rect x=\"${num(x)}\" y=\"${num(y)}\" width=\"${num(w)}\" height=\"${num(h)}\" fill=\"${color(argb)}\"")
        if (opacity < 1) body.append(" fill-opacity=\"${num(opacity)}\"")
        body.append("/>\n")
    }

    fun fill(p: Path, argb: Int, opacity: Double = 1.0) {
        if (p.isEmpty()) return
        body.append("<path d=\"${p.svg()}\" fill=\"${color(argb)}\"")
        if (opacity < 1) body.append(" fill-opacity=\"${num(opacity)}\"")
        body.append("/>\n")
    }

    fun stroke(p: Path, argb: Int, width: Double, opacity: Double = 1.0) {
        body.append("<path d=\"${p.svg()}\" fill=\"none\" stroke=\"${color(argb)}\" stroke-width=\"${num(width)}\" stroke-linecap=\"round\" stroke-linejoin=\"round\"")
        if (opacity < 1) body.append(" stroke-opacity=\"${num(opacity)}\"")
        body.append("/>\n")
    }

    fun circleStroke(cx: Double, cy: Double, r: Double, argb: Int, width: Double, opacity: Double = 1.0) {
        body.append("<circle cx=\"${num(cx)}\" cy=\"${num(cy)}\" r=\"${num(r)}\" fill=\"none\" stroke=\"${color(argb)}\" stroke-width=\"${num(width)}\"")
        if (opacity < 1) body.append(" stroke-opacity=\"${num(opacity)}\"")
        body.append("/>\n")
    }

    /** Background image scaled to cover the whole canvas (cropping the excess). */
    fun coverImage(data: ByteArray, mime: String) {
        body.append("<image x=\"0\" y=\"0\" width=\"${num(width)}\" height=\"${num(height)}\" preserveAspectRatio=\"xMidYMid slice\" ")
        body.append("xlink:href=\"data:$mime;base64,${Base64.getEncoder().encodeToString(data)}\"/>\n")
    }

    override fun toString(): String =
        "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<svg xmlns=\"http://www.w3.org/2000/svg\" xmlns:xlink=\"http://www.w3.org/1999/xlink\" " +
            "version=\"1.1\" viewBox=\"0 0 ${num(width)} ${num(height)}\">\n<title>${io.github.archydre.colophon.core.util.escapeHtml(title)}</title>\n$body</svg>\n"

    companion object {
        private val R_VIEWBOX = Regex("viewBox=\"0 0 ([\\d.]+) ([\\d.]+)\"")
        private val R_ELEM = Regex("<(rect|path|circle|image)\\s([^>]*?)/>")
        private val R_ATTR = Regex("([\\w:-]+)=\"([^\"]*)\"")

        /** Rasterizes an SVG of our own dialect to [pixelWidth] pixels wide. */
        fun render(svg: String, pixelWidth: Int, codec: ImageCodec, background: Int = 0): Raster {
            val vb = R_VIEWBOX.find(svg) ?: error("not one of our SVGs")
            val vw = vb.groupValues[1].toDouble(); val vh = vb.groupValues[2].toDouble()
            val scale = pixelWidth / vw
            val r = Raster(pixelWidth, Math.round(vh * scale).toInt())
            r.fill(background)
            for (m in R_ELEM.findAll(svg)) {
                val at = R_ATTR.findAll(m.groupValues[2]).associate { it.groupValues[1] to it.groupValues[2] }
                fun d(k: String, def: Double = 0.0) = at[k]?.toDoubleOrNull() ?: def
                fun col(k: String): Int? = at[k]?.takeIf { it.startsWith("#") }?.let { (0xff000000.toInt()) or it.substring(1).toInt(16) }
                when (m.groupValues[1]) {
                    "rect" -> Rasterizer.fill(r, Path().rect(d("x"), d("y"), d("width"), d("height")), col("fill") ?: continue, scale, d("fill-opacity", 1.0))
                    "path" -> {
                        val p = parsePath(at["d"] ?: continue)
                        col("fill")?.let { Rasterizer.fill(r, p, it, scale, d("fill-opacity", 1.0)) }
                        col("stroke")?.let { Rasterizer.fill(r, p.strokeOutline(d("stroke-width", 1.0)), it, scale, d("stroke-opacity", 1.0)) }
                    }
                    "circle" -> {
                        val cx = d("cx"); val cy = d("cy"); val rad = d("r"); val sw = d("stroke-width", 1.0)
                        val ring = Path().circle(cx, cy, rad + sw / 2, true).circle(cx, cy, max(rad - sw / 2, 0.0), false)
                        col("stroke")?.let { Rasterizer.fill(r, ring, it, scale, d("stroke-opacity", 1.0)) }
                    }
                    "image" -> {
                        val href = at["xlink:href"] ?: at["href"] ?: continue
                        val img = codec.decode(Base64.getDecoder().decode(href.substringAfter("base64,"))) ?: continue
                        val s = max(r.width.toDouble() / img.width, r.height.toDouble() / img.height)
                        val ox = (img.width * s - r.width) / 2; val oy = (img.height * s - r.height) / 2
                        val src = if (s < 0.5) img.scaled(max(1, (img.width * s * 2).toInt()), max(1, (img.height * s * 2).toInt())) else img
                        val ss = s * img.width / src.width
                        for (y in 0 until r.height) for (x in 0 until r.width) {
                            r.blend(x, y, src.sample((x + ox) / ss, (y + oy) / ss), 1.0)
                        }
                    }
                }
            }
            return r
        }

        private val R_TOKEN = Regex("[MLQCZ]|-?[\\d.]+(?:e-?\\d+)?")

        fun parsePath(d: String): Path {
            val p = Path()
            val toks = R_TOKEN.findAll(d).map { it.value }.toList()
            var i = 0
            var cmd = 'M'
            fun n() = toks[i++].toDouble()
            while (i < toks.size) {
                val t = toks[i]
                if (t[0].isLetter()) { cmd = t[0]; i++; if (cmd == 'Z') { p.close(); continue } }
                when (cmd) {
                    'M' -> { p.moveTo(n(), n()); cmd = 'L' }
                    'L' -> p.lineTo(n(), n())
                    'Q' -> p.quadTo(n(), n(), n(), n())
                    'C' -> p.curveTo(n(), n(), n(), n(), n(), n())
                    else -> i++
                }
            }
            return p
        }
    }
}
