package com.nuvio.app.features.mzkit

import android.content.Context
import dev.mzkit.MzChannel
import dev.mzkit.MzKit
import dev.mzkit.MzRequest
import dev.mzkit.MzStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject

/** Android host for mz-kit: everything runs on the phone, from the phone's own network. */
class AndroidBujuuMzEngine(context: Context) : BujuuMzEngine {
    private val app = context.applicationContext
    private val kit: MzKit get() = MzKit.get(app)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Loads (and updates) the engine in the background at app start so the first Play is quick. */
    fun warmUp() {
        scope.launch {
            runCatching {
                kit.start()
                // BUJUU: no app profile, so channels from every country stay listed.
                kit.setProfile(null)
                kit.update()
            }
        }
    }

    /**
     * Returns as soon as the first checked link is ready instead of waiting for every source,
     * so Play starts quickly. Backups found in the next moment are added after it; a search
     * the title page already started (prefetch) is reused rather than started again.
     */
    override suspend fun resolve(req: MzMediaRequest): List<MzLinkInfo> = withContext(Dispatchers.IO) {
        val mz = req.toMz()
        val r = runCatching { kit.resolveFirst(mz, timeoutMs = FIRST_TIMEOUT_MS) }.getOrNull() ?: JSONObject()
        val first = r.optJSONObject("stream")?.let(MzStream::from)?.takeIf { it.url.isNotBlank() }
        if (first == null) {
            // Nothing came back in time (or an older engine): fall back to the full search.
            return@withContext runCatching { kit.resolve(mz) }.getOrDefault(emptyList()).map { it.toInfo() }
        }
        val backups = buildList {
            r.optJSONArray("backups")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let { add(MzStream.from(it)) } }
            val session = r.optString("session").takeIf { it.isNotBlank() && it != "null" }
            if (session != null) {
                kotlinx.coroutines.delay(BACKUP_WAIT_MS)
                addAll(runCatching { kit.backups(session) }.getOrDefault(emptyList()))
            }
        }
        (listOf(first) + backups).filter { it.url.isNotBlank() }.distinctBy { it.url }.map { it.toInfo() }
    }

    override suspend fun prefetch(req: MzMediaRequest) {
        withContext(Dispatchers.IO) { kit.prefetch(req.toMz()) }
    }

    override suspend fun channels(country: String?): List<MzChannelInfo> = withContext(Dispatchers.IO) {
        kit.channels(country = country).map { c ->
            MzChannelInfo(
                key = c.key,
                name = c.name,
                logo = c.logo,
                country = c.raw.optString("country").takeIf { it.isNotBlank() && it != "null" },
                category = c.raw.optString("category", "entertainment"),
                language = c.raw.optString("language").takeIf { it.isNotBlank() && it != "null" },
                sourceCount = c.sources.size,
                daddyId = c.sources.firstOrNull { it.source == "daddylive" }?.channelId?.takeIf { it.isNotBlank() },
                raw = c.raw.toString(),
            )
        }
    }

    override suspend fun liveMatches(): List<MzMatchInfo> = withContext(Dispatchers.IO) {
        val live = kit.sports().optJSONArray("live") ?: JSONArray()
        (0 until live.length()).mapNotNull { i ->
            val m = live.optJSONObject(i) ?: return@mapNotNull null
            MzMatchInfo(
                id = m.optString("id").ifBlank { "m$i" },
                title = m.optString("title"),
                home = m.str("home"),
                away = m.str("away"),
                homeLogo = m.str("homeLogo"),
                awayLogo = m.str("awayLogo"),
                league = m.str("league"),
                sport = m.optString("sport", "other"),
                score = m.str("score"),
                clock = m.str("clock"),
                sourceCount = m.optJSONArray("streams")?.length() ?: 0,
                raw = m.toString(),
            )
        }.distinctBy { it.id }
    }

    override suspend fun report(source: String, outcome: String, url: String) {
        withContext(Dispatchers.IO) { kit.report(source, outcome, url) }
    }

    override fun openLive(title: String, kind: String, raw: String, webFallbackUrls: List<String>) {
        BujuuMzLiveActivity.start(app, title, kind, raw, webFallbackUrls)
    }

    override suspend fun pickLive(kind: String, raw: String): MzLinkInfo? =
        orderedLive(kind, raw).firstOrNull()?.toInfo()

    /**
     * Every link for a channel or match, best first: links are checked in parallel and the ones
     * that answer come first, keeping the engine's order (English feeds first), so a working
     * English link beats a faster foreign one. Links that did not answer stay last as backups.
     */
    suspend fun orderedLive(kind: String, raw: String): List<MzStream> = withContext(Dispatchers.IO) {
        val links = runCatching { resolveLive(kind, raw) }.getOrDefault(emptyList())
        if (links.size <= 1) return@withContext links
        // mz-kit already fetched real video from these links; no need to check them again.
        if (links.first().checked && !links.first().soft) return@withContext links
        // A weak connection gets longer checks so working links are not mistaken for dead ones.
        val reqSeconds = dev.mzkit.MzNetwork.probeRequestSeconds(app)
        val pickTimeout = dev.mzkit.MzNetwork.probeTimeoutMs(app)
        val probeClient = kit.http.newBuilder()
            .connectTimeout(reqSeconds, TimeUnit.SECONDS)
            .readTimeout(reqSeconds, TimeUnit.SECONDS)
            .callTimeout(reqSeconds + 2, TimeUnit.SECONDS)
            .build()
        val probed = links.take(MAX_PROBES)
        val ok = java.util.concurrent.ConcurrentHashMap<Int, Boolean>()
        val firstOk = kotlinx.coroutines.CompletableDeferred<Unit>()
        val jobs = probed.mapIndexed { i, link ->
            launch {
                val good = probe(probeClient, link)
                ok[i] = good
                if (good) firstOk.complete(Unit)
            }
        }
        withTimeoutOrNull(pickTimeout) {
            val all = launch { jobs.joinAll(); firstOk.complete(Unit) }
            firstOk.await()
            // A short grace so an earlier (preferred-language) link that answers a moment later still wins.
            withTimeoutOrNull(GRACE_MS) { jobs.joinAll() }
            all.cancel()
        }
        jobs.forEach { it.cancel() }
        val good = probed.filterIndexed { i, _ -> ok[i] == true }
        good + links.filterNot { it in good }
    }

    /** True when the link answers with a playlist (HLS) or with media bytes. */
    private fun probe(client: OkHttpClient, link: MzStream): Boolean = runCatching {
        val builder = Request.Builder().url(link.url).get()
        var hasUa = false
        link.headers.forEach { (k, v) ->
            if (k.equals("user-agent", true)) hasUa = true
            runCatching { builder.header(k, v) }
        }
        if (!hasUa) builder.header("User-Agent", PROBE_UA)
        if (!link.isHls && !link.isDash) builder.header("Range", "bytes=0-2047")
        client.newCall(builder.build()).execute().use { res ->
            if (!res.isSuccessful) return@use false
            val body = res.body ?: return@use false
            val bytes = body.source().let { src ->
                src.request(2048)
                src.buffer.snapshot().toByteArray()
            }
            if (bytes.isEmpty()) return@use false
            when {
                link.isHls -> String(bytes, Charsets.UTF_8).contains("#EXT")
                link.isDash -> String(bytes, Charsets.UTF_8).contains("<MPD", ignoreCase = true)
                else -> true
            }
        }
    }.getOrDefault(false)

    /** English feeds first (other languages stay as backups). */
    internal suspend fun resolveLive(kind: String, raw: String): List<MzStream> = withContext(Dispatchers.IO) {
        val opts = JSONObject().put("language", "en")
        if (kind == BujuuMz.LIVE_MATCH) kit.resolveMatch(JSONObject(raw), opts = opts)
        else kit.resolveChannel(MzChannel.from(JSONObject(raw)), opts = opts)
    }

    private fun JSONObject.str(name: String): String? =
        if (isNull(name)) null else optString(name).takeIf { it.isNotBlank() && it != "null" }

    private fun MzMediaRequest.toMz() = MzRequest(
        kind = kind,
        tmdbId = tmdbId,
        imdbId = imdbId,
        title = title,
        year = year,
        season = season,
        episode = episode,
        anilistId = anilistId,
        // BUJUU: ask for English audio so English links are sorted first.
        extra = buildMap {
            put("audio", "en")
            if (dub != null) put("dub", dub)
        },
    )

    private fun MzStream.toInfo() = MzLinkInfo(
        url = url,
        type = type,
        quality = quality,
        source = source,
        headers = headers,
        subtitles = subtitles.map { it.url to it.language },
        unwrap = live?.unwrap == true,
        clearKeys = drm?.takeIf { it.isClearKey }?.clearKeyPairs(),
        drmScheme = drm?.scheme?.takeIf { drm.isClearKey || drm.isWidevine },
        licenseUrl = drm?.licenseUrl,
        licenseHeaders = drm?.headers.orEmpty(),
    )

    private companion object {
        const val MAX_PROBES = 12
        const val FIRST_TIMEOUT_MS = 15_000L
        const val BACKUP_WAIT_MS = 600L
        const val GRACE_MS = 1_200L
        const val PROBE_UA = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    }
}
