package io.github.archydre.colophon.core.image

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

/** An ARGB (non-premultiplied, 0xAARRGGBB) pixel buffer. */
class Raster(val width: Int, val height: Int, val pixels: IntArray = IntArray(width * height)) {
    operator fun get(x: Int, y: Int) = pixels[y * width + x]
    operator fun set(x: Int, y: Int, v: Int) { pixels[y * width + x] = v }

    fun fill(argb: Int) = pixels.fill(argb)

    /** Blends [argb] over the pixel with extra [coverage] in 0..1 (source-over). */
    fun blend(x: Int, y: Int, argb: Int, coverage: Double) {
        if (x < 0 || y < 0 || x >= width || y >= height || coverage <= 0) return
        val sa = ((argb ushr 24) and 0xff) / 255.0 * coverage.coerceAtMost(1.0)
        if (sa <= 0) return
        val d = pixels[y * width + x]
        val da = ((d ushr 24) and 0xff) / 255.0
        val oa = sa + da * (1 - sa)
        if (oa <= 0) return
        fun ch(shift: Int): Int {
            val s = (argb ushr shift) and 0xff
            val dc = (d ushr shift) and 0xff
            return ((s * sa + dc * da * (1 - sa)) / oa).toInt().coerceIn(0, 255)
        }
        pixels[y * width + x] = ((oa * 255).toInt().coerceIn(0, 255) shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /** Bilinear sample at a fractional position (clamped to the edges). */
    fun sample(fx: Double, fy: Double): Int {
        val x = (fx - 0.5).coerceIn(0.0, (width - 1).toDouble())
        val y = (fy - 0.5).coerceIn(0.0, (height - 1).toDouble())
        val x0 = x.toInt(); val y0 = y.toInt()
        val x1 = minOf(x0 + 1, width - 1); val y1 = minOf(y0 + 1, height - 1)
        val tx = x - x0; val ty = y - y0
        val a = this[x0, y0]; val b = this[x1, y0]; val c = this[x0, y1]; val d = this[x1, y1]
        var out = 0
        for (shift in intArrayOf(24, 16, 8, 0)) {
            fun ch(p: Int) = ((p ushr shift) and 0xff).toDouble()
            val top = ch(a) * (1 - tx) + ch(b) * tx
            val bot = ch(c) * (1 - tx) + ch(d) * tx
            out = out or ((top * (1 - ty) + bot * ty).toInt().coerceIn(0, 255) shl shift)
        }
        return out
    }

    fun scaled(w: Int, h: Int): Raster {
        val r = Raster(w, h)
        val sx = width.toDouble() / w
        val sy = height.toDouble() / h
        if (sx > 2 || sy > 2) { // box filter when shrinking a lot, to avoid aliasing
            for (y in 0 until h) for (x in 0 until w) {
                val x0 = (x * sx).toInt(); val x1 = maxOf(x0 + 1, ((x + 1) * sx).toInt().coerceAtMost(width))
                val y0 = (y * sy).toInt(); val y1 = maxOf(y0 + 1, ((y + 1) * sy).toInt().coerceAtMost(height))
                var a = 0L; var rr = 0L; var g = 0L; var b = 0L; var n = 0
                for (yy in y0 until y1) for (xx in x0 until x1) {
                    val p = this[xx, yy]
                    a += (p ushr 24) and 0xff; rr += (p ushr 16) and 0xff; g += (p ushr 8) and 0xff; b += p and 0xff; n++
                }
                r[x, y] = ((a / n).toInt() shl 24) or ((rr / n).toInt() shl 16) or ((g / n).toInt() shl 8) or (b / n).toInt()
            }
        } else {
            for (y in 0 until h) for (x in 0 until w) r[x, y] = sample((x + 0.5) * sx, (y + 0.5) * sy)
        }
        return r
    }
}

/**
 * Image decoding and JPEG encoding, provided by the platform (ImageIO on desktop, Bitmap on Android).
 * PNG encoding is done here, in pure Kotlin, so output is identical everywhere.
 */
interface ImageCodec {
    fun decode(data: ByteArray): Raster?
    fun encodeJpeg(r: Raster, quality: Int = 90): ByteArray?
    fun encodePng(r: Raster): ByteArray = Png.encode(r)

    /** Codec without platform support: PNG only, no decoding. */
    object PngOnly : ImageCodec {
        override fun decode(data: ByteArray): Raster? = null
        override fun encodeJpeg(r: Raster, quality: Int): ByteArray? = null
    }
}

object Png {
    fun encode(r: Raster, alpha: Boolean = r.pixels.any { (it ushr 24) != 0xff }): ByteArray {
        val bpp = if (alpha) 4 else 3
        val raw = ByteArrayOutputStream(r.height * (r.width * bpp + 1))
        val prev = ByteArray(r.width * bpp)
        val cur = ByteArray(r.width * bpp)
        for (y in 0 until r.height) {
            for (x in 0 until r.width) {
                val p = r[x, y]
                val o = x * bpp
                cur[o] = (p ushr 16).toByte(); cur[o + 1] = (p ushr 8).toByte(); cur[o + 2] = p.toByte()
                if (alpha) cur[o + 3] = (p ushr 24).toByte()
            }
            // "Up" filter: cheap and compresses flat artwork well
            raw.write(2)
            for (i in cur.indices) raw.write((cur[i] - prev[i]) and 0xff)
            cur.copyInto(prev)
        }
        val idat = ByteArrayOutputStream()
        DeflaterOutputStream(idat, Deflater(9)).use { it.write(raw.toByteArray()) }
        val out = ByteArrayOutputStream()
        val d = DataOutputStream(out)
        d.write(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10))
        fun chunk(type: String, data: ByteArray) {
            d.writeInt(data.size)
            val t = type.toByteArray()
            d.write(t); d.write(data)
            d.writeInt(CRC32().also { it.update(t); it.update(data) }.value.toInt())
        }
        val ihdr = ByteArrayOutputStream().also { b ->
            DataOutputStream(b).apply { writeInt(r.width); writeInt(r.height); writeByte(8); writeByte(if (alpha) 6 else 2); writeByte(0); writeByte(0); writeByte(0) }
        }.toByteArray()
        chunk("IHDR", ihdr)
        chunk("IDAT", idat.toByteArray())
        chunk("IEND", ByteArray(0))
        return out.toByteArray()
    }

    /** Width and height from a PNG or JPEG header, without decoding. */
    fun size(data: ByteArray): Pair<Int, Int>? {
        if (data.size > 24 && data[0] == 0x89.toByte() && data[1] == 'P'.code.toByte()) {
            fun i(o: Int) = ((data[o].toInt() and 0xff) shl 24) or ((data[o + 1].toInt() and 0xff) shl 16) or ((data[o + 2].toInt() and 0xff) shl 8) or (data[o + 3].toInt() and 0xff)
            return i(16) to i(20)
        }
        if (data.size > 4 && data[0] == 0xff.toByte() && data[1] == 0xd8.toByte()) {
            var p = 2
            while (p + 9 < data.size) {
                if (data[p] != 0xff.toByte()) { p++; continue }
                val m = data[p + 1].toInt() and 0xff
                val len = ((data[p + 2].toInt() and 0xff) shl 8) or (data[p + 3].toInt() and 0xff)
                if (m in 0xc0..0xcf && m != 0xc4 && m != 0xc8 && m != 0xcc) {
                    val h = ((data[p + 5].toInt() and 0xff) shl 8) or (data[p + 6].toInt() and 0xff)
                    val w = ((data[p + 7].toInt() and 0xff) shl 8) or (data[p + 8].toInt() and 0xff)
                    return w to h
                }
                p += 2 + len
            }
        }
        if (data.size > 10 && data[0] == 'G'.code.toByte() && data[1] == 'I'.code.toByte()) {
            return ((data[6].toInt() and 0xff) or ((data[7].toInt() and 0xff) shl 8)) to ((data[8].toInt() and 0xff) or ((data[9].toInt() and 0xff) shl 8))
        }
        return null
    }
}
