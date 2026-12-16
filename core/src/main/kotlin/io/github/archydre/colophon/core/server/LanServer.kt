package io.github.archydre.colophon.core.server

import io.github.archydre.colophon.core.epub.APP_NAME
import io.github.archydre.colophon.core.util.escapeHtml
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** One downloadable file of a book. */
class ShelfFile(val name: String, val size: Long, val open: () -> InputStream)

class ShelfBook(val title: String, val author: String, val files: List<ShelfFile>)

/** Where the server gets its books from (a folder on the desktop, the app's library on Android). */
fun interface Shelf {
    fun books(): List<ShelfBook>
}

/** The user-visible words of the page (the Android app passes translated ones). */
class ServerStrings(
    val heading: String = "Books",
    val empty: String = "No books yet.",
    val hint: String = "On a Kindle, pick the AZW3 file; on a Kobo, the KEPUB one.",
)

/**
 * A tiny HTTP server for the local network, so an e-reader's built-in browser (the Kindle's
 * "experimental browser", Kobo's, a phone's) can download the books directly. The page is plain
 * HTML, no JavaScript. Only the files the [Shelf] lists are served. Pure `java.net`, so it runs the
 * same on the desktop and on Android.
 */
class LanServer(
    private val shelf: Shelf,
    private val port: Int = DEFAULT_PORT,
    private val strings: ServerStrings = ServerStrings(),
    private val log: (String) -> Unit = {},
) : AutoCloseable {
    private var socket: ServerSocket? = null
    private val pool = Executors.newFixedThreadPool(4) { r -> Thread(r, "colophon-http").apply { isDaemon = true } }

    val isRunning get() = socket?.isClosed == false

    /** The port actually bound (useful with port 0). */
    val boundPort get() = socket?.localPort ?: port

    fun start(): LanServer {
        val s = ServerSocket()
        s.reuseAddress = true
        s.bind(InetSocketAddress(port))
        socket = s
        Thread({
            while (!s.isClosed) {
                val c = try { s.accept() } catch (_: SocketException) { break }
                pool.execute { handle(c) }
            }
        }, "colophon-http-accept").apply { isDaemon = true }.start()
        return this
    }

    override fun close() {
        socket?.close()
        pool.shutdown()
        pool.awaitTermination(2, TimeUnit.SECONDS)
    }

    /** Addresses to type in the e-reader's browser, e.g. `http://192.168.0.12:8451/`. */
    fun urls(): List<String> = lanAddresses().map { "http://$it:$boundPort/" }

    // ------------------------------------------------------------------

    private fun handle(c: Socket) = c.use {
        try {
            c.soTimeout = 15000
            val input = BufferedInputStream(c.getInputStream())
            val requestLine = readLine(input) ?: return
            while (true) { val l = readLine(input) ?: break; if (l.isEmpty()) break } // headers: not needed
            val parts = requestLine.split(' ')
            if (parts.size < 2) return respond(c.getOutputStream(), 400, "text/plain", "Bad request".toByteArray(), head = false)
            val method = parts[0]
            val head = method == "HEAD"
            if (method != "GET" && !head) return respond(c.getOutputStream(), 405, "text/plain", "Method not allowed".toByteArray(), head = false)
            val path = parts[1].substringBefore('?')
            log("${c.inetAddress.hostAddress}  $method $path")
            val out = c.getOutputStream()
            when {
                path == "/" || path == "/index.html" -> respond(out, 200, "text/html; charset=utf-8", index().toByteArray(), head)
                path.startsWith("/b/") -> download(out, path, head)
                else -> respond(out, 404, "text/plain", "Not found".toByteArray(), head)
            }
        } catch (_: Exception) {
            // the client went away; nothing to do
        }
    }

    private fun download(out: OutputStream, path: String, head: Boolean) {
        // /b/<book number>/<file name>
        val seg = path.removePrefix("/b/").split('/', limit = 2)
        val book = seg.getOrNull(0)?.toIntOrNull()?.let { shelf.books().getOrNull(it) }
        val name = seg.getOrNull(1)?.let { URLDecoder.decode(it, "UTF-8") }
        val file = book?.files?.firstOrNull { it.name == name }
            ?: return respond(out, 404, "text/plain", "Not found".toByteArray(), head)
        val headers = StringBuilder()
            .append("HTTP/1.1 200 OK\r\n")
            .append("Content-Type: ${mimeType(file.name)}\r\n")
            .append("Content-Length: ${file.size}\r\n")
            .append("Content-Disposition: attachment; filename=\"${asciiName(file.name)}\"\r\n")
            .append("Connection: close\r\n\r\n")
        out.write(headers.toString().toByteArray())
        if (!head) file.open().use { it.copyTo(out) }
        out.flush()
    }

    private fun index(): String {
        val books = shelf.books()
        val rows = StringBuilder()
        for ((i, b) in books.withIndex()) {
            rows.append("<h2>").append(escapeHtml(b.title)).append("</h2>")
            if (b.author.isNotBlank()) rows.append("<p>").append(escapeHtml(b.author)).append("</p>")
            rows.append("<ul>")
            for (f in b.files.sortedBy { order(it.name) }) {
                rows.append("<li><a href=\"/b/$i/").append(URLEncoder.encode(f.name, "UTF-8").replace("+", "%20")).append("\">")
                    .append(label(f.name)).append("</a> <small>(").append(maxOf(1, f.size / 1024)).append(" KB)</small></li>")
            }
            rows.append("</ul><hr>")
        }
        val body = if (books.isEmpty()) "<p>${escapeHtml(strings.empty)}</p>" else "<p><small>${escapeHtml(strings.hint)}</small></p><hr>$rows"
        return "<!DOCTYPE html><html><head><meta charset=\"utf-8\"><title>$APP_NAME</title>" +
            "<meta name=\"viewport\" content=\"width=device-width\">" +
            "<style>body{font-family:serif;font-size:1.3em;margin:1em}li{margin:.7em 0}a{font-weight:bold}</style>" +
            "</head><body><h1>${escapeHtml(strings.heading)}</h1>$body</body></html>"
    }

    private fun respond(out: OutputStream, code: Int, type: String, body: ByteArray, head: Boolean) {
        val reason = mapOf(200 to "OK", 400 to "Bad Request", 404 to "Not Found", 405 to "Method Not Allowed")[code] ?: ""
        out.write("HTTP/1.1 $code $reason\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n".toByteArray())
        if (!head) out.write(body)
        out.flush()
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) return sb.toString().trimEnd('\r')
            if (sb.length > 8192) return null
            sb.append(b.toChar())
        }
    }

    companion object {
        const val DEFAULT_PORT = 8451

        /** (suffix, label, MIME type), most specific first; these MIME types make the Kindle keep the file as a book. */
        private val TYPES = listOf(
            Triple(".azw3", "Kindle (AZW3)", "application/x-mobi8-ebook"),
            Triple(".kepub.epub", "Kobo (KEPUB)", "application/kepub+zip"),
            Triple("_advanced.epub", "EPUB (advanced)", "application/epub+zip"),
            Triple(".epub", "EPUB", "application/epub+zip"),
            Triple(".pdf", "PDF", "application/pdf"),
        )

        fun isBookFile(name: String) = TYPES.any { name.endsWith(it.first) }
        private fun type(name: String) = TYPES.firstOrNull { name.endsWith(it.first) }
        fun mimeType(name: String) = type(name)?.third ?: "application/octet-stream"
        private fun label(name: String) = type(name)?.second ?: name
        private fun order(name: String) = type(name)?.let { TYPES.indexOf(it) } ?: TYPES.size
        private fun asciiName(name: String) = name.map { if (it.code in 32..126 && it != '"') it else '_' }.joinToString("")

        /** IPv4 addresses of this machine on the local network (Wi-Fi, Ethernet, hotspot). */
        fun lanAddresses(): List<String> = try {
            val found = NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback && !MOBILE.containsMatchIn(it.name) }
                .flatMap { nif -> nif.inetAddresses.toList().filterIsInstance<Inet4Address>().filter { it.isSiteLocalAddress }.map { nif.name to it.hostAddress } }
            // Wi-Fi, Ethernet and hotspot interfaces are the ones an e-reader can reach; list only those when present.
            val local = found.filter { LOCAL.containsMatchIn(it.first) }
            (local.ifEmpty { found }).map { it.second }.distinct()
        } catch (_: Exception) {
            emptyList()
        }.ifEmpty { listOf("127.0.0.1") }

        /** Mobile-data interfaces (Qualcomm, MediaTek, Samsung, 464XLAT): never reachable from the local network. */
        private val MOBILE = Regex("^(rmnet|ccmni|pdp|v4-|clat|dummy|tun|ppp)")
        private val LOCAL = Regex("^(wlan|swlan|wl|eth|en|ap|softap|rndis|usb|br|bt-pan)")

        /**
         * The books under a folder, laid out as `colophon` writes them: one sub-folder per book
         * holding its files (and `book.json`, for the title and author).
         */
        fun folderShelf(root: File): Shelf = Shelf {
            (root.listFiles() ?: emptyArray()).filter { it.isDirectory }.sortedBy { it.name }.mapNotNull { d ->
                val files = (d.listFiles() ?: emptyArray()).filter { it.isFile && isBookFile(it.name) }
                if (files.isEmpty()) return@mapNotNull null
                val meta = File(d, "book.json").takeIf { it.isFile }?.let {
                    runCatching { io.github.archydre.colophon.core.model.Book.fromJson(it.readText()) }.getOrNull()
                }
                val title = meta?.title?.let { io.github.archydre.colophon.core.util.stripTags(it) }
                    ?: d.name.substringAfter('_').replace('-', ' ').replaceFirstChar { it.uppercase() }
                val author = meta?.author ?: d.name.substringBefore('_', "").replace('-', ' ')
                ShelfBook(title, author, files.map { f -> ShelfFile(f.name, f.length()) { f.inputStream() } })
            }
        }
    }
}
