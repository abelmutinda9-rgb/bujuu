package com.nuvio.app.features.livetv

import android.content.Context
import android.net.Uri
import android.util.Log
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * BUJUU ad blocker, ported from bujuu-app's AdBlocker.java (the layers that actually ran there):
 * 1. ~11,900 ad/popup/tracker hosts from assets/adblock-filters.txt,
 * 2. ~50 popup networks written in below,
 * 3. extra rules downloaded from GitHub at start (kept on the phone for offline starts).
 * Blocked requests get an empty 204 response.
 */
class BujuuAdBlocker private constructor(context: Context) {
    private val blocked: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val allowed: MutableSet<String> = ConcurrentHashMap.newKeySet()

    init {
        blocked += EXTRA
        runCatching {
            context.assets.open("adblock-filters.txt").bufferedReader().useLines { lines ->
                lines.forEach { parse(it.trim()) }
            }
        }.onFailure { Log.w(TAG, "Could not read filter list", it) }
        loadSaved(context)
        Log.i(TAG, "Loaded ${blocked.size} blocked hosts")
        refresh(context.applicationContext)
    }

    private fun loadSaved(context: Context) {
        val file = File(context.filesDir, EXTRA_FILE)
        if (!file.exists()) return
        runCatching { file.bufferedReader().useLines { lines -> lines.forEach { parse(it.trim()) } } }
    }

    private fun refresh(context: Context) {
        Thread({
            var connection: HttpURLConnection? = null
            try {
                connection = (URL(EXTRA_URL).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8_000
                    readTimeout = 8_000
                }
                if (connection.responseCode != 200) return@Thread
                val body = connection.inputStream.bufferedReader().readText()
                body.lineSequence().take(20_000).forEach { parse(it.trim()) }
                File(context.filesDir, EXTRA_FILE).writeText(body)
            } catch (error: Exception) {
                Log.w(TAG, "Could not refresh extra rules", error)
            } finally {
                connection?.disconnect()
            }
        }, "bujuu-adblock-refresh").start()
    }

    private fun parse(rawLine: String) {
        var line = rawLine
        if (line.isEmpty() || line.startsWith("!") || "##" in line || "#@#" in line) return
        val exception = line.startsWith("@@")
        if (exception) line = line.substring(2)
        if (!line.startsWith("||")) return
        val caret = line.indexOf('^')
        if (caret < 0) return
        val host = line.substring(2, caret).lowercase(Locale.ROOT)
        if (host.isEmpty() || !HOST_REGEX.matches(host) || '.' !in host) return
        val rest = line.substring(caret + 1)
        if (rest.isNotEmpty()) {
            if (!rest.startsWith("$")) return
            for (option in rest.substring(1).split(',')) {
                val o = option.trim().lowercase(Locale.ROOT)
                if (o.startsWith("reason=")) continue
                if (o !in SAFE_OPTIONS) return
            }
        }
        if (exception) allowed += host else blocked += host
    }

    private fun matches(set: Set<String>, host: String): Boolean {
        var h = host
        while (true) {
            if (h in set) return true
            val dot = h.indexOf('.')
            if (dot < 0) return false
            h = h.substring(dot + 1)
            if ('.' !in h) return h in set
        }
    }

    fun shouldBlock(uri: Uri?): Boolean {
        uri ?: return false
        val scheme = uri.scheme ?: return false
        if (scheme != "http" && scheme != "https" && scheme != "ws" && scheme != "wss") return false
        val host = uri.host?.lowercase(Locale.ROOT) ?: return false
        if (matches(NEVER_BLOCK, host)) return false
        if (matches(allowed, host)) return false
        return matches(blocked, host)
    }

    companion object {
        private const val TAG = "BUJUU_AdBlocker"
        private const val EXTRA_URL =
            "https://raw.githubusercontent.com/abelmutinda9-rgb/bujuu-app/main/remote/adblock-extra.txt"
        private const val EXTRA_FILE = "adblock-extra.txt"
        private val HOST_REGEX = Regex("[a-z0-9.-]+")

        private val NEVER_BLOCK = setOf(
            "localhost", "127.0.0.1", "github.com", "githubusercontent.com", "fonts.googleapis.com",
            "fonts.gstatic.com", "gstatic.com", "jsdelivr.net", "cloudflare.com", "cdnjs.cloudflare.com",
            "challenges.cloudflare.com", "jwplayer.com", "jwpcdn.com",
        )

        private val EXTRA = listOf(
            "doubleclick.net", "googlesyndication.com", "googleadservices.com", "google-analytics.com",
            "googletagmanager.com", "googletagservices.com", "adservice.google.com", "popads.net",
            "popcash.net", "propellerads.com", "adsterra.com", "exoclick.com", "juicyads.com", "monetag.com",
            "clickadu.com", "admaven.com", "hilltopads.net", "hilltopads.com", "a-ads.com", "adcash.com",
            "onclickads.net", "onclkds.com", "popmyads.com", "trafficstars.com", "tsyndicate.com",
            "acint.net", "adskeeper.com", "mgid.com", "bidgear.com", "pubfuture.com", "galaksion.com",
            "realsrv.com", "highperformanceformat.com", "profitablecpmrate.com", "effectivegatecpm.com",
            "displaycontentnetwork.com", "dtscout.com", "histats.com", "yandex.ru", "mc.yandex.ru",
            "disable-devtool.com", "adtng.com", "adnxs.com", "amazon-adsystem.com", "taboola.com", "outbrain.com",
        )

        private val SAFE_OPTIONS = setOf(
            "all", "3p", "third-party", "script", "popup", "doc", "document", "frame", "subdocument",
            "important", "image", "xhr", "xmlhttprequest", "media", "other", "ping", "websocket",
            "redirect=noopjs", "redirect-rule=noopjs",
        )

        @Volatile
        private var instance: BujuuAdBlocker? = null

        fun get(context: Context): BujuuAdBlocker =
            instance ?: synchronized(this) {
                instance ?: BujuuAdBlocker(context.applicationContext).also { instance = it }
            }

        fun emptyResponse(): WebResourceResponse =
            WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0))).apply {
                runCatching { setStatusCodeAndReasonPhrase(204, "No Content") }
            }
    }
}
