package org.molstar.viewer

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.util.Log
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

class MainActivity : ComponentActivity() {
    private lateinit var rootView: FrameLayout
    private lateinit var webView: WebView
    private lateinit var assetLoader: WebViewAssetLoader
    private lateinit var viewerFilesDir: File
    private var viewerReady = false
    private var viewerBootFailed = false
    private var lastViewerError: String? = null
    private var webFileChooserCallback: ValueCallback<Array<Uri>>? = null
    private var recoveryDialog: AlertDialog? = null
    private var lastSystemInsets = "unapplied"
    @Volatile private var currentSystemTheme = "light"
    private val pendingCommands = ArrayDeque<JSONObject>()

    private val navigateBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = webView.goBack()
    }

    private val fileChooser = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val callback = webFileChooserCallback
        webFileChooserCallback = null
        val selected = result.data?.clipData?.uris().orEmpty()
        val files = when {
            result.resultCode != RESULT_OK -> null
            selected.isNotEmpty() -> selected.toTypedArray()
            else -> WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
        }
        callback?.onReceiveValue(files)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        currentSystemTheme = resolveSystemTheme(resources.configuration)

        rootView = FrameLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            setBackgroundColor(hostBackgroundColor(currentSystemTheme))
            clipToPadding = true
        }
        setContentView(rootView)
        updateSystemBarAppearance(currentSystemTheme)
        applySystemBarInsets(rootView)
        rootView.requestApplyInsets()

        viewerFilesDir = createTransportDirectory()
        assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .addPathHandler(
                "/native-files/",
                WebViewAssetLoader.InternalStoragePathHandler(this, viewerFilesDir),
            )
            .build()

        onBackPressedDispatcher.addCallback(this, navigateBack)
        createWebView(savedInstanceState)
        handleIncomingIntent(intent)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(savedInstanceState: Bundle?) {
        viewerReady = false
        viewerBootFailed = false
        lastViewerError = null
        webView = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            setBackgroundColor(hostBackgroundColor(currentSystemTheme))
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                mediaPlaybackRequiresUserGesture = false
            }
            addJavascriptInterface(NativeBridge(), "MolAndroid")
            webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean {
                    Log.d(
                        TAG,
                        "JS ${consoleMessage.messageLevel()}: ${consoleMessage.message()} " +
                            "(${consoleMessage.sourceId()}:${consoleMessage.lineNumber()})",
                    )
                    return true
                }

                override fun onShowFileChooser(
                    webView: WebView,
                    filePathCallback: ValueCallback<Array<Uri>>,
                    fileChooserParams: WebChromeClient.FileChooserParams,
                ): Boolean {
                    webFileChooserCallback?.onReceiveValue(null)
                    webFileChooserCallback = filePathCallback
                    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "*/*"
                        val acceptedMimeTypes = NativeFileTransport.pickerMimeTypes(
                            fileChooserParams.acceptTypes.toList(),
                        ).toTypedArray()
                        if (acceptedMimeTypes.isNotEmpty()) {
                            putExtra(Intent.EXTRA_MIME_TYPES, acceptedMimeTypes)
                        }
                        putExtra(
                            Intent.EXTRA_ALLOW_MULTIPLE,
                            fileChooserParams.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE,
                        )
                    }
                    return try {
                        fileChooser.launch(intent)
                        true
                    } catch (error: ActivityNotFoundException) {
                        Log.e(TAG, "No Android file picker is available", error)
                        webFileChooserCallback = null
                        filePathCallback.onReceiveValue(null)
                        toast("No file picker is available")
                        true
                    }
                }
            }
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView,
                    request: WebResourceRequest,
                ): WebResourceResponse? = assetLoader.shouldInterceptRequest(request.url)

                override fun shouldOverrideUrlLoading(
                    view: WebView,
                    request: WebResourceRequest,
                ): Boolean {
                    val uri = request.url
                    if (uri.host == "appassets.androidplatform.net") return false
                    // Mol* links out over http(s) only. Other schemes, including intent://
                    // URIs that can address arbitrary components, are not forwarded.
                    if (uri.scheme != "http" && uri.scheme != "https") {
                        Log.w(TAG, "Refused to open a non-web link: ${uri.scheme}")
                        return true
                    }
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, uri))
                    } catch (error: ActivityNotFoundException) {
                        Log.w(TAG, "No application can open $uri", error)
                        toast("No application can open this link")
                    }
                    return true
                }

                override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                    navigateBack.isEnabled = view.canGoBack()
                }

                override fun onPageFinished(view: WebView, url: String) {
                    Log.d(TAG, "Viewer page loaded: $url")
                }

                override fun onReceivedError(
                    view: WebView,
                    request: WebResourceRequest,
                    error: WebResourceError,
                ) {
                    if (request.isForMainFrame) {
                        reportHostFailure("WebView load failed: ${error.description}")
                    }
                }

                override fun onReceivedHttpError(
                    view: WebView,
                    request: WebResourceRequest,
                    errorResponse: WebResourceResponse,
                ) {
                    if (request.isForMainFrame) {
                        reportHostFailure("Viewer HTTP error: ${errorResponse.statusCode}")
                    }
                }

                @RequiresApi(Build.VERSION_CODES.O)
                override fun onRenderProcessGone(
                    view: WebView,
                    detail: RenderProcessGoneDetail,
                ): Boolean {
                    val message = "WebView renderer exited and was restarted"
                    Log.e(TAG, "$message; didCrash=${detail.didCrash()}")
                    (view.parent as? ViewGroup)?.removeView(view)
                    view.destroy()
                    createWebView(null)
                    viewerBootFailed = true
                    lastViewerError = message
                    showRecoveryDialog(message)
                    return true
                }
            }
        }

        rootView.addView(webView)
        if (savedInstanceState == null || webView.restoreState(savedInstanceState) == null) {
            webView.loadUrl(ViewerContract.ENTRYPOINT)
        }
        navigateBack.isEnabled = webView.canGoBack()
    }

    private fun applySystemBarInsets(container: FrameLayout) {
        ViewCompat.setOnApplyWindowInsetsListener(container) { target, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            target.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            lastSystemInsets = "${bars.left},${bars.top},${bars.right},${bars.bottom}"
            Log.d(TAG, "Applied host insets: $lastSystemInsets")
            WindowInsetsCompat.CONSUMED
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        val uris = mutableListOf<Uri>()
        when (intent.action) {
            Intent.ACTION_VIEW -> intent.data?.let(uris::add)
            Intent.ACTION_SEND -> getStreamUri(intent)?.let(uris::add)
            Intent.ACTION_SEND_MULTIPLE -> uris.addAll(getStreamUris(intent))
            else -> return
        }
        uris.addAll(intent.clipData?.uris().orEmpty())
        if (uris.isEmpty()) intent.data?.let(uris::add)
        val files = uris.distinct().filter { it.scheme == "content" || it.scheme == "file" }
        if (files.isEmpty()) {
            toast("Select a file to open in Mol*")
            return
        }
        importAndOpen(files, intent.type?.takeIf { files.size == 1 })
    }

    private fun ClipData.uris(): List<Uri> = (0 until itemCount).mapNotNull { getItemAt(it).uri }

    private fun getStreamUri(intent: Intent): Uri? = if (Build.VERSION.SDK_INT >= 33) {
        intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
    } else {
        @Suppress("DEPRECATION")
        intent.getParcelableExtra(Intent.EXTRA_STREAM)
    }

    private fun getStreamUris(intent: Intent): List<Uri> = if (Build.VERSION.SDK_INT >= 33) {
        intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
    } else {
        @Suppress("DEPRECATION")
        intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
    }

    /**
     * Native integration transports bytes, names, and MIME types only.
     * Mol* remains the sole authority for format detection, decompression, and multi-file pairing.
     */
    private fun importAndOpen(uris: List<Uri>, singleFileType: String?) {
        val batchId = UUID.randomUUID().toString()
        val batchDir = File(viewerFilesDir, batchId)
        Thread {
            runCatching {
                require(batchDir.mkdir()) { "Cannot create native file transport directory" }
                val files = JSONArray()
                uris.forEachIndexed { index, uri ->
                    // Metadata queries can be denied even when the stream is readable.
                    val name = NativeFileTransport.normalizeDisplayName(
                        name = runCatching { queryDisplayName(uri) }.getOrNull(),
                        index = index,
                        uriSegment = uri.lastPathSegment,
                    )
                    val type = NativeFileTransport.resolveMimeType(
                        providerType = runCatching { contentResolver.getType(uri) }.getOrNull(),
                        singleFileType = singleFileType,
                    )
                    val target = File(batchDir, index.toString())
                    contentResolver.openInputStream(uri).use { input ->
                        requireNotNull(input) { "Cannot open $uri" }
                        target.outputStream().use(input::copyTo)
                    }
                    val url = "${ViewerContract.ORIGIN}/native-files/$batchId/$index"
                    files.put(
                        JSONObject()
                            .put("url", url)
                            .put("name", name)
                            .put("type", type),
                    )
                }
                ViewerContract.openFiles(batchId, files)
            }.onSuccess { command ->
                runOnUiThread {
                    if (isDestroyed || isFinishing) {
                        batchDir.deleteRecursively()
                        return@runOnUiThread
                    }
                    val queued = !viewerReady
                    dispatch(command)
                    val count = uris.size
                    toast(
                        if (queued) "$count file(s) queued while viewer starts"
                        else "Opening $count file(s)",
                    )
                }
            }.onFailure { error ->
                batchDir.deleteRecursively()
                Log.e(TAG, "Failed to transport native files", error)
                runOnUiThread { toast(error.message ?: "Failed to open files") }
            }
        }.start()
    }

    // Activity lifecycle callbacks run on the main thread. Only the first instance
    // may remove directories left behind by an earlier process.
    private fun createTransportDirectory(): File {
        val root = File(cacheDir, "molstar-native-files")
        if (!transportInitialized) {
            if (root.exists() && !root.deleteRecursively()) {
                Log.w(TAG, "Could not fully clear stale native file transport data")
            }
            transportInitialized = true
        }
        val directory = File(root, UUID.randomUUID().toString())
        require(directory.mkdirs()) { "Cannot create native file transport directory" }
        return directory
    }

    private fun queryDisplayName(uri: Uri): String? {
        if (uri.scheme != "content") return null
        return contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (column < 0 || !cursor.moveToFirst()) null else cursor.getString(column)
            }
    }

    private fun cleanupImportBatch(batchId: String?) {
        val id = batchId?.takeIf(NativeFileTransport::isBatchId) ?: return
        File(viewerFilesDir, id).deleteRecursively()
    }

    private fun dispatch(command: JSONObject) {
        if (!viewerReady) {
            pendingCommands.addLast(command)
            return
        }
        val quoted = JSONObject.quote(command.toString())
        // NativeBridge handles the error event and cleans up the batch. Android's
        // evaluateJavascript cannot await the rejected promise returned to JS callers.
        webView.evaluateJavascript("window.MolApp.dispatch(JSON.parse($quoted)).catch(() => {});", null)
    }

    private fun flushPendingCommands() {
        while (viewerReady && pendingCommands.isNotEmpty()) {
            dispatch(pendingCommands.removeFirst())
        }
    }

    private fun reloadViewer() {
        recoveryDialog?.dismiss()
        recoveryDialog = null
        viewerReady = false
        viewerBootFailed = false
        lastViewerError = null
        webView.reload()
        toast("Reloading viewer")
    }

    private fun reportHostFailure(message: String) {
        viewerBootFailed = true
        lastViewerError = message
        Log.e(TAG, message)
        showRecoveryDialog(message)
    }

    private fun showRecoveryDialog(message: String) {
        if (isFinishing || isDestroyed) return
        recoveryDialog?.dismiss()
        recoveryDialog = AlertDialog.Builder(this)
            .setTitle("Viewer unavailable")
            .setMessage(message)
            .setPositiveButton("Reload") { _, _ -> reloadViewer() }
            .setNeutralButton("Diagnostics") { _, _ -> showDiagnostics() }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showDiagnostics() {
        val webViewVersion = WebViewCompat.getCurrentWebViewPackage(this)?.versionName ?: "unknown"
        val message = buildString {
            appendLine("ready=$viewerReady")
            appendLine("bootFailed=$viewerBootFailed")
            appendLine("pendingCommands=${pendingCommands.size}")
            appendLine("url=${webView.url ?: "none"}")
            appendLine("webView=$webViewVersion")
            appendLine("insets=$lastSystemInsets")
            appendLine("theme=$currentSystemTheme")
            append("lastError=${lastViewerError ?: "none"}")
        }
        AlertDialog.Builder(this)
            .setTitle("Viewer diagnostics")
            .setMessage(message)
            .setPositiveButton("OK", null)
            .show()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applySystemTheme(newConfig)
    }

    private fun applySystemTheme(configuration: Configuration) {
        currentSystemTheme = resolveSystemTheme(configuration)
        val background = hostBackgroundColor(currentSystemTheme)
        if (::rootView.isInitialized) rootView.setBackgroundColor(background)
        if (::webView.isInitialized) {
            webView.setBackgroundColor(background)
            val quotedTheme = JSONObject.quote(currentSystemTheme)
            webView.evaluateJavascript(
                "window.MolTheme && window.MolTheme.setTheme($quotedTheme);",
                null,
            )
        }
        updateSystemBarAppearance(currentSystemTheme)
    }

    private fun resolveSystemTheme(configuration: Configuration): String =
        if (configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES) {
            "dark"
        } else {
            "light"
        }

    private fun hostBackgroundColor(theme: String): Int =
        if (theme == "dark") Color.rgb(16, 20, 24) else Color.rgb(247, 247, 248)

    private fun updateSystemBarAppearance(theme: String) {
        val lightBars = theme == "light"
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = lightBars
            isAppearanceLightNavigationBars = lightBars
        }
    }

    // Mol* renders through WebGL on an animation frame loop, which keeps drawing
    // while the activity is in the background unless the WebView itself is paused.
    override fun onPause() {
        super.onPause()
        if (::webView.isInitialized) webView.onPause()
    }

    override fun onResume() {
        super.onResume()
        if (::webView.isInitialized) webView.onResume()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        webView.saveState(outState)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        webFileChooserCallback?.onReceiveValue(null)
        webFileChooserCallback = null
        recoveryDialog?.dismiss()
        recoveryDialog = null
        viewerFilesDir.deleteRecursively()
        webView.removeJavascriptInterface("MolAndroid")
        webView.destroy()
        super.onDestroy()
    }

    private fun toast(message: String) =
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    inner class NativeBridge {
        @JavascriptInterface
        fun getSystemTheme(): String = currentSystemTheme

        @JavascriptInterface
        fun postEvent(json: String) {
            runOnUiThread {
                runCatching { JSONObject(json) }
                    .onSuccess { event ->
                        val type = event.optString("type")
                        val payload = event.optJSONObject("payload")
                        when (type) {
                            "ready" -> {
                                viewerReady = true
                                viewerBootFailed = false
                                lastViewerError = null
                                recoveryDialog?.dismiss()
                                recoveryDialog = null
                                flushPendingCommands()
                            }
                            "command-completed" -> {
                                if (payload?.optString("type") == "open-files") {
                                    cleanupImportBatch(payload.optString("batchId"))
                                    toast("File loading completed")
                                }
                            }
                            "boot-error", "boot-timeout" -> {
                                val message = payload?.optString("message") ?: "Viewer startup failed"
                                viewerBootFailed = true
                                lastViewerError = message
                                showRecoveryDialog(message)
                            }
                            "error" -> {
                                cleanupImportBatch(payload?.optString("batchId"))
                                val message = payload?.optString("message") ?: "Viewer error"
                                lastViewerError = message
                                toast(message)
                            }
                        }
                        Log.d(TAG, "Viewer event: $event")
                    }
                    .onFailure { Log.e(TAG, "Invalid viewer event: $json", it) }
            }
        }
    }

    companion object {
        private var transportInitialized = false
        private const val TAG = "MolstarAndroid"
    }
}
