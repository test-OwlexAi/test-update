package com.owlex.ai.ui.screens

import android.annotation.SuppressLint
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Typeface
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.graphics.pdf.PdfRenderer
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.LruCache
import android.webkit.MimeTypeMap
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.owlex.ai.AppLog
import com.owlex.ai.files.FileKind
import com.owlex.ai.files.FileKinds
import com.owlex.ai.linux.TarReader
import com.owlex.ai.ui.components.PrimaryButton
import com.owlex.ai.ui.markdown.CodeColors
import com.owlex.ai.ui.markdown.CodeHighlighter
import com.owlex.ai.ui.markdown.MarkdownView
import com.owlex.ai.ui.theme.Iconsax
import com.owlex.ai.ui.theme.LocalOwlexPalette
import com.owlex.ai.ui.theme.OwlexColors
import com.owlex.ai.ui.theme.OwlexSize
import com.owlex.ai.ui.theme.OwlexSpace
import com.owlex.ai.ui.theme.OwlexType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayInputStream
import java.io.File
import java.io.RandomAccessFile
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.ZipFile

private const val TAG = "Files"

/** Text files larger than this open read-only, cut at this size. */
const val TEXT_LIMIT = 1_000_000L

/** How a file is shown: its own reader, or forced to text or to bytes. */
enum class ReadAs { Own, Text, Bytes }

/**
 * The reader for one file, chosen by what it is: text and code (with line numbers and
 * colours), Markdown, web pages and SVG, JSON, tables, pictures, PDF, sound, video,
 * archives, fonts, databases, and the bytes of anything else.
 *
 * [raw] shows the source of what is otherwise drawn (Markdown, a page, a table, JSON).
 * [guestFile] finds another file of the same Linux, for what a web page loads.
 */
@Composable
fun FileReader(
    file: File,
    kind: FileKind,
    readAs: ReadAs,
    raw: Boolean,
    guestPath: String,
    guestFile: (String) -> File?,
    onExtract: (File) -> Unit,
    onOpenElsewhere: () -> Unit
) {
    val shown = when (readAs) {
        ReadAs.Text -> FileKind.Text
        ReadAs.Bytes -> FileKind.Binary
        ReadAs.Own -> kind
    }
    when (shown) {
        FileKind.Markdown -> if (raw) TextReader(file, "markdown") else MarkdownReader(file)
        FileKind.Html, FileKind.Svg -> if (raw) TextReader(file, "javascript") else PageReader(guestPath, guestFile)
        FileKind.Json -> TextReader(file, "javascript", pretty = !raw)
        FileKind.Csv -> if (raw) TextReader(file, "") else CsvReader(file)
        FileKind.Code -> TextReader(file, FileKinds.languageOf(file.name).ifEmpty { "shell" })
        FileKind.Text -> TextReader(file, FileKinds.languageOf(file.name))
        FileKind.Image -> ImageReader(file)
        FileKind.Pdf -> PdfReader(file)
        FileKind.Audio -> AudioReader(file)
        FileKind.Video -> VideoReader(file)
        FileKind.Archive -> ArchiveReader(file, onExtract)
        FileKind.Font -> FontReader(file)
        FileKind.Database -> DatabaseReader(file)
        FileKind.Binary, FileKind.Folder -> BytesReader(file, explain = readAs == ReadAs.Own, onOpenElsewhere)
    }
}

/** A centred grey note, for a file a reader could not open. */
@Composable
private fun ReaderNote(text: String, action: String? = null, onAction: () -> Unit = {}) {
    Column(
        Modifier.fillMaxSize().padding(OwlexSpace.xl),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(text, style = OwlexType.Body, color = OwlexColors.TextSecondary, textAlign = TextAlign.Center)
        if (action != null) {
            Spacer(Modifier.height(OwlexSpace.lg))
            PrimaryButton(action, onAction, Modifier.widthIn(max = 280.dp))
        }
    }
}

@Composable
private fun Loading() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(Modifier.size(28.dp), color = OwlexColors.TextTertiary, strokeWidth = 2.5.dp)
    }
}

/** Up to [TEXT_LIMIT] of a file as text, and whether it was cut. */
fun readTextOf(file: File): Pair<String, Boolean> {
    val size = file.length()
    if (size <= TEXT_LIMIT) return file.readText() to false
    val bytes = ByteArray(TEXT_LIMIT.toInt())
    RandomAccessFile(file, "r").use { it.readFully(bytes) }
    return String(bytes, Charsets.UTF_8) to true
}

private val ReaderMono = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.5.sp, lineHeight = 18.sp)

