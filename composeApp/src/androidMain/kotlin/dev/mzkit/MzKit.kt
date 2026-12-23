// From mz-kit (https://github.com/abelmutinda9-rgb/mz-kit), GPL-3.0. Bundled into BUJUU unchanged except where noted.
package dev.mzkit

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import net.i2p.crypto.eddsa.EdDSAEngine
import net.i2p.crypto.eddsa.EdDSAPublicKey
import net.i2p.crypto.eddsa.spec.EdDSANamedCurveTable
import net.i2p.crypto.eddsa.spec.EdDSAPublicKeySpec
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Runs the mz-kit engine inside the app.
 *
 *   val kit = MzKit.get(context)
 *   val links = kit.resolve(MzRequest(kind = "movie", tmdbId = "27205"))
 *   val channels = kit.channels()
 *   val live = kit.resolveChannel(channels.first())
 *
 * The engine (all sources) is downloaded from the manifest and cached, so new
 * or fixed sources arrive without updating the APK. Everything runs on the phone.
 */
class MzKit private constructor(context: Context, private val manifestUrl: String) {

    companion object {
        const val DEFAULT_MANIFEST = "https://raw.githubusercontent.com/abelmutinda9-rgb/mz-kit/main/dist/manifest.json"
        /** Ed25519 key that signs mz-kit manifests (signing-public-key.txt). Forks set their own via [publicKey]. */
        const val DEFAULT_PUBLIC_KEY = "2v0VdYTXJjBwAorX8+/bbdiUCKZ9eb14q+aGNmcY2Tw="
        /** Highest engine API this library knows how to host. */
        const val SUPPORTED_API = 2
        /** Set to null to accept unsigned manifests (only for your own test forks). */
        @Volatile var publicKey: String? = DEFAULT_PUBLIC_KEY
        private const val TAG = "MzKit"
        private const val HOST = "https://mzkit.local/"

        @Volatile private var instance: MzKit? = null

        /** One shared engine per app. Pass your own manifest URL to use a fork. */
        fun get(context: Context, manifestUrl: String = DEFAULT_MANIFEST): MzKit =
            instance ?: synchronized(this) {
                instance ?: MzKit(context.applicationContext, manifestUrl).also { instance = it }
            }
    }

    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dir = File(app.filesDir, "mzkit").apply { mkdirs() }
    private val prefs = app.getSharedPreferences("mzkit_store", Context.MODE_PRIVATE)
    private val startLock = Mutex()
    private val calls = ConcurrentHashMap<String, CompletableDeferred<String>>()
    private val seq = AtomicLong()
    private var webView: WebView? = null
    private var manifest: JSONObject = JSONObject()

    /** Shared HTTP client; reuse it for playback so cookies/connections are shared. */
    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()
    private val httpNoRedirect = http.newBuilder().followRedirects(false).followSslRedirects(false).build()

    // ---------------------------------------------------------------- public API

    /** Load (or reload) the engine. Called automatically by every other method. */
    suspend fun start() = startLock.withLock {
        if (webView != null) return@withLock
        val code = withContext(Dispatchers.IO) { loadBundle() }
        boot(code)
    }

    /** Fetch the newest engine now and restart it. */
    suspend fun update() = startLock.withLock {
        val code = withContext(Dispatchers.IO) { loadBundle(force = true) }
        withContext(Dispatchers.Main) { webView?.destroy(); webView = null }
        boot(code)
    }

    /** Race every source for a movie / episode / anime and return working links, best first. */
    suspend fun resolve(req: MzRequest, timeoutMs: Long = 20_000): List<MzStream> {
        val r = js("MZ.resolve", JSONArray().put(req.toJson()), timeoutMs) as? JSONObject ?: return emptyList()
        return r.optJSONArray("streams").mapObjects(MzStream::from)
    }

    /** Race every source of a merged channel. */
    suspend fun resolveChannel(channel: MzChannel, timeoutMs: Long = 30_000, opts: JSONObject? = null): List<MzStream> {
        // BUJUU: opts such as {"language":"en"} put that language's feeds first (others stay as backups).
        val args = JSONArray().put(channel.raw).apply { if (opts != null) put(opts) }
        val r = js("MZ.resolveChannel", args, timeoutMs) as? JSONObject ?: return emptyList()
        return r.optJSONArray("streams").mapObjects(MzStream::from)
    }

