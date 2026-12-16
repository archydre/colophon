package io.github.archydre.colophon.app

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import io.github.archydre.colophon.R
import java.io.File

class ColophonApp : Application() {
    override fun onCreate() {
        super.onCreate()
        PDFBoxResourceLoader.init(this)
    }
}

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handle(intent)
        setContent { ColophonTheme { MainScreen(vm) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    override fun onResume() {
        super.onResume()
        vm.refresh()
    }

    /** "Open with" / "Share" from another app. */
    private fun handle(intent: Intent?) {
        val uri = when (intent?.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            else -> null
        } ?: return
        vm.pick(uri)
    }
}

@Composable
fun ColophonTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val ctx = LocalContext.current
    val brown = Color(0xFF6B3A2A)
    val scheme = when {
        Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        dark -> darkColorScheme(primary = Color(0xFFE0B8A6))
        else -> lightColorScheme(primary = brown)
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

private val FORMATS = listOf(
    "azw3" to R.string.fmt_azw3, "epub" to R.string.fmt_epub, "kepub" to R.string.fmt_kepub,
    "pdf" to R.string.fmt_pdf, "advanced" to R.string.fmt_advanced,
)

@Composable
fun MainScreen(vm: MainViewModel) {
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { vm.pick(it) } }
    var reportFor by remember { mutableStateOf<LibraryBook?>(null) }
    var deleteFor by remember { mutableStateOf<LibraryBook?>(null) }
    var showAbout by remember { mutableStateOf(false) }

    // keep the screen on while the e-reader may be downloading
    val view = LocalView.current
    DisposableEffect(vm.serverOn) {
        view.keepScreenOn = vm.serverOn
        onDispose { view.keepScreenOn = false }
    }

    Scaffold { pad ->
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = pad.calculateTopPadding() + 16.dp, bottom = pad.calculateBottomPadding() + 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                            Text(stringResource(R.string.tagline), style = MaterialTheme.typography.bodyMedium)
                        }
                        TextButton(onClick = { showAbout = true }) { Text(stringResource(R.string.about)) }
                    }
                    OutlinedButton(onClick = {
                        val page = Uri.parse(context.getString(R.string.buy_me_a_coffee_url))
                        try {
                            context.startActivity(Intent(Intent.ACTION_VIEW, page))
                        } catch (_: ActivityNotFoundException) {
                            Toast.makeText(context, R.string.no_web_browser, Toast.LENGTH_SHORT).show()
                        }
                    }) {
                        Text(stringResource(R.string.support_colophon))
                    }
                }
            }
            item { ConvertCard(vm) { picker.launch(arrayOf("application/pdf", "application/epub+zip", "application/x-mobipocket-ebook", "application/vnd.amazon.ebook", "application/octet-stream", "*/*")) } }
            vm.message?.let { msg -> item { Text(msg, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyLarge) } }
            item { WifiCard(vm) }
            item { Text(stringResource(R.string.library), style = MaterialTheme.typography.titleLarge) }
            if (vm.books.isEmpty()) item { Text(stringResource(R.string.library_empty), style = MaterialTheme.typography.bodyMedium) }
            items(vm.books, key = { it.dir.path }) { b -> BookCard(b, onReport = { reportFor = b }, onDelete = { deleteFor = b }) }
        }
    }

    reportFor?.let { b ->
        AlertDialog(
            onDismissRequest = { reportFor = null },
            confirmButton = { TextButton(onClick = { reportFor = null }) { Text(stringResource(R.string.close)) } },
            title = { Text(b.title) },
            text = {
                SelectionContainer {
                    Text(b.report, fontFamily = FontFamily.Monospace, fontSize = 12.sp, modifier = Modifier.verticalScroll(rememberScrollState()))
                }
            },
        )
    }
    deleteFor?.let { b ->
        AlertDialog(
            onDismissRequest = { deleteFor = null },
            confirmButton = { TextButton(onClick = { vm.delete(b); deleteFor = null }) { Text(stringResource(R.string.delete)) } },
            dismissButton = { TextButton(onClick = { deleteFor = null }) { Text(stringResource(R.string.cancel)) } },
            text = { Text(stringResource(R.string.delete_confirm, b.title)) },
        )
    }
    if (showAbout) {
        AlertDialog(
            onDismissRequest = { showAbout = false },
            confirmButton = { TextButton(onClick = { showAbout = false }) { Text(stringResource(R.string.close)) } },
            title = { Text(stringResource(R.string.app_name)) },
            text = { Text(stringResource(R.string.about_text)) },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConvertCard(vm: MainViewModel, onChoose: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val src = vm.source
            if (src == null) {
                Button(onClick = onChoose, enabled = !vm.busy, modifier = Modifier.fillMaxWidth()) {
                    Icon(painterResource(R.drawable.ic_file_open), contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.choose_book))
                }
                Text(stringResource(R.string.choose_hint), style = MaterialTheme.typography.bodySmall)
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(src.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    TextButton(onClick = onChoose, enabled = !vm.busy) { Text(stringResource(R.string.choose_book)) }
                }
                OutlinedTextField(
                    vm.title, { vm.title = it }, Modifier.fillMaxWidth(), enabled = !vm.busy, singleLine = true,
                    label = { Text(stringResource(R.string.title)) }, placeholder = { Text(stringResource(R.string.optional_hint)) },
                )
                OutlinedTextField(
                    vm.author, { vm.author = it }, Modifier.fillMaxWidth(), enabled = !vm.busy, singleLine = true,
                    label = { Text(stringResource(R.string.author)) }, placeholder = { Text(stringResource(R.string.optional_hint)) },
                )
                Text(stringResource(R.string.formats), style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((f, label) in FORMATS) {
                        FilterChip(selected = f in vm.formats, onClick = { vm.toggleFormat(f) }, enabled = !vm.busy, label = { Text(stringResource(label)) })
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(vm.publicDomain, { vm.publicDomain = it }, enabled = !vm.busy)
                    Text(stringResource(R.string.public_domain))
                }
                if (vm.busy) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(vm.progress, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { vm.cancel() }) { Text(stringResource(R.string.cancel)) }
                    }
                } else {
                    Button(onClick = { vm.convert() }, enabled = vm.formats.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.convert))
                    }
                }
            }
        }
    }
}