// ---------------------------------------------------------------------------------------
// Text and code
// ---------------------------------------------------------------------------------------

/** Lines with their numbers, coloured as code when [language] is known. */
@Composable
private fun TextReader(file: File, language: String, pretty: Boolean = false) {
    val colors = if (LocalOwlexPalette.current.isDark) CodeColors.Dark else CodeColors.Light
    val loaded by produceState<Triple<List<AnnotatedString>, Boolean, String?>?>(null, file, language, pretty, colors) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                var (text, cut) = readTextOf(file)
                if (pretty && !cut) text = prettyJson(text) ?: text
                text = text.replace("\r\n", "\n")
                val whole = if (language.isNotEmpty() && text.length <= 300_000) CodeHighlighter.highlight(text, language, colors) else AnnotatedString(text)
                // One entry per line, so long files scroll smoothly.
                val lines = ArrayList<AnnotatedString>()
                var start = 0
                while (true) {
                    val end = text.indexOf('\n', start)
                    if (end < 0) { lines += whole.subSequence(start, text.length); break }
                    lines += whole.subSequence(start, end)
                    start = end + 1
                }
                Triple(lines as List<AnnotatedString>, cut, null as String?)
            }.getOrElse { Triple(emptyList(), false, it.message ?: "Could not read this file") }
        }
    }
    val result = loaded ?: return Loading()
    result.third?.let { return ReaderNote(it) }
    val lines = result.first
    val digits = lines.size.toString().length
    val numberWidth = with(LocalDensity.current) { (ReaderMono.fontSize.toPx() * 0.62f * digits).toDp() } + 6.dp
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        SelectionContainer {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = OwlexSpace.xs, bottom = OwlexSpace.xxl)) {
                if (result.second) item {
                    Text(
                        "Showing the first ${FileKinds.sizeText(TEXT_LIMIT)} of ${FileKinds.sizeText(file.length())}",
                        Modifier.padding(horizontal = OwlexSpace.md, vertical = OwlexSpace.xs),
                        style = OwlexType.Hint, color = OwlexColors.TextTertiary
                    )
                }
                items(lines.size) { i ->
                    Row(Modifier.fillMaxWidth().padding(end = OwlexSpace.md)) {
                        Text(
                            (i + 1).toString(),
                            Modifier.width(numberWidth + OwlexSpace.sm).padding(start = OwlexSpace.sm, end = 6.dp),
                            style = ReaderMono, color = OwlexColors.TextPlaceholder, textAlign = TextAlign.End
                        )
                        Text(lines[i], Modifier.weight(1f), style = ReaderMono, color = colors.text)
                    }
                }
            }
        }
    }
}

private fun prettyJson(text: String): String? = runCatching {
    when (val value = JSONTokener(text).nextValue()) {
        is JSONObject -> value.toString(2)
        is JSONArray -> value.toString(2)
        else -> null
    }?.replace("\\/", "/")
}.getOrNull()

/** The text of a file being edited, in the same monospace as the reader. */
@Composable
fun TextEditor(text: String, onChange: (String) -> Unit) {
    val colors = if (LocalOwlexPalette.current.isDark) CodeColors.Dark else CodeColors.Light
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        BasicTextField(
            value = text,
            onValueChange = onChange,
            textStyle = ReaderMono.copy(color = colors.text),
            cursorBrush = SolidColor(OwlexColors.TextPrimary),
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = OwlexSpace.md, vertical = OwlexSpace.sm)
        )
    }
}

@Composable
private fun MarkdownReader(file: File) {
    val text by produceState<String?>(null, file) { value = withContext(Dispatchers.IO) { runCatching { readTextOf(file).first }.getOrDefault("") } }
    val t = text ?: return Loading()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = OwlexSpace.md, vertical = OwlexSpace.sm)) {
        SelectionContainer { MarkdownView(t) }
        Spacer(Modifier.height(OwlexSpace.xxl))
    }
}

// ---------------------------------------------------------------------------------------
// Web pages and SVG
// ---------------------------------------------------------------------------------------

private const val PAGE_HOST = "files.owlex.local"

