package com.custom.webview_plugin

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.pm.ActivityInfo
import android.app.DownloadManager
import android.content.ContentValues
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.provider.MediaStore
import android.util.Base64
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.JsResult
import android.webkit.MimeTypeMap
import android.webkit.PermissionRequest
import android.webkit.SslErrorHandler
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import io.flutter.plugin.common.StandardMessageCodec
import io.flutter.plugin.platform.PlatformView
import io.flutter.plugin.platform.PlatformViewFactory
import java.io.File
import java.io.FileOutputStream
import java.net.URLDecoder


class CustomWebViewFactory(
    private val messenger: BinaryMessenger,
    private val activity: Activity?,
    private val plugin: CustomWebViewPlugin
) : PlatformViewFactory(StandardMessageCodec.INSTANCE) {

    override fun create(context: Context, viewId: Int, args: Any?): PlatformView {
        return WebViewMoFlutter(context, viewId, args, messenger, activity, plugin)
    }
}

class WebViewMoFlutter(
    context: Context,
    viewId: Int,
    args: Any?,
    messenger: BinaryMessenger,
    private val activity: Activity?,
    private val plugin: CustomWebViewPlugin
) : PlatformView, MethodChannel.MethodCallHandler, WebViewControllerDelegate {

    private val webViewManager: WebViewManager = WebViewManager(context, activity, plugin)
    private val webView: WebView = webViewManager.getOrCreateWebView()
    private val methodChannel: MethodChannel = MethodChannel(messenger, "custom_webview_flutter_$viewId")

    init {
        methodChannel.setMethodCallHandler(this)
        webViewManager.delegate = this

        if (args is Map<*, *>) {
            val initialUrl = args["initialUrl"] as? String
            val headers = args["headers"] as? Map<String, String>
            val jsChannels = (args["javaScriptChannelNames"] as? List<*>)?.filterIsInstance<String>() ?: emptyList()
            val zoomEnabled = args["zoomEnabled"] as? Boolean ?: true
            val multipleWindows = args["enableMultipleWindows"] as? Boolean ?: true
            val disableCache = args["disableCache"] as? Boolean ?: false
            webViewManager.cleanTeardown = args["cleanTeardown"] as? Boolean ?: false

            webViewManager.enableZoom(zoomEnabled)
            webViewManager.enableMultipleWindows(multipleWindows)
            if (initialUrl != null) {
                webViewManager.loadURL(initialUrl, jsChannels, headers, disableCache)
            }
        }
    }

    override fun getView(): WebView = webView

    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        when (call.method) {
            "loadUrl" -> handleLoadUrl(call, result)
            "loadHtmlData" -> handleLoadHtmlData(call, result)
            "runJavaScript" -> handleRunJavaScript(call, result)
            "reloadUrl" -> { webViewManager.webView?.reload(); result.success(null) }
            "resetCache" -> { webViewManager.resetWebViewCache(); result.success(null) }
            "addJavascriptChannel" -> handleAddJavascriptChannel(call, result)
            "removeJavascriptChannel" -> {
                val channelName = call.argument<String>("channelName")
                if (channelName != null) {
                    webViewManager.webView?.removeJavascriptInterface(channelName)
                }
                result.success(null)
            }
            "getCurrentUrl" -> result.success(webViewManager.webView?.url)
            "canGoBack" -> result.success(webViewManager.webView?.canGoBack() ?: false)
            "goBack" -> { webViewManager.webView?.goBack(); result.success(null) }
            "setCustomUserAgent" -> {
                val userAgent = call.argument<String>("userAgent")
                webViewManager.webView?.settings?.userAgentString = userAgent
                result.success(null)
            }
            "enableMultipleWindows" -> {
                val enabled = call.argument<Boolean>("enabled") ?: false
                webViewManager.enableMultipleWindows(enabled)
                result.success(null)
            }
            "setUserInteractionEnabled" -> {
                val enabled = call.argument<Boolean>("enabled") ?: true
                webViewManager.webView?.isClickable = enabled
                webViewManager.webView?.isEnabled = enabled
                result.success(null)
            }
            "setBackgroundColor" -> {
                val color = call.argument<Int>("color")
                if (color != null) {
                    activity?.runOnUiThread {
                        webViewManager.webView?.setBackgroundColor(color)
                    }
                }
                result.success(null)
            }
            else -> result.notImplemented()
        }
    }

    private fun handleLoadUrl(call: MethodCall, result: MethodChannel.Result) {
        val urlString = call.argument<String>("initialUrl")
        if (urlString != null) {
            val jsChannels = call.argument<List<String>>("javaScriptChannelNames") ?: emptyList()
            val zoomEnabled = call.argument<Boolean>("zoomEnabled")
            val enableMultipleWindows = call.argument<Boolean>("enableMultipleWindows")
            val headers = call.argument<Map<String, String>>("headers")
            val disableCache = call.argument<Boolean>("disableCache") ?: false
            webViewManager.loadURL(urlString, jsChannels, headers, disableCache)
            webViewManager.enableZoom(zoomEnabled ?: false)
            webViewManager.enableMultipleWindows(enableMultipleWindows ?: false)
            result.success(null)
        } else {
            result.error("INVALID_ARGUMENT", "URL is required", null)
        }
    }

    private fun handleLoadHtmlData(call: MethodCall, result: MethodChannel.Result) {
        val htmlContent = call.argument<String>("htmlString") ?: run {
            result.error("INVALID_ARGUMENT", "HTML content is required", null)
            return
        }
        val jsChannels = call.argument<List<String>>("javaScriptChannelNames") ?: emptyList()
        val baseURL = call.argument<String>("baseURL")
        val allowMixedContent = call.argument<Boolean>("allowMixedContent") ?: false

        if (allowMixedContent && Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            webViewManager.webView?.settings?.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        }
        webViewManager.loadHtmlContent(htmlContent, jsChannels, baseURL)
        result.success(null)
    }

    private fun handleRunJavaScript(call: MethodCall, result: MethodChannel.Result) {
        val script = call.argument<String>("script")
        if (script != null) {
            webViewManager.evaluateJavaScript(script) { response, error ->
                if (error != null) {
                    result.error("JAVASCRIPT_ERROR", error.localizedMessage, null)
                } else {
                    result.success(response)
                }
            }
        } else {
            result.error("INVALID_ARGUMENT", "JavaScript code is required", null)
        }
    }

    private fun handleAddJavascriptChannel(call: MethodCall, result: MethodChannel.Result) {
        val channelName = call.argument<String>("channelName")
        if (channelName != null) {
            webViewManager.addJavascriptChannel(channelName)
            result.success(null)
        } else {
            result.error("INVALID_ARGUMENT", "Channel name is required", null)
        }
    }

    override fun dispose() {
        WebViewLog.d { "dispose" }
        methodChannel.setMethodCallHandler(null)
        webViewManager.destroyWebView()
    }

    override fun pageDidLoad() {
        methodChannel.invokeMethod("pageLoaded", null)
    }

    override fun onMessageReceived(message: String) {
        methodChannel.invokeMethod("onMessageReceived", message)
    }

    override fun onJavascriptChannelMessageReceived(channelName: String, message: String) {
        methodChannel.invokeMethod(
            "onJavascriptChannelMessageReceived",
            mapOf("channelName" to channelName, "message" to message)
        )
    }

    /**
     * Notifies Dart of a navigation and allows it immediately.
     *
     * `shouldOverrideUrlLoading` has to answer synchronously and Dart is asynchronous, so this
     * previously cancelled *every* http/https navigation, asked Dart, and then re-issued the URL
     * with a bare `loadUrl()`. Three things were wrong with that:
     *
     *  - the in-flight main-frame response was discarded and refetched from scratch, so a page
     *    with one redirect paid two full loads;
     *  - every hop cost a platform-channel round trip, queued behind whatever the Dart UI thread
     *    was doing, to obtain a verdict every known consumer answers with a constant;
     *  - the re-issue lost request context — extra headers were dropped, and a 307/308 redirect
     *    was replayed as a GET.
     *
     * It also produced a spurious `onPageFinished` for the aborted load, which host code reads as
     * "page ready" and acts on.
     *
     * Allowing by default keeps the original request and its context intact. A Dart veto still
     * works, but it is now applied *late* — after this reply arrives — via `stopLoading()`, so a
     * vetoed URL is briefly requested before it is cancelled. Handlers must therefore return
     * their verdict synchronously; anything awaited first is time the WebView spends loading a
     * page that is about to be thrown away. Non-web schemes and PDFs never reach Dart at all
     * (they are intercepted above), but plain https URLs a consumer wants opened externally do,
     * and awaiting the external launch before returning false was long enough to render them.
     */
    override fun onNavigationRequest(url: String): Boolean {
        activity?.runOnUiThread {
            methodChannel.invokeMethod("onNavigationRequest", mapOf("url" to url), object : MethodChannel.Result {
                override fun success(result: Any?) {
                    // Only a definite `false` vetoes. A null reply — no handler registered on the
                    // Dart side — must not cancel the page.
                    if (result as? Boolean == false) {
                        webViewManager.webView?.stopLoading()
                    }
                }
                override fun error(errorCode: String, errorMessage: String?, errorDetails: Any?) {}
                override fun notImplemented() {}
            })
        }
        return true
    }

    override fun onAppDeepLink(url: String) {
        methodChannel.invokeMethod("onAppDeepLink", mapOf("url" to url))
    }

    override fun onPageStarted(url: String) {
        methodChannel.invokeMethod("onPageStarted", mapOf("url" to url))
    }

    override fun onPageFinished(url: String) {
        methodChannel.invokeMethod("onPageFinished", mapOf("url" to url))
    }

    override fun onProgress(progress: Int) {
        methodChannel.invokeMethod("onProgress", mapOf("progress" to progress))
    }

    override fun onReceivedError(message: String) {
        methodChannel.invokeMethod("onReceivedError", mapOf("message" to message))
    }

    override fun onJsAlert(url: String?, message: String?) {
        methodChannel.invokeMethod("onJsAlert", mapOf("url" to url, "message" to message))
    }
}

