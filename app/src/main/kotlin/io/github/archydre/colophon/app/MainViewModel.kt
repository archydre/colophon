package io.github.archydre.colophon.app

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.archydre.colophon.R
import io.github.archydre.colophon.core.ConvertOptions
import io.github.archydre.colophon.core.Colophon
import io.github.archydre.colophon.core.Log
import io.github.archydre.colophon.core.Pipeline
import io.github.archydre.colophon.core.Report
import io.github.archydre.colophon.core.input.DrmException
import io.github.archydre.colophon.core.server.LanServer
import io.github.archydre.colophon.core.server.ServerStrings
import io.github.archydre.colophon.core.server.Shelf
import io.github.archydre.colophon.core.server.ShelfBook
import io.github.archydre.colophon.core.server.ShelfFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class Picked(val uri: Uri, val name: String)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val ctx get() = getApplication<Application>()
    val library = Library(File(app.filesDir, "library"))

    var books by mutableStateOf(library.books())
        private set
    var source by mutableStateOf<Picked?>(null)
        private set
    var title by mutableStateOf("")
    var author by mutableStateOf("")
    var publicDomain by mutableStateOf(false)
    var formats by mutableStateOf(setOf("epub", "azw3"))
    var busy by mutableStateOf(false)
        private set
    var progress by mutableStateOf("")
        private set
    var message by mutableStateOf<String?>(null)
    var serverUrls by mutableStateOf<List<String>>(emptyList())
        private set

    private var job: Job? = null
    private var server: LanServer? = null

    fun pick(uri: Uri) {
        source = Picked(uri, displayName(uri))
        title = ""
        author = ""
        message = null
    }

    fun toggleFormat(f: String) {
        formats = if (f in formats) formats - f else formats + f
    }

    fun convert() {
        val src = source ?: return
        if (busy || formats.isEmpty()) return
        busy = true
        message = null
        progress = ctx.getString(R.string.converting)
        val opts = ConvertOptions(title = title.trim().ifEmpty { null }, author = author.trim().ifEmpty { null }, publicDomain = publicDomain)
        val wanted = formats
        job = viewModelScope.launch(Dispatchers.Default) {
            val tmp = File(ctx.cacheDir, "input.bin")
            try {
                ctx.contentResolver.openInputStream(src.uri)!!.use { input -> tmp.outputStream().use { input.copyTo(it) } }
                val log = Log { msg -> progress = msg }
                val head = tmp.inputStream().use { s -> ByteArray(5).also { s.read(it) } }
                val book = if (String(head, Charsets.ISO_8859_1) == "%PDF-") {
                    AndroidPdfSource(tmp).use { Pipeline.fromPdf(it, src.name, opts, log) }
                } else {
                    Pipeline.fromEbook(tmp.readBytes(), src.name, opts, log)
                }
                ensureActive()
                val outputs = Colophon.build(book, wanted, AndroidImageCodec, log)
                ensureActive()
                val dir = library.folderFor(Colophon.slug(book))
                dir.listFiles()?.forEach { it.delete() }
                for ((name, data) in outputs) File(dir, name).writeBytes(data)
                File(dir, "book.json").writeText(book.toJson())
                File(dir, "report.txt").writeText(Report.text(book))
                withContext(Dispatchers.Main) {
                    books = library.books()
                    message = ctx.getString(R.string.done, io.github.archydre.colophon.core.util.stripTags(book.title))
                    source = null
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: DrmException) {
                message = ctx.getString(R.string.drm)
            } catch (e: Throwable) {
                android.util.Log.e("Colophon", "conversion failed", e)
                val root = generateSequence(e) { it.cause }.last()
                message = ctx.getString(R.string.error, root.message ?: root.javaClass.simpleName)
            } finally {
                tmp.delete()
                busy = false
                progress = ""
            }
        }
    }

    fun cancel() {
        job?.cancel()
        busy = false
    }

    fun delete(book: LibraryBook) {
        library.delete(book)
        books = library.books()
    }

    fun refresh() { books = library.books() }

    // ------------------------------------------------------------------ local-network server

    val serverOn get() = serverUrls.isNotEmpty()

    fun setServer(on: Boolean) {
        if (!on) {
            server?.close(); server = null; serverUrls = emptyList()
            return
        }
        if (server != null) return
        val shelf = Shelf {
            library.books().map { b -> ShelfBook(b.title, b.author, b.files.map { f -> ShelfFile(f.name, f.length()) { f.inputStream() } }) }
        }
        val strings = ServerStrings(ctx.getString(R.string.server_heading), ctx.getString(R.string.server_empty), ctx.getString(R.string.server_hint))
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val s = LanServer(shelf, LanServer.DEFAULT_PORT, strings).start()
                server = s
                val urls = s.urls()
                withContext(Dispatchers.Main) { serverUrls = urls }
            } catch (e: Exception) {
                // the port may be taken: let the system pick one
                try {
                    val s = LanServer(shelf, 0, strings).start()
                    server = s
                    val urls = s.urls()
                    withContext(Dispatchers.Main) { serverUrls = urls }
                } catch (e2: Exception) {
                    message = ctx.getString(R.string.wifi_failed, e2.message ?: "")
                }
            }
        }
    }

    override fun onCleared() {
        server?.close()
        super.onCleared()
    }

    private fun displayName(uri: Uri): String {
        runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0)?.let { return it }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "book"
    }
}