/**
 * A page drawn as a browser would, offline: it and what it loads (styles, scripts,
 * pictures) come from the same Linux; nothing is fetched from anywhere else.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun PageReader(guestPath: String, guestFile: (String) -> File?) {
    AndroidView(
        factory = { context ->
            WebView(context).apply {
                layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
                settings.javaScriptEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.loadWithOverviewMode = true
                settings.useWideViewPort = true
                settings.builtInZoomControls = true
                settings.displayZoomControls = false
                setBackgroundColor(android.graphics.Color.WHITE)
                webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                        val uri = request.url
                        val nothing = WebResourceResponse("text/plain", "utf-8", 404, "Not found", emptyMap(), ByteArrayInputStream(ByteArray(0)))
                        if (uri.host != PAGE_HOST) return nothing
                        val f = uri.path?.let(guestFile)?.takeIf { it.isFile } ?: return nothing
                        val ext = FileKinds.extensionOf(f.name)
                        val mime = when (ext) {
                            "js", "mjs" -> "text/javascript"
                            "css" -> "text/css"
                            "svg" -> "image/svg+xml"
                            "json" -> "application/json"
                            "wasm" -> "application/wasm"
                            else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
                        }
                        return WebResourceResponse(mime, if (mime.startsWith("text/")) "utf-8" else null, f.inputStream())
                    }
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = request.url.host != PAGE_HOST
                }
                loadUrl("https://$PAGE_HOST" + guestPath.split('/').joinToString("/") { android.net.Uri.encode(it) })
            }
        },
        onRelease = { it.destroy() },
        modifier = Modifier.fillMaxSize()
    )
}

// ---------------------------------------------------------------------------------------
// Tables: CSV, TSV and databases
// ---------------------------------------------------------------------------------------

private fun parseCsv(text: String, separator: Char, maxRows: Int): List<List<String>> {
    val rows = ArrayList<List<String>>()
    var row = ArrayList<String>()
    val cell = StringBuilder()
    var quoted = false
    var i = 0
    while (i < text.length && rows.size < maxRows) {
        val c = text[i]
        when {
            quoted && c == '"' && i + 1 < text.length && text[i + 1] == '"' -> { cell.append('"'); i++ }
            c == '"' && (quoted || cell.isEmpty()) -> quoted = !quoted
            !quoted && c == separator -> { row += cell.toString(); cell.clear() }
            !quoted && (c == '\n' || c == '\r') -> {
                if (c == '\r' && i + 1 < text.length && text[i + 1] == '\n') i++
                row += cell.toString(); cell.clear(); rows += row; row = ArrayList()
            }
            else -> cell.append(c)
        }
        i++
    }
    if (cell.isNotEmpty() || row.isNotEmpty()) { row += cell.toString(); rows += row }
    return rows
}

@Composable
private fun CsvReader(file: File) {
    val rows by produceState<List<List<String>>?>(null, file) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val text = readTextOf(file).first
                val first = text.substringBefore('\n')
                val separator = when {
                    FileKinds.extensionOf(file.name) == "tsv" || '\t' in first -> '\t'
                    first.count { it == ';' } > first.count { it == ',' } -> ';'
                    else -> ','
                }
                parseCsv(text, separator, 5000)
            }.getOrDefault(emptyList())
        }
    }
    val r = rows ?: return Loading()
    if (r.isEmpty()) return ReaderNote("This table is empty")
    Table(r.first(), r.drop(1), note = if (r.size >= 5000) "Showing the first 5,000 rows" else null)
}

/** A grid with a grey header row; scrolls both ways. */
@Composable
private fun Table(header: List<String>, rows: List<List<String>>, note: String? = null) {
    val columns = maxOf(header.size, rows.maxOfOrNull { it.size } ?: 0)
    val widths = remember(header, rows) {
        (0 until columns).map { c ->
            val longest = (listOf(header) + rows.take(300)).maxOf { (it.getOrNull(c) ?: "").length }
            (longest.coerceIn(3, 36) * 7.6f + 20).dp
        }
    }
    val total = widths.fold(0.dp) { a, b -> a + b }
    @Composable
    fun Line(cells: List<String>, head: Boolean) {
        Row(
            Modifier
                .width(total)
                .background(if (head) OwlexColors.Fill else Color.Transparent)
                .padding(vertical = 7.dp)
        ) {
            widths.forEachIndexed { c, w ->
                Text(
                    cells.getOrNull(c) ?: "",
                    Modifier.width(w).padding(horizontal = 10.dp),
                    style = ReaderMono.copy(fontWeight = if (head) FontWeight.Bold else FontWeight.Normal),
                    color = if (head) OwlexColors.TextPrimary else OwlexColors.TextSecondary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
        }
        Box(Modifier.width(total).height(OwlexSize.Hairline).background(OwlexColors.Divider))
    }
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(Modifier.fillMaxSize()) {
            if (note != null) Text(note, Modifier.padding(horizontal = OwlexSpace.md, vertical = OwlexSpace.xs), style = OwlexType.Hint, color = OwlexColors.TextTertiary)
            Box(Modifier.fillMaxSize().horizontalScroll(rememberScrollState())) {
                LazyColumn(Modifier.width(total).fillMaxSize(), contentPadding = PaddingValues(bottom = OwlexSpace.xxl)) {
                    item { Line(header, head = true) }
                    items(rows) { Line(it, head = false) }
                }
            }
        }
    }
}

@Composable
private fun DatabaseReader(file: File) {
    var table by remember { mutableStateOf<String?>(null) }
    val tables by produceState<List<String>?>(null, file) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS).use { db ->
                    db.rawQuery("SELECT name FROM sqlite_master WHERE type IN ('table','view') AND name NOT LIKE 'sqlite_%' ORDER BY name", null).use { c ->
                        buildList { while (c.moveToNext()) add(c.getString(0)) }
                    }
                }
            }.onFailure { AppLog.w(TAG, "Could not open a database: ${it.message}") }.getOrDefault(emptyList())
        }
    }
    val all = tables ?: return Loading()
    if (all.isEmpty()) return ReaderNote("No tables in this database, or it could not be opened")
    val chosen = table ?: all.first()
    val data by produceState<Triple<List<String>, List<List<String>>, Long>?>(null, file, chosen) {
        value = null
        value = withContext(Dispatchers.IO) {
            runCatching {
                SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS).use { db ->
                    val quoted = "\"" + chosen.replace("\"", "\"\"") + "\""
                    val count = db.rawQuery("SELECT count(*) FROM $quoted", null).use { if (it.moveToFirst()) it.getLong(0) else 0L }
                    db.rawQuery("SELECT * FROM $quoted LIMIT 500", null).use { c ->
                        val names = c.columnNames.toList()
                        val rows = buildList {
                            while (c.moveToNext()) add(names.indices.map { i ->
                                when (c.getType(i)) {
                                    android.database.Cursor.FIELD_TYPE_NULL -> "NULL"
                                    android.database.Cursor.FIELD_TYPE_BLOB -> "(${c.getBlob(i).size} bytes)"
                                    else -> c.getString(i)
                                }
                            })
                        }
                        Triple(names, rows, count)
                    }
                }
            }.getOrDefault(Triple(listOf("error"), listOf(listOf("Could not read $chosen")), 0L))
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = OwlexSpace.md, vertical = OwlexSpace.xs),
            horizontalArrangement = Arrangement.spacedBy(OwlexSpace.xs)
        ) {
            all.forEach { t -> com.owlex.ai.ui.components.Chip(t, { table = t }, selected = t == chosen) }
        }
        val d = data
        if (d == null) Loading()
        else Table(d.first, d.second, note = "${d.third} rows" + if (d.third > 500) " · showing the first 500" else "")
    }
}

