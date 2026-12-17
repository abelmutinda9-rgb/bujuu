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
import kotlinx.coroutines.channels.Channel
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
                kit.setProfile("mozzatv")
                kit.update()
            }
        }
    }

    override suspend fun resolve(req: MzMediaRequest): List<MzLinkInfo> = withContext(Dispatchers.IO) {
        kit.resolve(req.toMz()).map { it.toInfo() }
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

    override suspend fun pickLive(kind: String, raw: String): MzLinkInfo? = withContext(Dispatchers.IO) {
        val links = runCatching { resolveLive(kind, raw) }.getOrDefault(emptyList())
        if (links.isEmpty()) return@withContext null
        val probeClient = kit.http.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .callTimeout(7, TimeUnit.SECONDS)
            .build()
        val winners = Channel<MzStream>(Channel.UNLIMITED)
        val jobs = links.take(MAX_PROBES).map { link ->
            launch {
                if (probe(probeClient, link)) winners.trySend(link)
            }
        }
        val first = withTimeoutOrNull(PICK_TIMEOUT_MS) {
            var found: MzStream? = null
            val all = launch { jobs.joinAll(); winners.close() }
            for (link in winners) { found = link; break }
            all.cancel()
            found
        }
        jobs.forEach { it.cancel() }
        first?.toInfo()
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
        if (!link.isHls) builder.header("Range", "bytes=0-2047")
        client.newCall(builder.build()).execute().use { res ->
            if (!res.isSuccessful) return@use false
            val body = res.body ?: return@use false
            val bytes = body.source().let { src ->
                src.request(2048)
                src.buffer.snapshot().toByteArray()
            }
            if (bytes.isEmpty()) return@use false
            if (link.isHls) String(bytes, Charsets.UTF_8).contains("#EXT") else true
        }
    }.getOrDefault(false)

    internal suspend fun resolveLive(kind: String, raw: String): List<MzStream> = withContext(Dispatchers.IO) {
        if (kind == BujuuMz.LIVE_MATCH) kit.resolveMatch(JSONObject(raw))
        else kit.resolveChannel(MzChannel.from(JSONObject(raw)))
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
        extra = if (dub != null) mapOf("dub" to dub) else emptyMap(),
    )

    private fun MzStream.toInfo() = MzLinkInfo(
        url = url,
        type = type,
        quality = quality,
        source = source,
        headers = headers,
        subtitles = subtitles.map { it.url to it.language },
        unwrap = live?.unwrap == true,
    )

    private companion object {
        const val MAX_PROBES = 12
        const val PICK_TIMEOUT_MS = 9_000L
        const val PROBE_UA = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    }
}
