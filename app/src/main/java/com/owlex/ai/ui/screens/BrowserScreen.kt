package com.owlex.ai.ui.screens

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.owlex.ai.AppLog
import com.owlex.ai.linux.Distros
import com.owlex.ai.linux.LinuxEnv
import com.owlex.ai.projects.Projects
import com.owlex.ai.ui.components.Chip
import com.owlex.ai.ui.components.OwlexDialog
import com.owlex.ai.ui.components.TextFieldBox
import com.owlex.ai.ui.components.IconStyle
import com.owlex.ai.ui.components.RoundIconButton
import com.owlex.ai.ui.components.SecondaryButton
import com.owlex.ai.ui.components.TopBar
import com.owlex.ai.ui.theme.Iconsax
import com.owlex.ai.ui.theme.OwlexColors
import com.owlex.ai.ui.theme.OwlexRadius
import com.owlex.ai.ui.theme.OwlexSize
import com.owlex.ai.ui.theme.OwlexSpace
import com.owlex.ai.ui.theme.OwlexType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Every page is fetched here rather than by the WebView, so it can carry a policy that keeps
 * the page's own scripts on its own server: no sockets, fetches or frames to anywhere else,
 * which the WebView would not otherwise ask about. Redirects are followed only within the
 * project's ports.
 */
/**
 * Public libraries a page may load its styles, fonts and scripts from (Tailwind, Pico, Bootstrap,
 * Chart.js, Google Fonts…), read only: the page still cannot send anything anywhere but its own server.
 */
private val CDN_HOSTS = setOf(
    "cdn.jsdelivr.net", "unpkg.com", "cdnjs.cloudflare.com", "cdn.tailwindcss.com",
    "fonts.googleapis.com", "fonts.gstatic.com", "esm.sh", "code.jquery.com", "stackpath.bootstrapcdn.com"
)
private val CDN = CDN_HOSTS.joinToString(" ") { "https://$it" }

private val POLICY =
    "default-src 'self' data: blob: 'unsafe-inline' 'unsafe-eval'; " +
        "script-src 'self' 'unsafe-inline' 'unsafe-eval' blob: $CDN; style-src 'self' 'unsafe-inline' $CDN; " +
        "font-src 'self' data: $CDN; img-src 'self' data: blob: $CDN; connect-src 'self'; " +
        "form-action 'self'; frame-src 'self' data: blob:; worker-src 'self' blob:; object-src 'none'; base-uri 'self'"

/** A plain GET of a library from a public CDN. */
private fun isCdn(request: WebResourceRequest): Boolean =
    request.method == "GET" && request.url.scheme == "https" && request.url.host in CDN_HOSTS

private fun blockedResponse() = WebResourceResponse(
    "text/plain", "utf-8", 403, "Blocked", mapOf("Cache-Control" to "no-store"), ByteArrayInputStream(ByteArray(0))
)