    /** Fastest single link: returns as soon as one validated stream is ready (backups keep coming via [backups]). */
    suspend fun resolveFirst(req: MzRequest, timeoutMs: Long = 12_000): JSONObject =
        js("MZ.resolveFirst", JSONArray().put(req.toJson()), timeoutMs) as? JSONObject ?: JSONObject()

    /** Backup links collected so far for a resolveFirst session. */
    suspend fun backups(session: String): List<MzStream> =
        // MZ.backups returns { done, streams }.
        (js("MZ.backups", JSONArray().put(session), 5_000) as? JSONObject)?.optJSONArray("streams").mapObjects(MzStream::from)

    /** Start resolving in the background (title focused / details opened / next episode). */
    suspend fun prefetch(vararg reqs: MzRequest) {
        val a = JSONArray(); reqs.forEach { a.put(it.toJson()) }
        js("MZ.prefetch", JSONArray().put(a), 5_000)
    }

    /** Channels filtered: category ("kids", "sports", "news"...), country code, search text. */
    suspend fun channels(category: String? = null, country: String? = null, q: String? = null, adult: Boolean = false): List<MzChannel> {
        val o = JSONObject().put("adult", adult); category?.let { o.put("category", it) }; country?.let { o.put("country", it) }; q?.let { o.put("q", it) }
        return (js("MZ.channels", JSONArray().put(o), 60_000) as? JSONArray).mapObjects(MzChannel::from)
    }

    /** Category / country lists with counts, for filter chips. */
    suspend fun channelFilters(): JSONObject = js("MZ.channelFilters", JSONArray(), 60_000) as? JSONObject ?: JSONObject()

    /** Merged sports schedule: { live: [...], upcoming: [...], leagues: [...] } with ESPN scores attached. */
    suspend fun sports(): JSONObject = js("MZ.sports", JSONArray(), 90_000) as? JSONObject ?: JSONObject()

    /** Race every stream of one match (a match object from [sports]). */
    suspend fun resolveMatch(match: JSONObject, timeoutMs: Long = 30_000, opts: JSONObject? = null): List<MzStream> {
        val args = JSONArray().put(match).apply { if (opts != null) put(opts) }
        val r = js("MZ.resolveMatch", args, timeoutMs) as? JSONObject ?: return emptyList()
        return r.optJSONArray("streams").mapObjects(MzStream::from)
    }

    /** Live ESPN scoreboards. */
    suspend fun scores(): JSONArray = js("MZ.scores", JSONArray(), 30_000) as? JSONArray ?: JSONArray()

    /** Switch a source on/off for this user (null = back to the remote default). */
    
    /** BUJUU: active app profile from the manifest (null = none, every country from every source). */
    @Volatile var activeProfile: String? = null

    suspend fun setProfile(profile: String?) {
        activeProfile = profile
        js("MZ.setProfile", JSONArray().put(profile ?: JSONObject.NULL), 5_000)
    }

    suspend fun setSourceEnabled(id: String, on: Boolean?) { js("MZ.setSourceEnabled", JSONArray().put(id).put(on ?: JSONObject.NULL), 5_000) }

    /** Tell the engine a link played or broke, so it learns which sources work on this phone. */
    suspend fun report(source: String, outcome: String, url: String) { js("MZ.report", JSONArray().put(source).put(outcome).put(url), 5_000) }

    /** Sports schedules from the live sources, as each source reports them. */
    suspend fun events(): JSONArray = js("MZ.events", JSONArray(), 60_000) as? JSONArray ?: JSONArray()

    /** Run one plugin only (e.g. a specific source the user picked). */
    suspend fun run(plugin: String, req: MzRequest): List<MzStream> {
        val r = js("MZ.run", JSONArray().put(plugin).put(req.toJson()), 30_000) as? JSONObject ?: return emptyList()
        return r.optJSONArray("streams").mapObjects { MzStream.from(it.put("source", plugin)) }
    }

    /** Call any plugin method directly, e.g. call("animeheaven", "episodes", "One Piece"). */
    suspend fun call(plugin: String, method: String, vararg args: Any?): Any? {
        val a = JSONArray(); args.forEach { a.put(it) }
        val r = js("MZ.call", JSONArray().put(plugin).put(method).put(a), 60_000) as? JSONObject
        if (r?.optBoolean("ok") != true) throw MzException(r?.optString("error") ?: "call failed")
        return r.opt("value")
    }