@Composable
private fun WifiCard(vm: MainViewModel) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_wifi), contentDescription = null)
                Spacer(Modifier.width(12.dp))
                Text(stringResource(R.string.wifi_title), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Switch(vm.serverOn, { vm.setServer(it) })
            }
            if (vm.serverOn) {
                Text(stringResource(R.string.wifi_on), style = MaterialTheme.typography.bodyMedium)
                SelectionContainer {
                    Column {
                        for (u in vm.serverUrls) Text(u, fontFamily = FontFamily.Monospace, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
                    }
                }
                Text(stringResource(R.string.wifi_keep), style = MaterialTheme.typography.bodySmall)
            } else {
                Text(stringResource(R.string.wifi_off), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BookCard(b: LibraryBook, onReport: () -> Unit, onDelete: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f)) {
                    Text(b.title, style = MaterialTheme.typography.titleMedium)
                    if (b.author.isNotEmpty()) Text(b.author, style = MaterialTheme.typography.bodyMedium)
                }
                IconButton(onClick = onReport) { Icon(painterResource(R.drawable.ic_report), contentDescription = stringResource(R.string.report)) }
                IconButton(onClick = onDelete) { Icon(Icons.Outlined.Delete, contentDescription = stringResource(R.string.delete)) }
            }
            Spacer(Modifier.height(4.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (f in b.files) FileChip(f)
            }
        }
    }
}

@Composable
private fun FileChip(file: File) {
    val ctx = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(Library.mime(file.name))) { uri ->
        if (uri != null) {
            runCatching { ctx.contentResolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } } }
                .onSuccess { Toast.makeText(ctx, R.string.saved, Toast.LENGTH_SHORT).show() }
        }
    }
    Box {
        AssistChip(onClick = { menu = true }, label = { Text("${Library.label(file.name)} · ${maxOf(1, file.length() / 1024)} KB") })
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text(stringResource(R.string.open)) }, onClick = { menu = false; open(ctx, file) })
            DropdownMenuItem(text = { Text(stringResource(R.string.share)) }, onClick = { menu = false; share(ctx, file) })
            DropdownMenuItem(text = { Text(stringResource(R.string.save)) }, onClick = { menu = false; saver.launch(file.name) })
        }
    }
}

private fun uriFor(ctx: Context, file: File): Uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)

private fun open(ctx: Context, file: File) {
    val i = Intent(Intent.ACTION_VIEW).setDataAndType(uriFor(ctx, file), Library.mime(file.name)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try { ctx.startActivity(withoutSelf(ctx, i, file.name)) } catch (_: ActivityNotFoundException) { Toast.makeText(ctx, R.string.no_app, Toast.LENGTH_SHORT).show() }
}

private fun share(ctx: Context, file: File) {
    val i = Intent(Intent.ACTION_SEND).setType(Library.mime(file.name))
        .putExtra(Intent.EXTRA_STREAM, uriFor(ctx, file)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    ctx.startActivity(withoutSelf(ctx, i, file.name))
}

/** A chooser that leaves Colophon itself out: it accepts ebooks too, but re-opening its own output there is never wanted. */
private fun withoutSelf(ctx: Context, i: Intent, title: String): Intent =
    Intent.createChooser(i, title).putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(ctx, MainActivity::class.java)))