// ---------------------------------------------------------------------------------------
// Pictures
// ---------------------------------------------------------------------------------------

/** Pinch to zoom, drag to move, double tap to fit again. Animated GIF and WebP play. */
@Composable
private fun ImageReader(file: File) {
    val drawable by produceState<Result<Drawable>?>(null, file) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                if (Build.VERSION.SDK_INT >= 28) {
                    ImageDecoder.decodeDrawable(ImageDecoder.createSource(file)) { decoder, info, _ ->
                        // Very large pictures are halved until they fit in memory.
                        var sample = 1
                        while (info.size.width / sample * (info.size.height / sample) > 24_000_000) sample *= 2
                        if (sample > 1) decoder.setTargetSampleSize(sample)
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    }
                } else {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(file.path, bounds)
                    var sample = 1
                    while (bounds.outWidth / sample * (bounds.outHeight / sample) > 24_000_000) sample *= 2
                    val bitmap = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
                        ?: error("Not a picture this phone can read")
                    android.graphics.drawable.BitmapDrawable(null, bitmap)
                }
            }
        }
    }
    val result = drawable ?: return Loading()
    val d = result.getOrElse { return ReaderNote("Could not show this picture: ${it.message}") }
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    Column(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        scale = (scale * zoom).coerceIn(1f, 10f)
                        offset = if (scale == 1f) Offset.Zero else offset + pan
                    }
                }
                .pointerInput(Unit) { detectTapGestures(onDoubleTap = { scale = if (scale > 1f) 1f else 2.5f; offset = Offset.Zero }) },
            contentAlignment = Alignment.Center
        ) {
            AndroidView(
                factory = { context ->
                    ImageView(context).apply {
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        setImageDrawable(d)
                        (d as? Animatable)?.start()
                    }
                },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(OwlexSpace.sm)
                    .graphicsLayer { scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y }
            )
        }
        Text(
            "${d.intrinsicWidth} × ${d.intrinsicHeight} · ${FileKinds.sizeText(file.length())}",
            Modifier.fillMaxWidth().padding(OwlexSpace.sm),
            style = OwlexType.Hint, color = OwlexColors.TextTertiary, textAlign = TextAlign.Center
        )
    }
}

