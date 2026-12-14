package com.nuvio.app.features.livetv

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/**
 * BUJUU Live TV web player: opens a DaddyLive channel page full screen with every ad-blocking
 * layer from bujuu-app (blocked hosts, popup/new-window blocking, off-site redirect blocking and
 * the player-frame script). When a page fails to load, the next address in the list is tried;
 * if all fail it says "Not available right now".
 */
class BujuuWebPlayerActivity : Activity() {
    private lateinit var root: FrameLayout
    private lateinit var webView: WebView
    private lateinit var spinner: ProgressBar
    private lateinit var message: TextView
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private var urls: List<String> = emptyList()
    private var index = 0
    private var allowedHosts: Set<String> = emptySet()
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var adBlocker: BujuuAdBlocker
    private var frameScript: String = ""

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemBars()

        urls = intent.getStringArrayListExtra(EXTRA_URLS).orEmpty()
        allowedHosts = urls.mapNotNull { Uri.parse(it).host?.lowercase() }.toSet()
        adBlocker = BujuuAdBlocker.get(this)
        frameScript = runCatching { assets.open("bujuu-frame.js").bufferedReader().readText() }.getOrDefault("")

        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        webView = WebView(this).apply {
            setBackgroundColor(Color.BLACK)
            isFocusable = true
            isFocusableInTouchMode = true
        }
        spinner = ProgressBar(this).apply { isIndeterminate = true }
        message = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 16f
            text = "Not available right now"
            visibility = View.GONE
        }
        root.addView(webView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(spinner, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        root.addView(message, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        setContentView(root)

        with(webView.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(true)
            loadWithOverviewMode = true
            useWideViewPort = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        }
        if (frameScript.isNotEmpty() && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            runCatching { WebViewCompat.addDocumentStartJavaScript(webView, frameScript, setOf("*")) }
        }
        webView.webViewClient = PlayerClient()
        webView.webChromeClient = PlayerChromeClient()
        loadCurrent()
    }

    private fun loadCurrent() {
        val url = urls.getOrNull(index)
        if (url == null) {
            spinner.visibility = View.GONE
            message.visibility = View.VISIBLE
            handler.postDelayed({ if (!isFinishing) finish() }, 2_500)
            return
        }
        spinner.visibility = View.VISIBLE
        message.visibility = View.GONE
        val host = Uri.parse(url).host.orEmpty()
        webView.loadUrl(url, mapOf("Referer" to "https://$host/"))
    }

    private fun tryNext() {
        index += 1
        handler.post { loadCurrent() }
    }

    private inner class PlayerClient : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
            if (adBlocker.shouldBlock(request.url)) BujuuAdBlocker.emptyResponse() else null

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val scheme = request.url.scheme?.lowercase()
            if (scheme != "http" && scheme != "https") return true // intent://, market:// etc.
            if (adBlocker.shouldBlock(request.url)) return true
            // The channel page may not send the whole app somewhere else (ad redirects).
            if (request.isForMainFrame) {
                val host = request.url.host?.lowercase() ?: return true
                return allowedHosts.none { host == it || host.endsWith(".$it") }
            }
            return false
        }

        override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
            if (frameScript.isNotEmpty() && !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                view.evaluateJavascript(frameScript, null)
            }
        }

        override fun onPageFinished(view: WebView, url: String?) {
            handler.postDelayed({ spinner.visibility = View.GONE }, 1_200)
            view.requestFocus()
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame) tryNext()
        }

        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
            if (request.isForMainFrame && errorResponse.statusCode >= 400) tryNext()
        }
    }

    private inner class PlayerChromeClient : WebChromeClient() {
        // Popups and new windows are never opened.
        override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: android.os.Message?): Boolean = false

        override fun onShowCustomView(view: View, callback: CustomViewCallback) {
            customView?.let { onHideCustomView() }
            customView = view
            customViewCallback = callback
            root.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            hideSystemBars()
        }

        override fun onHideCustomView() {
            customView?.let { root.removeView(it) }
            customView = null
            customViewCallback?.onCustomViewHidden()
            customViewCallback = null
        }
    }

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    /** TV remote: OK / play-pause toggles the video, left/right seek, back leaves. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            val command = when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> "{bujuu:'cmd',action:'toggle'}"
                KeyEvent.KEYCODE_MEDIA_PLAY -> "{bujuu:'cmd',action:'play'}"
                KeyEvent.KEYCODE_MEDIA_PAUSE -> "{bujuu:'cmd',action:'pause'}"
                else -> null
            }
            if (command != null && customView == null) {
                webView.evaluateJavascript("window.postMessage($command,'*');", null)
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (customView != null) {
            webView.webChromeClient?.onHideCustomView()
            return
        }
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    override fun onPause() {
        super.onPause()
        webView.onPause()
    }

    override fun onResume() {
        super.onResume()
        webView.onResume()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        runCatching {
            webView.stopLoading()
            webView.destroy()
        }
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_URLS = "bujuu_urls"
        private const val EXTRA_TITLE = "bujuu_title"

        fun start(context: Context, urls: List<String>, title: String) {
            val intent = Intent(context, BujuuWebPlayerActivity::class.java)
                .putStringArrayListExtra(EXTRA_URLS, ArrayList(urls))
                .putExtra(EXTRA_TITLE, title)
            if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }
}

/** SharedPreferences store for Live TV favourites. */
class AndroidLiveTvFavoritesStore(context: Context) : LiveTvFavorites.Store {
    private val prefs = context.getSharedPreferences("bujuu_live_tv", Context.MODE_PRIVATE)
    override fun load(): Set<String> = prefs.getStringSet("favorites", emptySet()).orEmpty().toSet()
    override fun save(keys: Set<String>) {
        prefs.edit().putStringSet("favorites", keys).apply()
    }
}
