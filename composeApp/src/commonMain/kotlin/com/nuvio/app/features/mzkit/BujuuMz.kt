package com.nuvio.app.features.mzkit

import com.nuvio.app.features.addons.httpGetText
import com.nuvio.app.features.servers.ServerStreamSource
import com.nuvio.app.features.streams.BujuuSourcePreference
import com.nuvio.app.features.streams.StreamBehaviorHints
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamProxyHeaders
import com.nuvio.app.features.streams.StreamSubtitle
import com.nuvio.app.features.tmdb.BujuuIdLookup
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/*
 * BUJUU × mz-kit (https://github.com/abelmutinda9-rgb/mz-kit, GPL-3.0).
 *
 * mz-kit runs on the phone and races every source at once: movies/TV (MovieBox, VidRock,
 * FrameX, VidLink, VidZee, AutoEmbed, VidSrc, Purstream, VidPrime, XPass), anime (11 sources,
 * SUB/DUB by AniList ID), Live TV (MovieBox Live, DaddyLive, HUHU, SS99, PPV) and live sports.
 * Every source stays switched on; sources can be switched remotely through mz-kit's manifest.
 * The Android app sets [BujuuMz.engine]; other platforms leave it null and keep BUJUU's own sources.
 */

data class MzLinkInfo(
    val url: String,
    val type: String,
    val quality: String,
    val source: String,
    val headers: Map<String, String>,
    val subtitles: List<Pair<String, String>>,
    /** The source hides video segments behind a fake header; only the mz live player can unwrap them. */
    val unwrap: Boolean = false,
    /** ClearKey pairs (`kid:key,kid:key`, hex) for a ClearKey-locked link, else null. */
    val clearKeys: String? = null,
    /** "clearkey" or "widevine" when the link is locked, else null. */
    val drmScheme: String? = null,
    /** Widevine license server for the phone's own Widevine, else null. */
    val licenseUrl: String? = null,
    val licenseHeaders: Map<String, String> = emptyMap(),
)

data class MzChannelInfo(
    val key: String,
    val name: String,
    val logo: String?,
    val country: String?,
    val category: String,
    val sourceCount: Int,
    val daddyId: String?,
    val raw: String,
    /** ISO 639-1 language from mz-kit (e.g. "en"), or null when unknown. */
    val language: String? = null,
)

data class MzMatchInfo(
    val id: String,
    val title: String,
    val home: String?,
    val away: String?,
    val homeLogo: String?,
    val awayLogo: String?,
    val league: String?,
    val sport: String,
    val score: String?,
    val clock: String?,
    val sourceCount: Int,
    val raw: String,
)

data class MzMediaRequest(
    val kind: String,
    val tmdbId: String? = null,
    val imdbId: String? = null,
    val title: String? = null,
    val year: Int? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val anilistId: String? = null,
    val dub: Boolean? = null,
)

interface BujuuMzEngine {
    suspend fun resolve(req: MzMediaRequest): List<MzLinkInfo>
    suspend fun prefetch(req: MzMediaRequest)
    suspend fun channels(country: String?): List<MzChannelInfo>
    suspend fun liveMatches(): List<MzMatchInfo>
    suspend fun report(source: String, outcome: String, url: String)

    /** Opens the live player; it resolves [raw] (a channel or match) itself and plays with silent fallback. */
    fun openLive(title: String, kind: String, raw: String, webFallbackUrls: List<String>)

    /**
     * Resolves a live channel or match and returns the first link that actually answers
     * (checked in parallel with a short timeout), or null when none does.
     */
    suspend fun pickLive(kind: String, raw: String): MzLinkInfo?
}

object BujuuMz {
    var engine: BujuuMzEngine? = null

    const val LIVE_CHANNEL = "channel"
    const val LIVE_MATCH = "match"
}

/** Feeds mz-kit links into BUJUU's normal stream list, ahead of every other source. */
internal object BujuuMzStreams {
    const val ADDON_ID = "bujuu-mzkit"
    const val ADDON_NAME = "BUJUU Fast"