// ---------------------------------------------------------------------------------------
// PDF
// ---------------------------------------------------------------------------------------

/** Pages one under the other, drawn as they come into view. */
@Composable
private fun PdfReader(file: File) {
    val lock = remember { Mutex() }
    val renderer by produceState<Result<PdfRenderer>?>(null, file) {
        value = withContext(Dispatchers.IO) {
            runCatching { PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)) }
        }
    }
    val r = renderer ?: return Loading()
    val pdf = r.getOrElse { return ReaderNote("Could not open this PDF (it may be protected by a password)") }
    DisposableEffect(pdf) { onDispose { runCatching { pdf.close() } } }
    val pages = remember(pdf) { pdf.pageCount }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val widthPx = with(LocalDensity.current) { (maxWidth - OwlexSpace.md * 2).roundToPx() }
        LazyColumn(
            Modifier.fillMaxSize().background(OwlexColors.Fill),
            contentPadding = PaddingValues(OwlexSpace.md),
            verticalArrangement = Arrangement.spacedBy(OwlexSpace.md)
        ) {
            items(pages) { i ->
                val page by produceState<Bitmap?>(null, pdf, i, widthPx) {
                    value = withContext(Dispatchers.IO) {
                        lock.withLock {
                            runCatching {
                                pdf.openPage(i).use { p ->
                                    val height = (widthPx.toFloat() * p.height / p.width).toInt().coerceAtLeast(1)
                                    Bitmap.createBitmap(widthPx, height, Bitmap.Config.ARGB_8888).also { b ->
                                        b.eraseColor(android.graphics.Color.WHITE)
                                        p.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                    }
                                }
                            }.getOrNull()
                        }
                    }
                }
                val b = page
                if (b == null) {
                    Box(Modifier.fillMaxWidth().aspectRatio(0.707f).background(Color.White))
                } else {
                    Image(b.asImageBitmap(), "Page ${i + 1}", Modifier.fillMaxWidth().aspectRatio(b.width.toFloat() / b.height), contentScale = ContentScale.FillWidth)
                }
                Text("${i + 1} / $pages", Modifier.fillMaxWidth().padding(top = 4.dp), style = OwlexType.Hint, color = OwlexColors.TextTertiary, textAlign = TextAlign.Center)
            }
        }
    }
}

// ---------------------------------------------------------------------------------------
// Sound and video
// ---------------------------------------------------------------------------------------