private fun fetchLocal(request: WebResourceRequest, allowed: (Uri) -> Boolean): WebResourceResponse? {
  return try {
    var url = request.url.toString()
    var conn: HttpURLConnection
    var hops = 0
    while (true) {
        conn = (URL(url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = 5_000
            readTimeout = 60_000
            useCaches = false
            request.requestHeaders.forEach { (k, v) -> if (!k.equals("Cookie", true)) setRequestProperty(k, v) }
            CookieManager.getInstance().getCookie(url)?.let { setRequestProperty("Cookie", it) }
        }
        val code = conn.responseCode
        conn.headerFields["Set-Cookie"]?.forEach { CookieManager.getInstance().setCookie(url, it) }
        if (code !in 300..399) break
        val next = conn.getHeaderField("Location")?.let { URL(URL(url), it).toString() }
        conn.disconnect()
        if (next == null || !allowed(Uri.parse(next)) || ++hops > 5) return blockedResponse()
        url = next
    }
    val type = conn.contentType ?: "application/octet-stream"
    val mime = type.substringBefore(';').trim()
    val charset = Regex("charset=([^;]+)", RegexOption.IGNORE_CASE).find(type)?.groupValues?.get(1)?.trim()
    val headers = conn.headerFields
        .filterKeys { it != null && !it.equals("Content-Security-Policy", true) && !it.equals("Set-Cookie", true) &&
            !it.equals("Content-Length", true) && !it.equals("Transfer-Encoding", true) && !it.equals("Content-Encoding", true) }
        .mapValues { it.value.joinToString(", ") } + mapOf("Content-Security-Policy" to POLICY, "Cache-Control" to "no-store")
    val code = conn.responseCode
    val body = if (code >= 400) conn.errorStream ?: ByteArrayInputStream(ByteArray(0)) else conn.inputStream
    WebResourceResponse(mime, charset, code, conn.responseMessage?.takeIf { it.isNotBlank() } ?: "OK", headers, body)
} catch (e: Exception) {
    null
}
}

/** The Linux a browser belongs to: the project's own, or with no project the Linux in use. */
@Composable
internal fun envFor(key: String?): LinuxEnv.Env? {
    val projects by Projects.list.collectAsState()
    val states by Projects.states.collectAsState()
    val selected by LinuxEnv.selected.collectAsState()
    val linuxStates by LinuxEnv.states.collectAsState()
    if (key != null && key.startsWith("project-")) {
        val project = projects.firstOrNull { "project-${it.id}" == key } ?: return null
        return if (states[project.id] == Projects.State.Ready) Projects.envOf(project) else null
    }
    return Distros.byId(key ?: selected)?.takeIf { linuxStates[it.id] == LinuxEnv.State.Installed }?.let(LinuxEnv::envOf)
}

/** A local address of the phone: the only kind a project's browser opens. */
private fun isLocalHost(host: String?) =
    host == "127.0.0.1" || host == "localhost" || host == "0.0.0.0" || host == "::1" || host == "[::1]"

/**
 * The browser of one Linux, and only of it. It opens the local ports that Linux listens on:
 * every other address (the internet, other projects, the phone) is blocked, so a page can
 * neither leave its project nor reach anything outside it. A link from the project's chat
 * opens here; one that leads outside the project is not loaded, and only the user can choose
 * to open it in the phone's browser. It keeps no cookies, storage or cache once closed, and
 * grants no file, camera or location access.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BrowserScreen(envKey: String?, startUrl: String?, onBack: () -> Unit) {
    val env = envFor(envKey)
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val start = remember(startUrl) { startUrl?.let { runCatching { Uri.parse(it.trim()) }.getOrNull() } }
    val startIsLocal = start != null && isLocalHost(start.host)

    var ports by remember { mutableStateOf<List<Int>>(emptyList()) }
    // The port the user or a link asked for; it opens once something listens there.
    var wanted by rememberSaveable { mutableStateOf(if (startIsLocal) start!!.port.takeIf { it > 0 } ?: 80 else null) }
    var port by rememberSaveable { mutableStateOf<Int?>(null) }
    var address by rememberSaveable {
        mutableStateOf(if (startIsLocal) (start!!.encodedPath?.ifEmpty { null } ?: "/") + (start.encodedQuery?.let { "?$it" } ?: "") else "/")
    }
    var outside by rememberSaveable { mutableStateOf(if (start != null && !startIsLocal) startUrl else null) }
    var progress by remember { mutableIntStateOf(100) }
    var blocked by remember { mutableIntStateOf(0) }
    var lastBlocked by remember { mutableStateOf<String?>(null) }
    var checked by remember { mutableStateOf(false) }
    var webView by remember { mutableStateOf<WebView?>(null) }
    var canGoBack by remember { mutableStateOf(false) }
    // Read by the WebView's threads: the ports this page may load from.
    val allowed = remember { java.util.concurrent.atomic.AtomicReference<Set<Int>>(emptySet()) }

    suspend fun refreshPorts() {
        val e = env ?: return
        val live = withContext(Dispatchers.IO) { LinuxEnv.livePortsOf(e) }
        ports = live
        allowed.set(live.toSet())
        checked = true
        port = when {
            wanted != null && wanted in live -> wanted
            port in live -> port
            wanted != null -> null
            else -> live.lastOrNull()
        }
    }

    // Looks for the Linux's servers, often while none is up.
    LaunchedEffect(env?.key) {
        while (true) {
            refreshPorts()
            delay(if (port == null) 2_000 else 8_000)
        }
    }

    fun urlOf(p: Int, path: String) = "http://127.0.0.1:$p" + (if (path.startsWith("/")) path else "/$path")

    fun isAllowed(uri: Uri): Boolean {
        val scheme = uri.scheme ?: return false
        if (scheme == "about" || scheme == "data" || scheme == "blob") return true
        if (scheme != "http" && scheme != "ws") return false
        if (uri.host != "127.0.0.1" && uri.host != "localhost") return false
        return uri.port in allowed.get()
    }

    // Opens the port once both it and the page are there.
    LaunchedEffect(port, webView) {
        val p = port ?: return@LaunchedEffect
        val w = webView ?: return@LaunchedEffect
        w.loadUrl(urlOf(p, address))
    }

    // Leaves nothing behind.
    DisposableEffect(Unit) {
        onDispose {
            webView?.apply { stopLoading(); clearHistory(); clearCache(true); clearFormData(); destroy() }
            CookieManager.getInstance().removeAllCookies(null)
            WebStorage.getInstance().deleteAllData()
        }
    }

    if (canGoBack) BackHandler { webView?.goBack() }

    var editing by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }

    fun go() {
        wanted = port ?: wanted
        port?.let { webView?.loadUrl(urlOf(it, address)) }
    }

    if (editing) {
        OwlexDialog(
            title = "Open a page",
            onDismiss = { editing = false },
            confirm = "Open",
            onConfirm = {
                address = draft.replace(" ", "").let { if (it.startsWith("/")) it else "/$it" }
                editing = false
                go()
            }
        ) {
            TextFieldBox(draft, { draft = it }, placeholder = "/path")
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(OwlexColors.Background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
    ) {
        TopBar(
            title = "Browser",
            // The page's address, under the title; tap it to type another path.
            subtitle = (port ?: wanted)?.let { "localhost:$it$address" } ?: env?.label?.let { "$it · isolated" },
            onTitleClick = { if (port != null) { draft = address; editing = true } },
            leading = { RoundIconButton(Iconsax.ArrowLeft, "Back", onClick = onBack) },
            trailing = { RoundIconButton(Iconsax.Refresh, "Reload", { scope.launch { refreshPorts() }; webView?.reload() }) }
        )

        if (ports.size > 1) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = OwlexSpace.md, vertical = OwlexSpace.xs),
                horizontalArrangement = Arrangement.spacedBy(OwlexSpace.xs)
            ) {
                ports.forEach { p -> Chip(":$p", { address = "/"; wanted = p; port = p }, selected = p == port) }
            }
        }
        // A thin line under the bar, that fills while a page loads.
        if (port != null && progress < 100) {
            LinearProgressIndicator(progress = { progress / 100f }, Modifier.fillMaxWidth().height(2.dp), color = OwlexColors.Accent, trackColor = OwlexColors.Divider)
        } else {
            Box(Modifier.fillMaxWidth().height(OwlexSize.Hairline).background(OwlexColors.Divider))
        }

        Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
            val p = port
            if (outside != null) {
                Notice(
                    title = "This link leaves ${env?.label ?: "the project"}",
                    body = (Uri.parse(outside).host ?: outside!!) +
                        "\n\nThe project's browser only opens what this project serves, so nothing here can reach it.",
                    action = "Open in the phone's browser",
                    onAction = {
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(outside))) }
                        outside = null
                    },
                    secondary = "Stay here",
                    onSecondary = { outside = null }
                )
            } else if (p == null) {
                Notice(
                    title = when {
                        env == null -> "No Linux yet"
                        !checked -> "Looking for servers…"
                        wanted != null -> "Nothing at port $wanted yet"
                        else -> "Nothing is running in ${env.label}"
                    },
                    body = when {
                        env == null -> "Make a project or install a Linux first."
                        wanted != null -> "It opens here as soon as ${env.label} serves on port $wanted."
                        else -> "Ask Owly to start a web server (on port ${LinuxEnv.portOf(env)}). It shows here as soon as it is up."
                    }
                )
            } else {
                // Made only once there is a page to show, and kept inside its box.
                AndroidView(
                    factory = { ctx ->
                        WebView(ctx).apply {
                            // Fills its box: with Compose's default wrap-content size the page
                            // measures the viewport wrong, so 100vh layouts end up off screen.
                            layoutParams = android.view.ViewGroup.LayoutParams(
                                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                                android.view.ViewGroup.LayoutParams.MATCH_PARENT
                            )
                            setBackgroundColor(android.graphics.Color.WHITE)
                            settings.apply {
                                javaScriptEnabled = true
                                domStorageEnabled = true
                                allowFileAccess = false
                                allowContentAccess = false
                                setGeolocationEnabled(false)
                                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                                setSupportMultipleWindows(false)
                                javaScriptCanOpenWindowsAutomatically = false
                                cacheMode = WebSettings.LOAD_NO_CACHE
                                saveFormData = false
                                useWideViewPort = true
                                loadWithOverviewMode = false
                            }
                            CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                    if (isAllowed(request.url)) return false
                                    blocked++
                                    lastBlocked = request.url.toString()
                                    // A link the user followed out of the project: they may open it outside.
                                    if (request.hasGesture() && request.isForMainFrame && request.url.scheme in setOf("http", "https")) {
                                        outside = request.url.toString()
                                    }
                                    AppLog.i("Browser", "Blocked a link out of the project: ${request.url.host}")
                                    return true
                                }

                                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                                    if (isAllowed(request.url)) {
                                        return if (request.url.scheme == "http" && request.method == "GET") fetchLocal(request, ::isAllowed) else null
                                    }
                                    // Styles, fonts and scripts of public libraries: the WebView loads them itself.
                                    if (isCdn(request)) return null
                                    AppLog.i("Browser", "Blocked ${request.method} ${request.url}")
                                view.post { blocked++; lastBlocked = request.url.toString() }
                                    return blockedResponse()
                                }

                                override fun onPageFinished(view: WebView, url: String?) {
                                    AppLog.i("Browser", "Loaded $url · ${view.title}")
                                }

                                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError) {
                                    AppLog.w("Browser", "Could not load ${request.url}: ${error.errorCode} ${error.description}")
                                }

                                override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                                    if (response.statusCode != 403 || response.reasonPhrase != "Blocked") {
                                        AppLog.w("Browser", "HTTP ${response.statusCode} for ${request.url}")
                                    }
                                }

                                override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                                    AppLog.i("Browser", "Opening $url")
                                    url?.let { Uri.parse(it) }?.takeIf { it.host == "127.0.0.1" }?.let { u ->
                                        address = (u.encodedPath ?: "/") + (u.encodedQuery?.let { "?$it" } ?: "")
                                    }
                                }

                                override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                                    canGoBack = view.canGoBack()
                                }
                            }
                            webChromeClient = object : WebChromeClient() {
                                override fun onProgressChanged(view: WebView, newProgress: Int) { progress = newProgress }
                                override fun onPermissionRequest(request: PermissionRequest) {
                                    AppLog.i("Browser", "Denied a page's request for ${request.resources.joinToString()}")
                                    request.deny()
                                }
                                override fun onConsoleMessage(message: android.webkit.ConsoleMessage): Boolean {
                                    AppLog.i("Browser", "Console ${message.messageLevel()}: ${message.message()} (${message.sourceId()}:${message.lineNumber()})")
                                    return true
                                }
                            }
                            setDownloadListener { _, _, _, _, _ -> }
                            webView = this
                        }
                    },
                    onRelease = { if (webView === it) webView = null; it.destroy() },
                    modifier = Modifier.fillMaxSize().clipToBounds()
                )
            }
        }

        // What isolation stopped, in a quiet line at the bottom.
        if (blocked > 0) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { blocked = 0; lastBlocked = null }
                    .background(OwlexColors.Drawer)
                    .padding(horizontal = OwlexSpace.md, vertical = OwlexSpace.xs),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Blocked $blocked request${if (blocked == 1) "" else "s"} leaving the project" +
                        (lastBlocked?.let { " · " + (Uri.parse(it).host ?: it) } ?: ""),
                    Modifier.weight(1f),
                    style = OwlexType.Hint, color = OwlexColors.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun Notice(
    title: String,
    body: String,
    action: String? = null,
    onAction: () -> Unit = {},
    secondary: String? = null,
    onSecondary: () -> Unit = {}
) {
    Column(
        Modifier.fillMaxSize().background(OwlexColors.Background).padding(OwlexSpace.xxl),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(Iconsax.Global, null, Modifier.size(36.dp), tint = OwlexColors.Accent)
        Spacer(Modifier.height(OwlexSpace.md))
        Text(title, style = OwlexType.Title, color = OwlexColors.TextPrimary, textAlign = TextAlign.Center)
        Spacer(Modifier.height(OwlexSpace.xs))
        Text(body, style = OwlexType.Hint, color = OwlexColors.TextSecondary, textAlign = TextAlign.Center)
        if (action != null) {
            Spacer(Modifier.height(OwlexSpace.xl))
            SecondaryButton(action, onAction)
        }
        if (secondary != null) {
            Spacer(Modifier.height(OwlexSpace.xs))
            Text(
                secondary,
                Modifier.clip(OwlexRadius.PillShape).clickable(onClick = onSecondary).padding(horizontal = OwlexSpace.md, vertical = OwlexSpace.xs),
                style = OwlexType.Hint, color = OwlexColors.TextSecondary
            )
        }
    }
}
