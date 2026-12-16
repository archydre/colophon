package io.github.archydre.colophon.core

import io.github.archydre.colophon.core.server.LanServer
import io.github.archydre.colophon.core.server.Shelf
import io.github.archydre.colophon.core.server.ShelfBook
import io.github.archydre.colophon.core.server.ShelfFile
import java.net.HttpURLConnection
import java.net.URI
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ServerTest {
    private val azw3 = ByteArray(5000) { it.toByte() }
    private val shelf = Shelf {
        listOf(ShelfBook("Dom Casmurro", "Machado de Assis", listOf(
            ShelfFile("machado_dom-casmurro.epub", 3) { "abc".byteInputStream() },
            ShelfFile("machado_dom-casmurro.azw3", azw3.size.toLong()) { azw3.inputStream() },
        )))
    }

    private fun get(port: Int, path: String): HttpURLConnection =
        (URI("http://127.0.0.1:$port$path").toURL().openConnection() as HttpURLConnection)

    @Test fun indexAndDownload() {
        LanServer(shelf, port = 0).start().use { s ->
            val page = get(s.boundPort, "/").inputStream.readBytes().toString(Charsets.UTF_8)
            assertTrue("Dom Casmurro" in page && "Machado de Assis" in page)
            assertTrue(page.indexOf("AZW3") < page.indexOf(">EPUB<"), "Kindle format listed first")
            assertTrue("<script" !in page)

            val c = get(s.boundPort, "/b/0/machado_dom-casmurro.azw3")
            assertEquals(200, c.responseCode)
            assertEquals("application/x-mobi8-ebook", c.contentType)
            assertTrue("attachment" in c.getHeaderField("Content-Disposition"))
            assertContentEquals(azw3, c.inputStream.readBytes())

            assertEquals(404, get(s.boundPort, "/b/0/../../etc/passwd").responseCode)
            assertEquals(404, get(s.boundPort, "/b/7/x.azw3").responseCode)
            assertTrue(s.urls().isNotEmpty())
        }
    }
}