private fun timeText(ms: Int): String {
    val s = ms / 1000
    return if (s >= 3600) String.format(Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
    else String.format(Locale.US, "%d:%02d", s / 60, s % 60)
}

/** The cover (or a note), the title and artist, a bar to move through it, play and pause. */
@Composable
private fun AudioReader(file: File) {
    val info by produceState<Triple<String?, String?, Bitmap?>?>(null, file) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                MediaMetadataRetriever().let { m ->
                    try {
                        m.setDataSource(file.path)
                        Triple(
                            m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE),
                            m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST),
                            m.embeddedPicture?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                        )
                    } finally { m.release() }
                }
            }.getOrDefault(Triple(null, null, null))
        }
    }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var failed by remember { mutableStateOf<String?>(null) }
    var playing by remember { mutableStateOf(false) }
    var position by remember { mutableIntStateOf(0) }
    var duration by remember { mutableIntStateOf(0) }
    var seeking by remember { mutableStateOf<Float?>(null) }
    DisposableEffect(file) {
        val p = runCatching {
            MediaPlayer().apply {
                setDataSource(file.path)
                prepare()
                setOnCompletionListener { playing = false; position = 0; seekTo(0) }
            }
        }.onFailure { failed = it.message ?: "unknown error" }.getOrNull()
        player = p
        duration = p?.duration?.coerceAtLeast(0) ?: 0
        onDispose { p?.release(); player = null }
    }
    LaunchedEffect(playing) {
        while (playing) { player?.let { position = it.currentPosition }; delay(200) }
    }
    if (failed != null) return ReaderNote("This phone cannot play this file")
    Column(
        Modifier.fillMaxSize().padding(OwlexSpace.xl),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        val cover = info?.third
        Box(
            Modifier.size(200.dp).clip(RoundedCornerShape(28.dp)).background(OwlexColors.Fill),
            contentAlignment = Alignment.Center
        ) {
            if (cover != null) Image(cover.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            else Icon(Iconsax.Music, null, Modifier.size(64.dp), tint = OwlexColors.TextTertiary)
        }
        Spacer(Modifier.height(OwlexSpace.lg))
        Text(info?.first ?: file.nameWithoutExtension, style = OwlexType.Title, color = OwlexColors.TextPrimary, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
        info?.second?.let { Text(it, style = OwlexType.Hint, color = OwlexColors.TextTertiary) }
        Spacer(Modifier.height(OwlexSpace.lg))
        Slider(
            value = seeking ?: if (duration > 0) position.toFloat() / duration else 0f,
            onValueChange = { seeking = it },
            onValueChangeFinished = {
                seeking?.let { f -> position = (f * duration).toInt(); player?.seekTo(position) }
                seeking = null
            },
            colors = SliderDefaults.colors(
                thumbColor = OwlexColors.TextPrimary, activeTrackColor = OwlexColors.TextPrimary, inactiveTrackColor = OwlexColors.Divider
            )
        )
        Row(Modifier.fillMaxWidth()) {
            Text(timeText(((seeking?.times(duration))?.toInt()) ?: position), style = OwlexType.Hint, color = OwlexColors.TextTertiary)
            Spacer(Modifier.weight(1f))
            Text(timeText(duration), style = OwlexType.Hint, color = OwlexColors.TextTertiary)
        }
        Spacer(Modifier.height(OwlexSpace.md))
        Box(
            Modifier
                .size(64.dp)
                .clip(CircleShape)
                .background(OwlexColors.Primary)
                .clickable {
                    val p = player ?: return@clickable
                    if (playing) { p.pause(); playing = false } else { p.start(); playing = true }
                },
            contentAlignment = Alignment.Center
        ) {
            Icon(if (playing) Iconsax.Pause else Iconsax.Play, if (playing) "Pause" else "Play", Modifier.size(28.dp), tint = OwlexColors.OnPrimary)
        }
    }
}

/** The phone's own video view, with its controls on a tap. */
@Composable
private fun VideoReader(file: File) {
    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        AndroidView(
            factory = { context ->
                FrameLayout(context).apply {
                    val video = VideoView(context)
                    addView(video, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, android.view.Gravity.CENTER))
                    val controls = MediaController(context)
                    controls.setAnchorView(video)
                    video.setMediaController(controls)
                    video.setVideoPath(file.path)
                    video.setOnPreparedListener { it.isLooping = false; video.start(); controls.show(2500) }
                    video.setOnErrorListener { _, what, _ -> AppLog.w(TAG, "Could not play a video ($what)"); false }
                }
            },
            onRelease = { (it.getChildAt(0) as? VideoView)?.stopPlayback() },
            modifier = Modifier.fillMaxSize()
        )
    }
}

// ---------------------------------------------------------------------------------------
// Archives
// ---------------------------------------------------------------------------------------

private data class ArchiveEntry(val path: String, val size: Long, val folder: Boolean)

private fun listArchive(file: File): List<ArchiveEntry> {
    val ext = FileKinds.extensionOf(file.name)
    val out = ArrayList<ArchiveEntry>()
    if (ext == "tar" || ext == "tgz" || ext == "gz") {
        val raw = file.inputStream().buffered()
        val input = if (ext == "tar") raw else GZIPInputStream(raw)
        input.use { s ->
            TarReader(s).forEach { e, _ ->
                if (out.size < 5000 && e.path.isNotEmpty()) out += ArchiveEntry(e.path, e.size, e.type == TarReader.Type.Directory)
            }
        }
    } else {
        ZipFile(file).use { zip ->
            val all = zip.entries()
            while (all.hasMoreElements() && out.size < 5000) {
                val e = all.nextElement()
                out += ArchiveEntry(e.name.trimEnd('/'), e.size.coerceAtLeast(0), e.isDirectory)
            }
        }
    }
    return out
}