    /** Ids of the loaded sources. */
    suspend fun sources(): List<String> =
        (js("MZ.list", JSONArray()) as? JSONArray).mapObjects { it.optString("id") }

    /** Engine version info from the manifest in use. */
    fun info(): JSONObject = JSONObject().put("updated", manifest.optString("updated")).put("plugins", manifest.optJSONArray("plugins")?.length() ?: 0)

    // ---------------------------------------------------------------- loading

    private fun sha256(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    private fun verifySig(body: ByteArray, sigB64: String, keyB64: String): Boolean = runCatching {
        val spec = EdDSANamedCurveTable.getByName(EdDSANamedCurveTable.ED_25519)
        val key = EdDSAPublicKey(EdDSAPublicKeySpec(Base64.decode(keyB64, Base64.DEFAULT), spec))
        EdDSAEngine(MessageDigest.getInstance(spec.hashAlgorithm)).run { initVerify(key); update(body); verify(Base64.decode(sigB64, Base64.DEFAULT)) }
    }.getOrDefault(false)

    private fun get(url: String): ByteArray {
        http.newCall(Request.Builder().url(url).header("Cache-Control", "no-cache").build()).execute().use { r ->
            if (!r.isSuccessful) throw MzException("HTTP ${r.code} for $url")
            return r.body!!.bytes()
        }
    }

    /** Newest engine from the manifest, verified by hash; falls back to the cached copy, then to assets/mzkit/. */
    private fun loadBundle(force: Boolean = false): String {
        val cachedManifest = File(dir, "manifest.json")
        val cachedCode = File(dir, "core.js")
        try {
            val raw = get(manifestUrl)
            val base = manifestUrl.substringBeforeLast('/') + "/"
            publicKey?.let { key ->
                val sig = String(get(base + "manifest.sig")).trim()
                if (!verifySig(raw, sig, key)) throw MzException("manifest signature invalid")
            }
            val m = JSONObject(String(raw))
            if (m.optInt("api", 1) > SUPPORTED_API) throw MzException("engine needs a newer mz-kit library (api ${m.optInt("api")})")
            val bundle = m.getJSONObject("bundle")
            val want = bundle.getString("sha256")
            if (!force && cachedCode.exists() && sha256(cachedCode.readBytes()) == want) {
                manifest = m; cachedManifest.writeText(m.toString()); return cachedCode.readText()
            }
            val code = get(base + bundle.getString("file"))
            if (sha256(code) != want) throw MzException("engine hash mismatch")
            File(dir, "core.js.tmp").apply { writeBytes(code); renameTo(cachedCode) }
            cachedManifest.writeText(m.toString())
            manifest = m
            return String(code)
        } catch (e: Exception) {
            Log.w(TAG, "engine update failed, using cached copy: ${e.message}")
        }
        if (cachedCode.exists() && sha256(cachedCode.readBytes()) == runCatching { JSONObject(cachedManifest.readText()).getJSONObject("bundle").getString("sha256") }.getOrNull()) {
            manifest = runCatching { JSONObject(cachedManifest.readText()) }.getOrDefault(JSONObject())
            return cachedCode.readText()
        }
        // Optional offline fallback shipped inside the APK.
        manifest = runCatching { JSONObject(app.assets.open("mzkit/manifest.json").bufferedReader().readText()) }.getOrDefault(JSONObject())
        return app.assets.open("mzkit/core.js").bufferedReader().readText()
    }

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    private suspend fun boot(code: String) {
        val ready = CompletableDeferred<Unit>()
        val manifestJson = JSONObject.quote(manifest.toString())
        val page = """<!doctype html><html><head><meta charset="utf-8">
            <script src="${HOST}core.js"></script>
            <script>
              MZ.configure(JSON.parse($manifestJson));
              try { MZ.setProfile(${activeProfile?.let { JSONObject.quote(it) } ?: "null"}); } catch (e) {}
              window.__mzCall = function (id, fn, args) {
                Promise.resolve().then(function () { return fn.apply(null, JSON.parse(args)); })
                  .then(function (v) { CoreAndroid.done(id, JSON.stringify({ ok: true, value: v === undefined ? null : v })); },
                        function (e) { CoreAndroid.done(id, JSON.stringify({ ok: false, error: String((e && e.message) || e) })); });
              };
              CoreAndroid.ready();
            </script></head><body></body></html>"""
        withContext(Dispatchers.Main) {
            val wv = WebView(app)
            wv.settings.javaScriptEnabled = true
            wv.settings.domStorageEnabled = true
            wv.addJavascriptInterface(Bridge(ready), "CoreAndroid")
            wv.webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    if (request.url.toString() == "${HOST}core.js")
                        return WebResourceResponse("application/javascript", "utf-8", code.byteInputStream())
                    return null
                }
            }
            wv.loadDataWithBaseURL(HOST, page, "text/html", "utf-8", null)
            webView = wv
        }
        withTimeout(30_000) { ready.await() }
    }

    // ---------------------------------------------------------------- JS calls

    private suspend fun js(fn: String, args: JSONArray, timeoutMs: Long = 30_000): Any? {
        start()
        val id = "c" + seq.incrementAndGet()
        val d = CompletableDeferred<String>()
        calls[id] = d
        main.post { webView?.evaluateJavascript("__mzCall('$id', $fn, ${JSONObject.quote(args.toString())})", null) }
        val res = try { withTimeout(timeoutMs) { d.await() } } finally { calls.remove(id) }
        val o = JSONObject(res)
        if (!o.optBoolean("ok")) throw MzException(o.optString("error"))
        return o.opt("value")
    }

    private fun reply(id: String, result: JSONObject) {
        val s = "MZ.__reply(${JSONObject.quote(id)}, ${JSONObject.quote(result.toString())})"
        main.post { webView?.evaluateJavascript(s, null) }
    }

    private inner class Bridge(private val ready: CompletableDeferred<Unit>) {
        @JavascriptInterface fun ready() { ready.complete(Unit) }
        @JavascriptInterface fun done(id: String, json: String) { calls[id]?.complete(json) }
        @JavascriptInterface fun postMessage(json: String) {
            scope.launch {
                val msg = JSONObject(json)
                val id = msg.getString("id")
                val p = msg.optJSONObject("payload") ?: JSONObject()
                val out = try {
                    when (msg.getString("name")) {
                        "mzFetch" -> doFetch(p)
                        "mzStorage" -> doStorage(p)
                        "mzSniff" -> JSONObject().put("url", Sniffer.sniff(app, p))
                        "mzLog" -> { Log.d(TAG, p.optString("msg")); JSONObject() }
                        else -> JSONObject().put("error", "unsupported")
                    }
                } catch (e: Exception) { JSONObject().put("error", e.message ?: e.toString()) }
                reply(id, out)
            }
        }
    }

    private fun doStorage(p: JSONObject): JSONObject {
        val key = p.optString("key")
        return when (p.optString("op")) {
            "get" -> JSONObject().apply { prefs.getString(key, null)?.let { put("value", it) } }
            "set" -> { prefs.edit().putString(key, p.opt("value")?.toString()).apply(); JSONObject() }
            else -> { prefs.edit().remove(key).apply(); JSONObject() }
        }
    }

    private fun doFetch(p: JSONObject): JSONObject {
        val method = p.optString("method", "GET")
        val headers = p.optJSONObject("headers").toStringMap()
        val bodyB64 = if (p.isNull("body")) null else p.optString("body", null)
        val body = bodyB64?.let { Base64.decode(it, Base64.DEFAULT) }
        val ct = headers.entries.firstOrNull { it.key.equals("content-type", true) }?.value
        val rb = when {
            body != null -> body.toRequestBody(ct?.toMediaTypeOrNull())
            method == "POST" || method == "PUT" || method == "PATCH" -> ByteArray(0).toRequestBody(null)
            else -> null
        }
        val req = Request.Builder().url(p.getString("url")).method(method, rb).apply {
            headers.forEach { (k, v) -> if (!k.equals("content-length", true)) header(k, v) }
        }.build()
        val client = (if (p.optString("redirect") == "manual") httpNoRedirect else http)
            .newBuilder().callTimeout(p.optLong("timeoutMs", 15_000), TimeUnit.MILLISECONDS).build()
        client.newCall(req).execute().use { r ->
            val h = JSONObject()
            r.headers.names().forEach { n -> h.put(n.lowercase(), r.headers.values(n).joinToString(", ")) }
            val bytes = r.body?.bytes() ?: ByteArray(0)
            return JSONObject()
                .put("status", r.code)
                .put("headers", h)
                .put("url", r.request.url.toString())
                .put("body", Base64.encodeToString(bytes, Base64.NO_WRAP))
        }
    }
}

class MzException(message: String) : Exception(message)