val FILECHOOSER_RESULTCODE = 1

class WebViewManager(
    private val context: Context,
    private val activity: Activity?,
    private val plugin: CustomWebViewPlugin
) {

    /**
     * Opt-in (creation param `cleanTeardown`, default false): release the WebView's references
     * before destroy() — stop loading, drop JS interfaces, clients and the download listener,
     * detach it from its parent — so the page, its renderer resources and the objects the
     * bridges point at can be freed as soon as the screen closes. Off by default until the
     * memory gain is measured (R9: memory still held after Back).
     */
    var cleanTeardown: Boolean = false

    var delegate: WebViewControllerDelegate? = null
    var webView: WebView? = null
    private val configuredJavaScriptChannels: MutableSet<String> = mutableSetOf()
    private var isWebViewPaused: Boolean = false

    // Off-main-thread work for downloads (data: URI decode + file write).
    private val ioExecutor: java.util.concurrent.Executor = WebViewIo.executor

    // Fullscreen HTML5 <video> support (e.g. Learning Hub videos). Without these,
    // WebView has no native view to expand into when a page's video player requests
    // fullscreen, so the fullscreen button silently does nothing.
    private var fullscreenView: View? = null
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null
    private var fullscreenContainer: FrameLayout? = null
    private var originalSystemUiVisibility: Int = 0

    // Always anchor to the CURRENT Activity window. The live `context` from Flutter's create()
    // is the Activity in hybrid composition; unwrap it, then fall back to the plugin's
    // currently-attached Activity. Never reuse a frozen Activity reference — that is the cause
    // of the ColorOS/OxygenOS native <select> dropdown `dismissDialog failed` crash, where the
    // picker AlertDialog stays bound to a stale/recreated window.
    private fun currentActivityContext(): Context {
        var c: Context? = context
        while (c is ContextWrapper) {
            if (c is Activity) return c
            c = c.baseContext
        }
        return plugin.activeActivity ?: context
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun getOrCreateWebView(): WebView {
        if (webView == null) {
            configuredJavaScriptChannels.clear()
            val webViewContext = currentActivityContext()
            // TODO(coloros-select-crash): remove after on-device verification on Oppo/Vivo/OnePlus.
            WebViewLog.d {
                "WebView ctx=${webViewContext.javaClass.simpleName} " +
                    "isActivity=${webViewContext is Activity} " +
                    "activityHash=${(webViewContext as? Activity)?.hashCode()} " +
                    "pluginActivityHash=${plugin.activeActivity?.hashCode()}"
            }
            webView = WebView(webViewContext).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.cacheMode = WebSettings.LOAD_DEFAULT
                settings.javaScriptCanOpenWindowsAutomatically = true
                webChromeClient = createWebChromeClient()
                webViewClient = createWebViewClient()
            }
            // Bridge used by downloadBlobUrl() to hand blob contents back to native code.
            // Must be registered at creation time so it is injected before any page loads.
            webView!!.addJavascriptInterface(BlobDownloadInterface(), "CustomBlobDownloader")
            webView!!.setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
                // DownloadManager only accepts http/https — anything else (data:, blob:)
                // throws IllegalArgumentException and crashes the app if unguarded.
                try {
                    when {
                        // Decoding a data: URI and writing it out is file I/O; this listener
                        // runs on the main thread, so a large payload would jank or ANR.
                        url.startsWith("data:") -> ioExecutor.execute {
                            try {
                                saveDataUri(url, mimeType)
                            } catch (e: Exception) {
                                WebViewLog.e("data: URI download failed", e)
                            }
                        }
                        url.startsWith("blob:") -> downloadBlobUrl(url)
                        URLUtil.isHttpUrl(url) || URLUtil.isHttpsUrl(url) ->
                            enqueueDownload(url, userAgent, contentDisposition, mimeType)
                        else ->
                            WebViewLog.w("Unsupported download scheme: ${WebViewLog.url(url)}")
                    }
                } catch (e: Exception) {
                    WebViewLog.e("Download failed for ${WebViewLog.url(url)}", e)
                }
            }
        }
        return webView!!
    }

    private fun createWebChromeClient(): WebChromeClient {
        return object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                super.onProgressChanged(view, newProgress)
                delegate?.onProgress(newProgress)
            }

            override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean {
                // Page console output is for debugging only; pages can log tokens and PII.
                WebViewLog.d {
                    "WebViewConsole: ${consoleMessage.message()} at " +
                        "${consoleMessage.sourceId()}:${consoleMessage.lineNumber()}"
                }
                return true
            }

            override fun onJsAlert(
                view: WebView?,
                url: String?,
                message: String?,
                result: JsResult?
            ): Boolean {
                delegate?.onJsAlert(url, message)
                return true
            }

            override fun onPermissionRequest(request: PermissionRequest?) {
                request?.grant(request.resources)
            }

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>,
                fileChooserParams: WebChromeClient.FileChooserParams
            ): Boolean {
                handleFileChooser(filePathCallback, fileChooserParams)
                return true
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                return showPopupWebView(resultMsg)
            }

            override fun onShowCustomView(view: View?, callback: WebChromeClient.CustomViewCallback?) {
                showFullscreenView(view, callback)
            }

            override fun onHideCustomView() {
                hideFullscreenView()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun showFullscreenView(view: View?, callback: WebChromeClient.CustomViewCallback?) {
        if (view == null) return
        // A custom view is already showing (e.g. a stray second request) — reject the
        // new one instead of leaking the old one.
        if (fullscreenView != null) {
            callback?.onCustomViewHidden()
            return
        }
        val decorView = activity?.window?.decorView as? FrameLayout ?: return

        fullscreenView = view
        fullscreenCallback = callback
        originalSystemUiVisibility = decorView.systemUiVisibility

        fullscreenContainer = FrameLayout(currentActivityContext()).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(android.graphics.Color.BLACK)
            addView(
                view,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
        }
        decorView.addView(
            fullscreenContainer,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        )

        decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            )
        webView?.visibility = View.GONE

        // Let the fullscreen video follow the device's physical rotation even
        // though the app is portrait-locked everywhere else.
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }

    @Suppress("DEPRECATION")
    private fun hideFullscreenView() {
        val decorView = activity?.window?.decorView as? FrameLayout
        fullscreenContainer?.let { decorView?.removeView(it) }
        fullscreenContainer = null
        fullscreenView = null

        decorView?.systemUiVisibility = originalSystemUiVisibility
        webView?.visibility = View.VISIBLE
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT

        fullscreenCallback?.onCustomViewHidden()
        fullscreenCallback = null
    }

    private fun handleFileChooser(
        filePathCallback: ValueCallback<Array<Uri>>,
        fileChooserParams: WebChromeClient.FileChooserParams
    ) {
        val acceptTypes = arrayOf("application/pdf", "image/*", "video/*", "*/*")
        val mimeTypes = fileChooserParams.acceptTypes?.joinToString(",") ?: ""
        if (acceptTypes.contains(mimeTypes) && !mimeTypes.contains("text/vcard")) {
            plugin.fileChooserCallback = filePathCallback
            plugin.launchFileChooser()
        }
    }

    private fun showPopupWebView(resultMsg: Message?): Boolean {
        val popupWebView = WebView(currentActivityContext()).apply {
            settings.javaScriptEnabled = true
            settings.javaScriptCanOpenWindowsAutomatically = true
            settings.setSupportMultipleWindows(true)
        }
        popupWebView.webViewClient = createPopupWebViewClient()
        popupWebView.webChromeClient = createPopupWebChromeClient(popupWebView)
        val dialog = AlertDialog.Builder(currentActivityContext()).apply {
            setView(popupWebView)
            setOnDismissListener { popupWebView.destroy() }
        }.setPositiveButton("Close") { dialogInterface, _ ->
            (popupWebView.parent as ViewGroup).removeView(popupWebView)
            dialogInterface.dismiss()
        }.create()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dialog.show()
        val transport = resultMsg!!.obj as WebView.WebViewTransport
        transport.webView = popupWebView
        resultMsg.sendToTarget()
        return true
    }

    private fun createPopupWebViewClient(): WebViewClient {
        return object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val url = request?.url.toString()
                val scheme = request?.url?.scheme?.lowercase() ?: ""
                if (scheme !in setOf("http", "https", "file", "data", "javascript", "about", "chrome")) {
                    return handleCustomScheme(url, scheme)
                }
                if (isPdfUrl(url) || url.contains("download")) {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    return true
                }
                return false
            }
        }
    }

    private fun createPopupWebChromeClient(popupWebView: WebView): WebChromeClient {
        return object : WebChromeClient() {
            override fun onCloseWindow(window: WebView) {
                popupWebView.destroy()
            }

            override fun onJsAlert(
                view: WebView?,
                url: String?,
                message: String?,
                result: JsResult?
            ): Boolean {
                delegate?.onJsAlert(url, message)
                return true
            }

            override fun onPermissionRequest(request: PermissionRequest?) {
                request?.grant(request.resources)
            }

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>,
                fileChooserParams: WebChromeClient.FileChooserParams
            ): Boolean {
                handleFileChooser(filePathCallback, fileChooserParams)
                return true
            }
        }
    }

    private fun createWebViewClient(): WebViewClient {
        return object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                super.onPageStarted(view, url, favicon)
                delegate?.onPageStarted(url ?: "")
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                delegate?.onPageFinished(url ?: "")
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val url = request?.url.toString()
                val scheme = request?.url?.scheme?.lowercase() ?: ""
                WebViewLog.d { "shouldOverrideUrlLoading === ${WebViewLog.url(url)}" }

                // Handle all non-web schemes natively BEFORE the Dart round-trip.
                // Covers upi:, intent:, tel:, mailto:, sms:, market:, whatsapp:, etc.
                if (scheme !in setOf("http", "https", "file", "data", "javascript", "about", "chrome")) {
                    return handleCustomScheme(url, scheme)
                }

                // PDF downloads — open externally
                if (isPdfUrl(url)) {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    return true
                }

                // For http/https: let Dart decide via onNavigationRequest
                if (delegate?.onNavigationRequest(url) == false) {
                    return true
                }

                return false
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame != true) return
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    WebViewLog.w(
                        "Page load error ${error?.errorCode} ${error?.description} " +
                            "for ${WebViewLog.url(request.url?.toString())}"
                    )
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    error?.let { delegate?.onReceivedError(it.description.toString()) }
                } else {
                    delegate?.onReceivedError("error")
                }
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: WebResourceResponse?
            ) {
                super.onReceivedHttpError(view, request, errorResponse)
                // Log only: main-frame HTTP errors (4xx/5xx) are a common cause of blank pages.
                if (request?.isForMainFrame == true) {
                    WebViewLog.w(
                        "HTTP ${errorResponse?.statusCode} for ${WebViewLog.url(request.url?.toString())}"
                    )
                }
            }

            override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) {
                // Never proceed on an SSL error — doing so bypasses certificate
                // validation and exposes the WebView to man-in-the-middle attacks
                // (Google Play "Unsafe Implementation of WebView SSL Error Handler").
                // Cancel the load and surface the failure to Dart.
                handler?.cancel()
                WebViewLog.w("SSL error ${error?.primaryError} for ${WebViewLog.url(error?.url)}")
                delegate?.onReceivedError("SSL certificate error: ${error?.primaryError}")
            }
        }
    }

    private fun enqueueDownload(
        url: String,
        userAgent: String,
        contentDisposition: String,
        mimeType: String
    ) {
        val request = DownloadManager.Request(Uri.parse(url))
        request.setMimeType(mimeType)
        request.addRequestHeader("User-Agent", userAgent)
        request.setTitle(URLUtil.guessFileName(url, contentDisposition, mimeType))
        request.setDescription("Downloading file...")
        request.setNotificationVisibility(
            DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
        )
        request.setDestinationInExternalPublicDir(
            Environment.DIRECTORY_DOWNLOADS,
            URLUtil.guessFileName(url, contentDisposition, mimeType)
        )
        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        dm.enqueue(request)
    }

    /**
     * Saves a `data:` URI (e.g. `data:image/png;base64,...`) to the public Downloads
     * folder. DownloadManager cannot handle these, so we decode and write them ourselves.
     */
    private fun saveDataUri(dataUri: String, fallbackMimeType: String) {
        val commaIndex = dataUri.indexOf(',')
        if (commaIndex < 0) {
            WebViewLog.w("Malformed data URI, no payload found")
            return
        }
        val header = dataUri.substring(0, commaIndex) // data:[<mediatype>][;base64]
        val payload = dataUri.substring(commaIndex + 1)

        val mimeType = header.removePrefix("data:")
            .substringBefore(';')
            .ifBlank { fallbackMimeType.ifBlank { "application/octet-stream" } }

        val bytes = if (header.contains(";base64")) {
            Base64.decode(payload, Base64.DEFAULT)
        } else {
            URLDecoder.decode(payload, "UTF-8").toByteArray()
        }

        saveBytesToDownloads(bytes, buildDownloadFileName(mimeType), mimeType)
    }

    /**
     * `blob:` URLs are only resolvable inside the page's JS context, so fetch the blob
     * via injected JavaScript and pipe its base64 contents back through the
     * CustomBlobDownloader JavascriptInterface.
     */
    private fun downloadBlobUrl(blobUrl: String) {
        val script = """
            (function() {
                fetch('$blobUrl')
                    .then(function(response) { return response.blob(); })
                    .then(function(blob) {
                        var reader = new FileReader();
                        reader.onloadend = function() {
                            CustomBlobDownloader.onBlobData(
                                reader.result.split(',')[1], blob.type || '');
                        };
                        reader.readAsDataURL(blob);
                    })
                    .catch(function(e) {
                        console.error('Blob download failed: ' + e);
                    });
            })();
        """.trimIndent()
        webView?.evaluateJavascript(script, null)
    }

    inner class BlobDownloadInterface {
        // Invoked on a WebView JNI background thread, so file I/O is safe here.
        @JavascriptInterface
        fun onBlobData(base64Data: String, mimeType: String) {
            try {
                val bytes = Base64.decode(base64Data, Base64.DEFAULT)
                val mime = mimeType.ifBlank { "application/octet-stream" }
                saveBytesToDownloads(bytes, buildDownloadFileName(mime), mime)
            } catch (e: Exception) {
                WebViewLog.e("Blob download failed", e)
            }
        }
    }

    private fun buildDownloadFileName(mimeType: String): String {
        val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType) ?: "bin"
        return "download_${System.currentTimeMillis()}.$extension"
    }

    private fun saveBytesToDownloads(bytes: ByteArray, fileName: String, mimeType: String) {
        // Runs on a background thread and can finish after the screen's Activity is gone, so use
        // the application context, never the Activity the WebView was created with.
        val appContext = context.applicationContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = appContext.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            if (uri == null) {
                WebViewLog.e("Failed to create MediaStore entry for $fileName")
                return
            }
            resolver.openOutputStream(uri)?.use { it.write(bytes) }
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } else {
            val downloadsDir =
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (!downloadsDir.exists()) downloadsDir.mkdirs()
            FileOutputStream(File(downloadsDir, fileName)).use { it.write(bytes) }
        }
        WebViewLog.d { "Saved download $fileName ($mimeType, ${bytes.size} bytes)" }
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(appContext, "Downloaded $fileName", Toast.LENGTH_SHORT).show()
        }
    }

    fun loadHtmlContent(htmlContent: String, javaScriptChannelNames: List<String>, baseURL: String? = null) {
        webView = getOrCreateWebView()
        if (htmlContent.isEmpty()) return

        javaScriptChannelNames.forEach { addJavascriptChannel(it) }

        if (baseURL != null) {
            webView?.loadDataWithBaseURL(baseURL, htmlContent, "text/html", "UTF-8", null)
        } else {
            webView?.loadDataWithBaseURL(null, htmlContent, "text/html", "UTF-8", null)
        }

        if (isWebViewPaused) {
            resumeWebView()
        }
    }

    fun loadURL(
        urlString: String,
        javaScriptChannelNames: List<String>,
        headers: Map<String, String>? = null,
        disableCache: Boolean = false
    ) {
        WebViewLog.d { "loadURL : ${WebViewLog.url(urlString)} disableCache=$disableCache" }
        applyCacheMode(disableCache)
        if (urlString.isNotEmpty()) {
            javaScriptChannelNames.forEach { addJavascriptChannel(it) }
            if (headers != null && headers.isNotEmpty()) {
                webView?.loadUrl(urlString, headers)
            } else {
                webView?.loadUrl(urlString)
            }
        }
        if (isWebViewPaused) resumeWebView()
    }

    /**
     * Controls the WebView HTTP cache strategy for the current page.
     *
     * [disableCache] = true sets [WebSettings.LOAD_NO_CACHE], so the page is always
     * fetched from the network and never served from a stale cached copy. Used for
     * pages whose content updates server-side (e.g. Refer & Earn) where cached data
     * must not be shown. Defaults back to [WebSettings.LOAD_DEFAULT] otherwise so other
     * webviews keep their normal caching behaviour.
     */
    fun applyCacheMode(disableCache: Boolean) {
        webView?.settings?.cacheMode =
            if (disableCache) WebSettings.LOAD_NO_CACHE else WebSettings.LOAD_DEFAULT
    }

    fun enableZoom(isZoomEnable: Boolean) {
        webView?.settings?.setSupportZoom(isZoomEnable)
        webView?.settings?.builtInZoomControls = isZoomEnable
        webView?.settings?.displayZoomControls = false
    }

    fun enableMultipleWindows(isMultipleWindowsEnable: Boolean) {
        webView?.settings?.setSupportMultipleWindows(isMultipleWindowsEnable)
    }

    fun evaluateJavaScript(script: String, completionHandler: (Any?, Throwable?) -> Unit) {
        if (isWebViewPaused) resumeWebView()
        webView?.evaluateJavascript(script) { result ->
            completionHandler(result, null)
        }
    }

    fun resetWebViewCache() {
        webView?.clearCache(true)
    }

    fun addJavascriptChannel(name: String): Boolean {
        if (configuredJavaScriptChannels.contains(name)) return false
        WebViewLog.d { "addJavascriptChannel === $name" }
        webView?.addJavascriptInterface(object : Any() {
            @JavascriptInterface
            fun postMessage(message: String) {
                Handler(Looper.getMainLooper()).post {
                    delegate?.onJavascriptChannelMessageReceived(name, message)
                }
            }
        }, name)
        configuredJavaScriptChannels.add(name)
        return true
    }

    private fun isPdfUrl(url: String) = url.lowercase().let {
        it.endsWith(".pdf") || it.contains(".pdf?") || it.contains("SH=")
    }

    /**
     * Whether [uri] would be resolved by this app's own Activity if handed to the OS.
     *
     * A page inside this WebView can link back to the host app itself — its own custom
     * scheme, or a onelink/page.link host declared on the same `<intent-filter>` as the
     * launcher activity. Firing that as an external `ACTION_VIEW` + `FLAG_ACTIVITY_NEW_TASK`
     * intent (the path below) hands our own deeplink to the OS, which re-delivers it to our
     * task and reads to the user as the app relaunching. Catching that case here lets the
     * caller route the URL to Dart's in-app navigator instead.
     *
     * `intent:` URIs are deliberately excluded — those are explicit cross-app handoffs (e.g.
     * payment SDKs) and never resolve to this app.
     *
     * Unlike the `resolveActivity()`-based approach this deliberately avoids, this is safe on
     * API 30+ without a `<queries>` declaration: package-visibility filtering never hides an
     * app from itself, so resolving against our own package name is unaffected.
     *
     * Uses `queryIntentActivities()` rather than `resolveActivity()`: this app registers the
     * same scheme/host on `MainActivity` AND several `<activity-alias>` entries (seasonal
     * launcher icons), so more than one of our OWN components matches. `resolveActivity()`
     * can't pick a single "best" match among equally-specific candidates and returns the
     * disambiguation `ResolverActivity` instead — which isn't our package, so a naive
     * single-result check wrongly falls through to the external-intent path below and shows
     * an "Open with" chooser. Checking that every matching component belongs to our own
     * package (regardless of how many) avoids that false negative.
     */
    private fun isUriForThisApp(uri: Uri): Boolean {
        return try {
            val matches = context.packageManager.queryIntentActivities(
                Intent(Intent.ACTION_VIEW, uri),
                PackageManager.MATCH_DEFAULT_ONLY
            )
            matches.isNotEmpty() && matches.all { it.activityInfo?.packageName == context.packageName }
        } catch (e: Exception) {
            false
        }
    }

    private fun handleCustomScheme(url: String, scheme: String): Boolean {
        if (scheme != "intent" && isUriForThisApp(Uri.parse(url))) {
            WebViewLog.d { "Own-app deeplink intercepted, routing to Dart: ${WebViewLog.url(url)}" }
            delegate?.onAppDeepLink(url)
            return true
        }
        return try {
            val intent = if (scheme == "intent") {
                Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
            } else {
                Intent(Intent.ACTION_VIEW, Uri.parse(url))
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

            // Use try/catch instead of resolveActivity(): on Android 11+ (API 30+),
            // resolveActivity() returns null for apps not declared in <queries> even
            // when installed, causing silent no-ops for whatsapp:// and similar schemes.
            try {
                context.startActivity(intent)
            } catch (e: ActivityNotFoundException) {
                if (scheme == "intent") {
                    val fallbackUrl = intent.getStringExtra("browser_fallback_url")
                    if (!fallbackUrl.isNullOrEmpty()) {
                        webView?.loadUrl(fallbackUrl)
                    } else {
                        WebViewLog.w("No app for intent and no fallback: ${WebViewLog.url(url)}")
                    }
                } else {
                    WebViewLog.w("No app found for scheme '$scheme': ${WebViewLog.url(url)}")
                }
            }
            true
        } catch (e: Exception) {
            WebViewLog.e("Failed to handle scheme '$scheme': ${WebViewLog.url(url)}", e)
            true
        }
    }

    fun destroyWebView() {
        isWebViewPaused = true
        WebViewLog.d { "destroyWebView" }
        if (fullscreenView != null) hideFullscreenView()
        if (cleanTeardown) releaseWebViewReferences()
        webView?.destroy()
        webView = null
    }

    private fun releaseWebViewReferences() {
        val wv = webView ?: return
        // Cut every path back to the closed screen first: stopLoading() can fire a final
        // onPageFinished / onReceivedError, which must not reach Dart for a disposed view.
        delegate = null
        try {
            wv.webChromeClient = null
            wv.webViewClient = WebViewClient()
            wv.stopLoading()
            wv.setDownloadListener(null)
            (configuredJavaScriptChannels + "CustomBlobDownloader").forEach {
                wv.removeJavascriptInterface(it)
            }
            configuredJavaScriptChannels.clear()
            (wv.parent as? ViewGroup)?.removeView(wv)
            wv.removeAllViews()
        } catch (e: Exception) {
            WebViewLog.e("Releasing WebView references failed", e)
        }
    }

    fun resumeWebView() {
        isWebViewPaused = false
        webView?.onResume()
        webView?.resumeTimers()
    }
}

interface WebViewControllerDelegate {
    fun pageDidLoad()
    fun onMessageReceived(message: String)
    fun onJavascriptChannelMessageReceived(channelName: String, message: String)
    fun onNavigationRequest(url: String): Boolean
    fun onAppDeepLink(url: String)
    fun onPageStarted(url: String)
    fun onPageFinished(url: String)
    fun onProgress(progress: Int)
    fun onReceivedError(message: String)
    fun onJsAlert(url: String?, message: String?)
}