/** What is inside, and a button to unpack it into a folder next to it. */
@Composable
private fun ArchiveReader(file: File, onExtract: (File) -> Unit) {
    val entries by produceState<Result<List<ArchiveEntry>>?>(null, file) {
        value = withContext(Dispatchers.IO) { runCatching { listArchive(file) } }
    }
    val r = entries ?: return Loading()
    val list = r.getOrElse { return ReaderNote("Could not look inside this archive") }
    val files = list.count { !it.folder }
    val total = list.sumOf { it.size }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = OwlexSpace.xxl)) {
        item {
            Column(Modifier.padding(OwlexSpace.md)) {
                Text("$files files · ${FileKinds.sizeText(total)} unpacked", style = OwlexType.Hint, color = OwlexColors.TextTertiary)
                if (FileKinds.extensionOf(file.name) !in setOf("apk", "docx", "xlsx", "pptx", "odt", "ods", "odp", "epub")) {
                    Spacer(Modifier.height(OwlexSpace.sm))
                    PrimaryButton("Extract here", { onExtract(file) })
                }
            }
        }
        items(list) { e ->
            Row(Modifier.fillMaxWidth().padding(horizontal = OwlexSpace.md, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                val kind = if (e.folder) FileKind.Folder else FileKinds.guess(e.path.substringAfterLast('/')) ?: FileKind.Binary
                Icon(iconOf(kind), null, Modifier.size(18.dp), tint = tintOf(kind))
                Spacer(Modifier.width(OwlexSpace.sm))
                Text(e.path, Modifier.weight(1f), style = OwlexType.Label, color = OwlexColors.TextPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (!e.folder) Text(FileKinds.sizeText(e.size), style = OwlexType.Hint, color = OwlexColors.TextTertiary)
            }
        }
    }
}

/** Unpacks [archive] into [target], never outside it. Returns the number of files. */
fun extractArchive(archive: File, target: File): Int {
    val root = target.canonicalFile
    fun inside(name: String): File? {
        val f = File(root, name).canonicalFile
        return f.takeIf { it.path == root.path || it.path.startsWith(root.path + File.separator) }
    }
    var count = 0
    val ext = FileKinds.extensionOf(archive.name)
    if (ext == "tar" || ext == "tgz" || ext == "gz") {
        val raw = archive.inputStream().buffered()
        (if (ext == "tar") raw else GZIPInputStream(raw)).use { s ->
            TarReader(s).forEach { e, data ->
                val f = inside(e.path) ?: return@forEach
                when (e.type) {
                    TarReader.Type.Directory -> f.mkdirs()
                    TarReader.Type.File -> { f.parentFile?.mkdirs(); f.outputStream().use { data.copyTo(it) }; count++ }
                    TarReader.Type.Symlink -> runCatching { f.parentFile?.mkdirs(); android.system.Os.symlink(e.linkTarget, f.path) }
                    else -> {}
                }
            }
        }
    } else {
        ZipFile(archive).use { zip ->
            val all = zip.entries()
            while (all.hasMoreElements()) {
                val e = all.nextElement()
                val f = inside(e.name) ?: continue
                if (e.isDirectory) { f.mkdirs(); continue }
                f.parentFile?.mkdirs()
                zip.getInputStream(e).use { input -> f.outputStream().use { input.copyTo(it) } }
                count++
            }
        }
    }
    return count
}

// ---------------------------------------------------------------------------------------
// Fonts
// ---------------------------------------------------------------------------------------

@Composable
private fun FontReader(file: File) {
    val typeface by produceState<Result<Typeface>?>(null, file) {
        value = withContext(Dispatchers.IO) { runCatching { Typeface.createFromFile(file) } }
    }
    val t = typeface ?: return Loading()
    val face = t.getOrElse { return ReaderNote("Could not read this font") }
    val family = remember(face) { FontFamily(face) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(OwlexSpace.md)) {
        Text(file.nameWithoutExtension, style = OwlexType.Hint, color = OwlexColors.TextTertiary)
        Spacer(Modifier.height(OwlexSpace.md))
        listOf(40, 28, 20, 15).forEach { size ->
            Text("The quick brown fox jumps over the lazy dog", style = TextStyle(fontFamily = family, fontSize = size.sp, lineHeight = (size * 1.3f).sp), color = OwlexColors.TextPrimary)
            Spacer(Modifier.height(OwlexSpace.sm))
        }
        Spacer(Modifier.height(OwlexSpace.md))
        listOf(
            "ABCDEFGHIJKLMNOPQRSTUVWXYZ", "abcdefghijklmnopqrstuvwxyz", "0123456789 !?&@#%()[]{}",
            "أبجد هوز حطي كلمن سعفص قرشت", "Ð Ñ Ç É Ü ß Ø Å"
        ).forEach {
            Text(it, style = TextStyle(fontFamily = family, fontSize = 22.sp, lineHeight = 32.sp), color = OwlexColors.TextPrimary)
            Spacer(Modifier.height(OwlexSpace.xs))
        }
    }
}

// ---------------------------------------------------------------------------------------
// Bytes
// ---------------------------------------------------------------------------------------

/** Offset, sixteen bytes in hex and the same as characters, a line at a time. */
@Composable
private fun BytesReader(file: File, explain: Boolean, onOpenElsewhere: () -> Unit) {
    val access = remember(file) { runCatching { RandomAccessFile(file, "r") }.getOrNull() }
    DisposableEffect(access) { onDispose { runCatching { access?.close() } } }
    val ra = access ?: return ReaderNote("Could not read this file")
    val size = remember(file) { file.length() }
    val blocks = remember(file) { LruCache<Long, ByteArray>(64) }
    fun block(index: Long): ByteArray = blocks.get(index) ?: run {
        val bytes = ByteArray(4096)
        val read = runCatching { synchronized(ra) { ra.seek(index * 4096); ra.read(bytes) } }.getOrDefault(-1)
        bytes.copyOf(read.coerceAtLeast(0)).also { blocks.put(index, it) }
    }
    val rows = ((size + 15) / 16).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    val colors = if (LocalOwlexPalette.current.isDark) CodeColors.Dark else CodeColors.Light
    val style = ReaderMono.copy(fontSize = 11.sp, lineHeight = 16.sp)
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = OwlexSpace.xxl)) {
            if (explain) item {
                Column(Modifier.padding(OwlexSpace.md)) {
                    Text(
                        "This file is not text or a kind OwlexAi reads, so here are its bytes (${FileKinds.sizeText(size)}).",
                        style = OwlexType.Hint, color = OwlexColors.TextTertiary
                    )
                    Spacer(Modifier.height(OwlexSpace.xs))
                    Text("Open it in another app", Modifier.clickable(onClick = onOpenElsewhere).padding(vertical = 4.dp), style = OwlexType.Label, color = OwlexColors.Blue)
                }
            }
            items(rows) { row ->
                val offset = row * 16L
                val b = block(offset / 4096)
                val start = (offset % 4096).toInt()
                val bytes = (start until minOf(start + 16, b.size)).map { b[it].toInt() and 0xFF }
                val hex = StringBuilder()
                for (i in 0 until 16) {
                    hex.append(if (i < bytes.size) String.format(Locale.US, "%02x", bytes[i]) else "  ")
                    hex.append(if (i == 7) "  " else " ")
                }
                val chars = bytes.joinToString("") { if (it in 0x20..0x7E) it.toChar().toString() else "·" }
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = OwlexSpace.sm, vertical = 1.dp)) {
                    Text(String.format(Locale.US, "%08x  ", offset), style = style, color = OwlexColors.TextPlaceholder, maxLines = 1, softWrap = false)
                    Text(hex.toString(), style = style, color = colors.text, maxLines = 1, softWrap = false)
                    Text(" $chars", style = style, color = colors.string, maxLines = 1, softWrap = false)
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------------------
// Icons
// ---------------------------------------------------------------------------------------

fun iconOf(kind: FileKind) = when (kind) {
    FileKind.Folder -> Iconsax.Folder
    FileKind.Code, FileKind.Json, FileKind.Html -> Iconsax.DocumentCode
    FileKind.Text -> Iconsax.Document
    FileKind.Markdown -> Iconsax.TextBlock
    FileKind.Csv, FileKind.Database -> Iconsax.Ram
    FileKind.Image, FileKind.Svg -> Iconsax.ImageIcon
    FileKind.Pdf -> Iconsax.Document
    FileKind.Audio -> Iconsax.Music
    FileKind.Video -> Iconsax.VideoPlay
    FileKind.Archive -> Iconsax.Box
    FileKind.Font -> Iconsax.TextIcon
    FileKind.Binary -> Iconsax.Cpu
}

/** A soft colour per kind, for the icon's square. */
fun tintOf(kind: FileKind): Color = when (kind) {
    FileKind.Folder -> Color(0xFF4A7BD0)
    FileKind.Code, FileKind.Json, FileKind.Html, FileKind.Svg -> Color(0xFF8A5CC9)
    FileKind.Markdown, FileKind.Text -> Color(0xFF6B7380)
    FileKind.Csv, FileKind.Database -> Color(0xFF2E9A6B)
    FileKind.Image -> Color(0xFFD9822B)
    FileKind.Pdf -> Color(0xFFD64545)
    FileKind.Audio -> Color(0xFFCF4C8A)
    FileKind.Video -> Color(0xFFCF4C8A)
    FileKind.Archive -> Color(0xFFB0862C)
    FileKind.Font -> Color(0xFF3F8F9F)
    FileKind.Binary -> Color(0xFF7C8591)
}