    private val json = Json { ignoreUnknownKeys = true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val tmdbCache = mutableMapOf<String, String?>()
    private val anilistCache = mutableMapOf<String, String?>()

    fun isMz(stream: StreamItem): Boolean = stream.addonId == ADDON_ID

    /** True when BUJUU Fast is running and can look this title up (IMDb, TMDB or Kitsu id). */
    fun canResolve(videoId: String): Boolean {
        if (BujuuMz.engine == null || videoId.startsWith("bujuu-live")) return false
        val head = videoId.substringBefore(':')
        return head.startsWith("tt") || head == "tmdb" || head == "kitsu"
    }

    fun source(type: String, videoId: String, season: Int?, episode: Int?): ServerStreamSource? {
        val engine = BujuuMz.engine ?: return null
        if (videoId.startsWith("bujuu-live")) return null
        return ServerStreamSource(addonId = ADDON_ID, addonName = ADDON_NAME, preferred = true) {
            val req = request(type, videoId, season, episode) ?: return@ServerStreamSource emptyList()
            engine.resolve(req).map(::toStream)
        }
    }

    /**
     * Called when a title page opens so the first link is ready before Play is pressed.
     * For shows, pass the episode the Play button points to (next or resumed episode);
     * without one it warms up S1E1.
     */
    fun prefetch(
        type: String,
        id: String,
        title: String?,
        releaseInfo: String?,
        season: Int? = null,
        episode: Int? = null,
    ) {
        val engine = BujuuMz.engine ?: return
        scope.launch {
            runCatching {
                val isSeries = type != "movie"
                val year = releaseInfo?.let { Regex("(19|20)\\d{2}").find(it)?.value?.toIntOrNull() }
                val req = request(
                    type, id,
                    if (isSeries) season ?: 1 else null,
                    if (isSeries) episode ?: 1 else null,
                    title, year,
                ) ?: return@runCatching
                engine.prefetch(req)
            }
        }
    }

    fun reportBroken(stream: StreamItem) {
        if (!isMz(stream)) return
        val engine = BujuuMz.engine ?: return
        val url = stream.url ?: return
        val source = stream.sourceName ?: return
        scope.launch { runCatching { engine.report(source, "broken", url) } }
    }

    fun reportPlayed(stream: StreamItem) {
        if (!isMz(stream)) return
        val engine = BujuuMz.engine ?: return
        val url = stream.url ?: return
        val source = stream.sourceName ?: return
        scope.launch { runCatching { engine.report(source, "played", url) } }
    }

    private fun toStream(link: MzLinkInfo): StreamItem {
        val label = "${link.source.replaceFirstChar { it.uppercase() }} · ${link.quality}"
        return StreamItem(
            name = "$ADDON_NAME ${link.quality}",
            title = label,
            description = label,
            url = link.url,
            sourceName = link.source,
            addonName = ADDON_NAME,
            addonId = ADDON_ID,
            behaviorHints = StreamBehaviorHints(
                bingeGroup = "bujuu-mzkit-${link.source}",
                proxyHeaders = link.headers.takeIf { it.isNotEmpty() }?.let { StreamProxyHeaders(request = it) },
            ),
            externalSubtitles = link.subtitles.map { (url, lang) -> StreamSubtitle(url = url, language = lang, name = lang) },
        )
    }

    suspend fun request(
        type: String,
        videoId: String,
        season: Int?,
        episode: Int?,
        titleOverride: String? = null,
        yearOverride: Int? = null,
    ): MzMediaRequest? {
        val expected = if (titleOverride != null) {
            BujuuSourcePreference.Expected(titleOverride, yearOverride)
        } else {
            BujuuSourcePreference.expectedSnapshot()
        }
        val parts = videoId.split(':')
        val head = parts.firstOrNull().orEmpty()
        return when {
            head == "kitsu" -> {
                val kitsuId = parts.getOrNull(1) ?: return null
                val ep = episode ?: parts.getOrNull(2)?.toIntOrNull() ?: 1
                val anilist = kitsuToAnilist(kitsuId)
                val dub = BujuuSourcePreference.audio.value == BujuuSourcePreference.Audio.DUB
                if (anilist != null) {
                    MzMediaRequest(kind = "anime", anilistId = anilist, title = expected?.title, episode = ep, dub = dub)
                } else {
                    val imdb = BujuuIdLookup.kitsuToImdb(kitsuId) ?: return null
                    val tmdb = tmdbFor(imdb, "tv")
                    MzMediaRequest(kind = "tv", tmdbId = tmdb, imdbId = imdb, title = expected?.title, season = season ?: 1, episode = ep)
                }
            }
            head.startsWith("tt") -> {
                val isMovie = type == "movie"
                val tmdb = tmdbFor(head, if (isMovie) "movie" else "tv")
                MzMediaRequest(
                    kind = if (isMovie) "movie" else "tv",
                    tmdbId = tmdb,
                    imdbId = head,
                    title = expected?.title,
                    year = expected?.year,
                    season = if (isMovie) null else season ?: parts.getOrNull(1)?.toIntOrNull() ?: 1,
                    episode = if (isMovie) null else episode ?: parts.getOrNull(2)?.toIntOrNull() ?: 1,
                )
            }
            head == "tmdb" -> {
                val isMovie = type == "movie"
                MzMediaRequest(
                    kind = if (isMovie) "movie" else "tv",
                    tmdbId = parts.getOrNull(1) ?: return null,
                    title = expected?.title,
                    year = expected?.year,
                    season = if (isMovie) null else season ?: parts.getOrNull(2)?.toIntOrNull() ?: 1,
                    episode = if (isMovie) null else episode ?: parts.getOrNull(3)?.toIntOrNull() ?: 1,
                )
            }
            else -> null
        }
    }

    private suspend fun tmdbFor(imdb: String, kind: String): String? {
        val key = "$kind:$imdb"
        if (tmdbCache.containsKey(key)) return tmdbCache[key]
        val id = runCatching {
            com.nuvio.app.features.tmdb.TmdbService.ensureTmdbId(imdb, kind)
                ?: BujuuIdLookup.imdbToTmdbViaCinemeta(imdb, kind)
        }.getOrNull()
        tmdbCache[key] = id
        return id
    }

    /** Kitsu → AniList through Kitsu's public mappings (no key needed). */
    private suspend fun kitsuToAnilist(kitsuId: String): String? {
        if (anilistCache.containsKey(kitsuId)) return anilistCache[kitsuId]
        val id = runCatching {
            val text = httpGetText("https://kitsu.io/api/edge/anime/$kitsuId/mappings?page%5Blimit%5D=20")
            val data = (json.parseToJsonElement(text) as? JsonObject)?.get("data") as? JsonArray
            data.orEmpty().firstNotNullOfOrNull { item ->
                val attrs = (item as? JsonObject)?.get("attributes") as? JsonObject ?: return@firstNotNullOfOrNull null
                val site = (attrs["externalSite"] as? JsonPrimitive)?.contentOrNull
                if (site == "anilist/anime") (attrs["externalId"] as? JsonPrimitive)?.contentOrNull else null
            }
        }.getOrNull()
        anilistCache[kitsuId] = id
        return id
    }
}

/** Live matches from mz-kit, kept for two minutes so the Sports tab and taps share one fetch. */
object BujuuMzSports {
    private var cached: List<MzMatchInfo> = emptyList()
    private var cachedAt = 0L

