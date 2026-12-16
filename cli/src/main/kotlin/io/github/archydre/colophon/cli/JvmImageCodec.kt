package io.github.archydre.colophon.cli

import io.github.archydre.colophon.core.image.ImageCodec
import io.github.archydre.colophon.core.image.Raster
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam

/** Image decoding and JPEG encoding with javax.imageio. */
object JvmImageCodec : ImageCodec {
    override fun decode(data: ByteArray): Raster? = runCatching {
        val img = ImageIO.read(data.inputStream()) ?: return null
        val r = Raster(img.width, img.height)
        img.getRGB(0, 0, img.width, img.height, r.pixels, 0, img.width)
        r
    }.getOrNull()

    override fun encodeJpeg(r: Raster, quality: Int): ByteArray? = runCatching {
        val img = BufferedImage(r.width, r.height, BufferedImage.TYPE_INT_RGB)
        // flatten alpha over white
        val px = IntArray(r.pixels.size) { i ->
            val p = r.pixels[i]
            val a = (p ushr 24) and 0xff
            fun ch(s: Int) = (((p ushr s) and 0xff) * a + 255 * (255 - a)) / 255
            (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
        }
        img.setRGB(0, 0, r.width, r.height, px, 0, r.width)
        val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
        val bos = ByteArrayOutputStream()
        ImageIO.createImageOutputStream(bos).use { ios ->
            writer.output = ios
            val p = writer.defaultWriteParam
            p.compressionMode = ImageWriteParam.MODE_EXPLICIT
            p.compressionQuality = quality / 100f
            writer.write(null, IIOImage(img, null, null), p)
            writer.dispose()
        }
        bos.toByteArray()
    }.getOrNull()
}
