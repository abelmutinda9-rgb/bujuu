// From mz-kit (https://github.com/abelmutinda9-rgb/mz-kit), GPL-3.0. Bundled into BUJUU unchanged except where noted.
package dev.mzkit

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** Opens a page in a hidden browser and returns the first request whose URL matches. */
internal object Sniffer {
    @SuppressLint("SetJavaScriptEnabled")
    suspend fun sniff(context: Context, p: JSONObject): String? {
        val url = p.getString("url")
        val referer = p.optString("referer").ifEmpty { null }
        val match = Regex(p.optString("match", "\\.m3u8"), RegexOption.IGNORE_CASE)
        val timeout = p.optLong("timeoutMs", 12_000)
        val found = CompletableDeferred<String>()
        var wv: WebView? = null
        withContext(Dispatchers.Main) {
            wv = WebView(context).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.mediaPlaybackRequiresUserGesture = false
                webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                        val u = request.url.toString()
                        if (match.containsMatchIn(u)) found.complete(u)
                        return null
                    }
                }
                loadUrl(url, referer?.let { mapOf("Referer" to it) } ?: emptyMap())
            }
        }
        val result = withTimeoutOrNull(timeout) { found.await() }
        withContext(Dispatchers.Main) { wv?.stopLoading(); wv?.destroy() }
        return result
    }
}