    suspend fun live(nowMs: Long, force: Boolean = false): List<MzMatchInfo> {
        val engine = BujuuMz.engine ?: return emptyList()
        if (!force && cached.isNotEmpty() && nowMs - cachedAt < 120_000) return cached
        val fresh = runCatching { engine.liveMatches() }.getOrDefault(emptyList())
        if (fresh.isNotEmpty() || cached.isEmpty()) {
            cached = fresh
            cachedAt = nowMs
        }
        return cached
    }

    private fun key(value: String): List<String> =
        value.lowercase()
            .replace(Regex("\\b(fc|cf|sc|afc|ac|cd|ud|sk|fk|club|de|the|united|city)\\b"), " ")
            .replace(Regex("[^a-z0-9]+"), " ")
            .split(' ')
            .filter { it.length >= 3 }

    private fun sameTeam(a: String?, b: String): Boolean {
        if (a.isNullOrBlank()) return false
        val x = key(a)
        val y = key(b)
        return x.any { it in y } || y.any { it in x }
    }

    fun find(matches: List<MzMatchInfo>, home: String, away: String, title: String): MzMatchInfo? =
        matches.firstOrNull { m ->
            (sameTeam(m.home, home) && sameTeam(m.away, away)) || (sameTeam(m.home, away) && sameTeam(m.away, home))
        } ?: matches.firstOrNull { m ->
            val t = key(m.title)
            key(home).any { it in t } && key(away).any { it in t }
        } ?: matches.firstOrNull { m -> m.title.equals(title, ignoreCase = true) }
}
