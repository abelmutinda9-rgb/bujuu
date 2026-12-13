package com.nuvio.app.features.sports

import com.nuvio.app.features.addons.httpGetText
import com.nuvio.app.features.player.PlayerLaunch
import com.nuvio.app.features.profiles.ProfileRepository

/** One 24/7 sports channel stream. */
internal data class SportsChannel(
    val name: String,
    val baseName: String,
    val quality: String?,
    val logo: String?,
    val url: String,
)

/** Channels with the same name but different qualities. */
internal data class SportsChannelGroup(
    val name: String,
    val logo: String?,
    val streams: List<SportsChannel>,
)

/**
 * BUJUU 24/7 sports channels, from the public iptv-org sports list
 * (free-to-air and publicly available streams).
 */
internal object SportsChannelsRepository {
    private const val PLAYLIST_URL = "https://iptv-org.github.io/iptv/categories/sports.m3u"
    private var cache: List<SportsChannelGroup>? = null
    private val qualityRegex = Regex("""\((\d{3,4}p)\)""")
    private val bracketRegex = Regex("""\[[^\]]*\]|\([^)]*\)""")
    private val logoRegex = Regex("""tvg-logo="([^"]*)"""")
    private val spaceRegex = Regex("""\s+""")

    suspend fun load(): List<SportsChannelGroup> {
        cache?.let { return it }
        val text = runCatching { httpGetText(PLAYLIST_URL) }.getOrNull() ?: return emptyList()
        val groups = parse(text)
        if (groups.isNotEmpty()) cache = groups
        return groups
    }

    internal fun parse(text: String): List<SportsChannelGroup> {
        val channels = mutableListOf<SportsChannel>()
        var pendingInfo: String? = null
        text.lineSequence().forEach { raw ->
            val line = raw.trim()
            if (line.startsWith("#EXTINF", ignoreCase = true)) {
                pendingInfo = line
                return@forEach
            }
            if (line.isEmpty() || line.startsWith("#")) return@forEach
            val info = pendingInfo ?: return@forEach
            pendingInfo = null
            if (!line.startsWith("http")) return@forEach
            val name = info.substringAfterLast(',').trim()
            if (name.isBlank()) return@forEach
            // Skip streams the list marks as blocked or not 24/7.
            if (name.contains("[Geo-blocked]", true) || name.contains("[Not 24/7]", true)) return@forEach
            val logo = logoRegex.find(info)?.groupValues?.get(1)?.takeIf { it.isNotBlank() }
            val quality = qualityRegex.find(name)?.groupValues?.get(1)
            val base = name.replace(bracketRegex, "").replace(spaceRegex, " ").trim().ifBlank { name }
            channels += SportsChannel(name, base, quality, logo, line)
        }
        return channels
            .groupBy { it.baseName.lowercase() }
            .map { (_, list) ->
                val sorted = list.sortedByDescending { it.quality?.removeSuffix("p")?.toIntOrNull() ?: 0 }
                SportsChannelGroup(sorted.first().baseName, sorted.firstNotNullOfOrNull { it.logo }, sorted)
            }
            .sortedBy { it.name.lowercase() }
    }
}

/** Opens live streams in the BUJUU player. The app shell sets [open]. */
object BujuuLivePlayer {
    var open: ((PlayerLaunch) -> Unit)? = null

    internal fun play(channel: SportsChannel, groupName: String, logo: String?) {
        val launch = PlayerLaunch(
            profileId = ProfileRepository.activeProfileId,
            title = groupName,
            sourceUrl = channel.url,
            poster = logo,
            streamTitle = channel.name,
            streamSubtitle = channel.quality,
            providerName = "BUJUU Sports",
            contentType = "tv",
            videoId = "bujuu-live:${channel.url.hashCode()}",
            parentMetaId = "bujuu-live:${groupName.lowercase()}",
            parentMetaType = "tv",
        )
        open?.invoke(launch)
    }
}

/** Schedules a "match is starting" notification. Returns false if it could not be scheduled. */
internal expect suspend fun bujuuScheduleMatchAlert(id: String, title: String, body: String, startIso: String): Boolean

/** Cancels a scheduled match alert. */
internal expect suspend fun bujuuCancelMatchAlert(id: String)
