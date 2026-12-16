package io.github.archydre.colophon.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import io.github.archydre.colophon.core.image.ImageCodec
import io.github.archydre.colophon.core.image.Raster
import java.io.ByteArrayOutputStream

/** Image decoding and JPEG encoding with Android's Bitmap. */
object AndroidImageCodec : ImageCodec {
    override fun decode(data: ByteArray): Raster? = runCatching {
        val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val bmp = BitmapFactory.decodeByteArray(data, 0, data.size, opts) ?: return null
        val r = Raster(bmp.width, bmp.height)
        bmp.getPixels(r.pixels, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        bmp.recycle()
        r
    }.getOrNull()

    override fun encodeJpeg(r: Raster, quality: Int): ByteArray? = runCatching {
        // flatten alpha over white (JPEG has none)
        val px = IntArray(r.pixels.size) { i ->
            val p = r.pixels[i]
            val a = (p ushr 24) and 0xff
            fun ch(s: Int) = (((p ushr s) and 0xff) * a + 255 * (255 - a)) / 255
            (0xff shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
        }
        val bmp = Bitmap.createBitmap(px, r.width, r.height, Bitmap.Config.ARGB_8888)
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, quality, out)
        bmp.recycle()
        out.toByteArray()
    }.getOrNull()
}
