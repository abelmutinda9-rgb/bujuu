package com.nuvio.app.features.livetv

import com.nuvio.app.features.addons.httpGetText
import com.nuvio.app.features.sports.bujuuDeviceTimeZoneId
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

enum class LiveCategory(val label: String) {
    Sports("Sports"),
    News("News"),
    Movies("Movies"),
    Kids("Kids"),
    Music("Music"),
    Documentary("Documentary"),
    Religion("Religion"),
    Entertainment("Entertainment"),
    Shopping("Shopping"),
    Weather("Weather"),
}

/** One Live TV channel: a DaddyLive channel (web player) or a free iptv-org stream (BUJUU player). */
@kotlinx.serialization.Serializable
data class LiveChannel(
    val key: String,
    val name: String,
    val logo: String?,
    /** ISO-3166 alpha-2, "AFRICA" for pan-African channels, or null when unknown. */
    val country: String?,
    val category: LiveCategory,
    val daddyId: String? = null,
    val streamUrl: String? = null,
    /** mz-kit channel (merged across MovieBox Live, DaddyLive, HUHU, SS99, PPV); raced on play. */
    val mzRaw: String? = null,
    val sourceCount: Int = 1,
    /** ISO 639-1 language ("en", "fr", ...), or null when unknown. */
    val language: String? = null,
)

data class LiveCountry(val code: String, val name: String, val flag: String)

/** One live match from DaddyLive's daily schedule and the channels carrying it. */
data class LiveEvent(val title: String, val time: String, val channels: List<Pair<String, String>>)

/**
 * BUJUU Live TV.
 *
 * Sources: DaddyLive's 24/7 channel list and daily schedule (played in the web player with
 * BUJUU ad blocking) plus iptv-org's free per-country playlists (played in the BUJUU player).
 * DaddyLive's web address lives in the repo's remote config, so a new address reaches phones
 * without an app update.
 */
object LiveTvRepository {
    private const val REMOTE_CONFIG_URL =
        "https://raw.githubusercontent.com/abelmutinda9-rgb/bujuu/cmp-rewrite/remote/bujuu-live.json"
    private val defaultHosts = listOf("thedaddy.li", "daddylivestream.com", "dlhd.dad")

    private var hosts: List<String>? = null
    private var daddyCache: List<LiveChannel>? = null
    private val countryCache = mutableMapOf<String, List<LiveChannel>>()
    private var scheduleCache: Pair<Long, List<LiveEvent>>? = null

    private val json = Json { ignoreUnknownKeys = true; isLenient = true; encodeDefaults = true }

    /** Load cached channels from local disk for instant Live TV display. */
    fun loadCachedChannels(): List<LiveChannel> {
        val raw = runCatching { LiveTvPlatform.readCachedChannels?.invoke() }.getOrNull() ?: return emptyList()
        return runCatching { json.decodeFromString<List<LiveChannel>>(raw) }.getOrDefault(emptyList())
    }

    /** Save freshly loaded channels to local disk so next launch starts instantly. */
    fun saveCachedChannels(channels: List<LiveChannel>) {
        if (channels.isEmpty()) return
        runCatching {
            val encoded = json.encodeToString(channels)
            LiveTvPlatform.saveCachedChannels?.invoke(encoded)
        }
    }

    val countries = listOf(
        LiveCountry("KE", "Kenya", "🇰🇪"), LiveCountry("UG", "Uganda", "🇺🇬"), LiveCountry("TZ", "Tanzania", "🇹🇿"),
        LiveCountry("RW", "Rwanda", "🇷🇼"), LiveCountry("ET", "Ethiopia", "🇪🇹"), LiveCountry("NG", "Nigeria", "🇳🇬"),
        LiveCountry("GH", "Ghana", "🇬🇭"), LiveCountry("ZA", "South Africa", "🇿🇦"), LiveCountry("EG", "Egypt", "🇪🇬"),
        LiveCountry("GB", "United Kingdom", "🇬🇧"), LiveCountry("US", "United States", "🇺🇸"), LiveCountry("CA", "Canada", "🇨🇦"),
        LiveCountry("IE", "Ireland", "🇮🇪"), LiveCountry("AU", "Australia", "🇦🇺"), LiveCountry("NZ", "New Zealand", "🇳🇿"),
        LiveCountry("IN", "India", "🇮🇳"), LiveCountry("PK", "Pakistan", "🇵🇰"), LiveCountry("AE", "UAE", "🇦🇪"),
        LiveCountry("SA", "Saudi Arabia", "🇸🇦"), LiveCountry("FR", "France", "🇫🇷"), LiveCountry("DE", "Germany", "🇩🇪"),
        LiveCountry("ES", "Spain", "🇪🇸"), LiveCountry("IT", "Italy", "🇮🇹"), LiveCountry("PT", "Portugal", "🇵🇹"),
        LiveCountry("NL", "Netherlands", "🇳🇱"), LiveCountry("PL", "Poland", "🇵🇱"), LiveCountry("BR", "Brazil", "🇧🇷"),
        LiveCountry("MX", "Mexico", "🇲🇽"), LiveCountry("AR", "Argentina", "🇦🇷"),
    )

    private val africanCodes = setOf("KE", "UG", "TZ", "RW", "ET", "NG", "GH", "ZA", "EG", "ZM", "ZW", "MW", "CM", "SN", "CI")

    private val timeZoneCountry = mapOf(
        "Africa/Nairobi" to "KE", "Africa/Kampala" to "UG", "Africa/Dar_es_Salaam" to "TZ", "Africa/Kigali" to "RW",
        "Africa/Addis_Ababa" to "ET", "Africa/Lagos" to "NG", "Africa/Accra" to "GH", "Africa/Johannesburg" to "ZA",
        "Africa/Cairo" to "EG", "Africa/Lusaka" to "ZM", "Africa/Harare" to "ZW", "Africa/Blantyre" to "MW",
        "Africa/Douala" to "CM", "Africa/Dakar" to "SN", "Africa/Abidjan" to "CI",
        "Europe/London" to "GB", "Europe/Dublin" to "IE", "Europe/Paris" to "FR", "Europe/Berlin" to "DE",
        "Europe/Madrid" to "ES", "Europe/Rome" to "IT", "Europe/Lisbon" to "PT", "Europe/Amsterdam" to "NL",
        "Europe/Warsaw" to "PL", "Asia/Kolkata" to "IN", "Asia/Calcutta" to "IN", "Asia/Karachi" to "PK",
        "Asia/Dubai" to "AE", "Asia/Riyadh" to "SA", "Australia/Sydney" to "AU", "Australia/Melbourne" to "AU",
        "Pacific/Auckland" to "NZ", "America/Toronto" to "CA", "America/Vancouver" to "CA",
        "America/Sao_Paulo" to "BR", "America/Mexico_City" to "MX", "America/Argentina/Buenos_Aires" to "AR",
    )

    /** The user's country from the phone's time zone; no GPS and no permission prompt. */
    fun localCountryCode(): String {
        val zone = runCatching { bujuuDeviceTimeZoneId() }.getOrDefault("")
        timeZoneCountry[zone]?.let { return it }
        return when {
            zone.startsWith("America/") -> "US"
            zone.startsWith("Africa/") -> "KE"
            zone.startsWith("Australia/") -> "AU"
            zone.startsWith("Europe/") -> "GB"
            else -> "US"
        }
    }

    fun orderedCountries(): List<LiveCountry> {
        val local = localCountryCode()
        val found = countries.firstOrNull { it.code == local }
        return listOfNotNull(found) + countries.filterNot { it.code == local }
    }

    fun isAfrican(code: String) = code in africanCodes

    suspend fun daddyHosts(): List<String> {
        hosts?.let { return it }
        val remote = runCatching {
            val root = json.parseToJsonElement(httpGetText(REMOTE_CONFIG_URL)).jsonObject
            root["daddyliveHosts"]?.jsonArray?.map { it.jsonPrimitive.content.trim() }?.filter { it.isNotBlank() }
        }.getOrNull()
        val resolved = (remote.orEmpty() + defaultHosts).distinct()
        hosts = resolved
        return resolved
    }

    /** Web player pages for a DaddyLive channel, one per known host, tried in order. */
    suspend fun daddyPlayerUrls(channelId: String): List<String> =
        daddyHosts().map { "https://$it/stream/stream-$channelId.php" }

    private suspend fun fetchFromAnyHost(path: String): String? {
        for (host in daddyHosts()) {
            val text = runCatching { httpGetText("https://$host$path") }.getOrNull()
            if (!text.isNullOrBlank() && "watch.php?id=" in text) return text
        }
        return null
    }

    // ---------------------------------------------------------------- DaddyLive channels

    private val cardRegex = Regex(
        """href="/watch\.php\?id=(\d+)"[\s\S]*?<div class="card__title">([^<]+)</div>""",
    )

    suspend fun daddyChannels(): List<LiveChannel> {
        daddyCache?.let { return it }
        val html = fetchFromAnyHost("/24-7-channels.php") ?: return emptyList()
        val channels = parseDaddyChannels(html)
        if (channels.isNotEmpty()) daddyCache = channels
        return channels
    }

    internal fun parseDaddyChannels(html: String): List<LiveChannel> =
        cardRegex.findAll(html).map { match ->
            val id = match.groupValues[1]
            val name = decodeEntities(match.groupValues[2]).trim()
            LiveChannel(
                key = "dlhd:$id",
                name = name,
                logo = null,
                country = countryFromName(name),
                category = categoryFromName(name),
                daddyId = id,
                language = guessLanguage(name, countryFromName(name)),
            )
        }.distinctBy { it.key }.toList()

    private val countryTokens = listOf(
        "usa" to "US", "us" to "US", "uk" to "GB", "canada" to "CA", "ca" to "CA", "australia" to "AU", "au" to "AU",
        "nz" to "NZ", "new zealand" to "NZ", "ireland" to "IE", "india" to "IN", "pakistan" to "PK", "uae" to "AE",
        "arabia" to "SA", "france" to "FR", "fr" to "FR", "germany" to "DE", "de" to "DE", "deutschland" to "DE",
        "spain" to "ES", "es" to "ES", "españa" to "ES", "italy" to "IT", "it" to "IT", "italia" to "IT",
        "portugal" to "PT", "pt" to "PT", "netherlands" to "NL", "nl" to "NL", "poland" to "PL", "pl" to "PL",
        "brazil" to "BR", "brasil" to "BR", "br" to "BR", "mexico" to "MX", "mx" to "MX", "argentina" to "AR",
        "south africa" to "ZA", "za" to "ZA", "nigeria" to "NG", "kenya" to "KE", "ghana" to "GH", "egypt" to "EG",
        "africa" to "AFRICA",
    )

    internal fun countryFromName(name: String): String? {
        val lower = name.lowercase()
        if (("supersport" in lower && "astro" !in lower) || "dstv" in lower || "canal+ afrique" in lower || "canal+ sport afrique" in lower ||
            "showmax" in lower || "azam" in lower || "startimes" in lower
        ) return "AFRICA"
        val words = lower.replace(Regex("[^a-z0-9ñ+ ]"), " ").split(' ').filter { it.isNotBlank() }
        val joined = words.joinToString(" ")
        countryTokens.filter { ' ' in it.first }.firstOrNull { joined.endsWith(it.first) || " ${it.first} " in " $joined " }
            ?.let { return it.second }
        val last = words.lastOrNull() ?: return null
        countryTokens.firstOrNull { it.first == last }?.let { return it.second }
        return countryTokens.firstOrNull { (token, _) -> token.length > 2 && token in words }?.second
    }

    internal fun categoryFromName(name: String, group: String? = null): LiveCategory {
        val text = (name + " " + group.orEmpty()).lowercase()
        return when {
            listOf(
                "sport", "espn", "bein", "dazn", "eurosport", "tnt sports", "nba", "nfl", "nhl", "mlb", "golf",
                "tennis", "f1", "racing", "fight", "wwe", "ufc", "arena", "premier", "laliga", "liga", "cricket",
                "fox soccer", "bt sport", "setanta", "polsat", "movistar", "eleven", "willow", "ptv sports", "event",
            ).any { it in text } -> LiveCategory.Sports
            listOf("news", "cnn", "bbc world", "al jazeera", "aljazeera", "cnbc", "bloomberg", "msnbc", "france 24",
                "euronews", "dw", "ntv", "citizen", "sky news", "fox business").any { it in text } -> LiveCategory.News
            listOf("movie", "cinema", "cinemax", "hbo", "showtime", "starz", "film", "amc", "tcm", "fx", "paramount",
                "mgm", "epix", "sundance").any { it in text } -> LiveCategory.Movies
            listOf("kids", "cartoon", "disney", "nick", "boomerang", "baby", "junior", "pbs kids", "toon",
                "animation").any { it in text } -> LiveCategory.Kids
            listOf("music", "mtv", "vh1", "trace", "bet jams", "cmt", "hits", "radio").any { it in text } -> LiveCategory.Music
            listOf("documentary", "discovery", "nat geo", "national geographic", "history", "animal planet",
                "science", "nature", "investigation").any { it in text } -> LiveCategory.Documentary
            listOf("religio", "church", "gospel", "christian", "catholic", "islam", "quran", "faith", "god tv",
                "tbn", "daystar", "ewtn", "emmanuel", "worship", "prayer", "bible").any { it in text } -> LiveCategory.Religion
            listOf("shop", "qvc", "hsn", "teleshop", "jewelry").any { it in text } -> LiveCategory.Shopping
            listOf("weather", "meteo", "accuweather").any { it in text } -> LiveCategory.Weather
            else -> LiveCategory.Entertainment
        }
    }

    // ---------------------------------------------------------------- iptv-org per country

    private val logoRegex = Regex("""tvg-logo="([^"]*)"""")
    private val groupRegex = Regex("""group-title="([^"]*)"""")
    private val bracketRegex = Regex("""\[[^\]]*\]|\([^)]*\)""")

    private var customChannelsCache: List<LiveChannel>? = null

    suspend fun remoteCustomChannels(): List<LiveChannel> {
        customChannelsCache?.let { return it }
        val loaded = runCatching {
            val raw = httpGetText(REMOTE_CONFIG_URL)
            val root = json.parseToJsonElement(raw).jsonObject
            root["customChannels"]?.jsonArray?.mapNotNull { el ->
                runCatching { json.decodeFromJsonElement(LiveChannel.serializer(), el) }.getOrNull()
            }.orEmpty()
        }.getOrDefault(emptyList())
        if (loaded.isNotEmpty()) customChannelsCache = loaded
        return loaded
    }

    suspend fun countryChannels(code: String): List<LiveChannel> {
        countryCache[code]?.let { return it }
        val text = runCatching {
            httpGetText("https://iptv-org.github.io/iptv/countries/${code.lowercase()}.m3u")
        }.getOrNull() ?: return emptyList()
        val parsed = parseM3u(text, code)
        if (parsed.isNotEmpty()) countryCache[code] = parsed
        return parsed
    }

    internal fun parseM3u(text: String, country: String?): List<LiveChannel> {
        val out = mutableListOf<LiveChannel>()
        var info: String? = null
        text.lineSequence().forEach { raw ->
            val line = raw.trim()
            when {
                line.startsWith("#EXTINF", ignoreCase = true) -> info = line
                line.isEmpty() || line.startsWith("#") -> Unit
                else -> {
                    val meta = info ?: return@forEach
                    info = null
                    if (!line.startsWith("http")) return@forEach
                    val rawName = meta.substringAfterLast(',').trim()
                    if (rawName.contains("[Geo-blocked]", true)) return@forEach
                    val name = rawName
                        .replace("[Not 24/7]", "", ignoreCase = true)
                        .replace("[Geo-blocked]", "", ignoreCase = true)
                        .replace(bracketRegex, "")
                        .replace(Regex("\\s+"), " ")
                        .trim()
                        .ifBlank { rawName }
                    val group = groupRegex.find(meta)?.groupValues?.get(1)
                    out += LiveChannel(
                        key = "iptv:${line.hashCode()}",
                        name = name,
                        logo = logoRegex.find(meta)?.groupValues?.get(1)?.takeIf { it.isNotBlank() },
                        country = country,
                        category = categoryFromName(name, group),
                        streamUrl = line,
                        language = guessLanguage(name, country),
                    )
                }
            }
        }
        return out.distinctBy { it.name.lowercase() }
    }

    /** Channels for one country: DaddyLive local + (for Africa) pan-African, then free local channels. */
    suspend fun channelsFor(code: String): List<LiveChannel> = coroutineScope {
        val daddy = async { runCatching { daddyChannels() }.getOrDefault(emptyList()) }
        val free = async { runCatching { countryChannels(code) }.getOrDefault(emptyList()) }
        val all = daddy.await()
        val local = all.filter { it.country == code || (isAfrican(code) && it.country == "AFRICA") }
        local + free.await()
    }

    /** Every DaddyLive channel, for the "All countries" chip. */
    suspend fun allChannels(): List<LiveChannel> = daddyChannels()

    // ---------------------------------------------------------------- mz-kit + BUJUU sources together

    private fun mzCategory(value: String): LiveCategory = when (value.lowercase()) {
        "sports" -> LiveCategory.Sports
        "news" -> LiveCategory.News
        "movies" -> LiveCategory.Movies
        "kids" -> LiveCategory.Kids
        "music" -> LiveCategory.Music
        "documentary" -> LiveCategory.Documentary
        "religion", "religious" -> LiveCategory.Religion
        "shop", "shopping" -> LiveCategory.Shopping
        "weather" -> LiveCategory.Weather
        else -> LiveCategory.Entertainment
    }

    private fun fromMz(c: com.nuvio.app.features.mzkit.MzChannelInfo) = LiveChannel(
        key = "mz:${c.key}",
        name = c.name,
        logo = c.logo,
        country = c.country,
        category = mzCategory(c.category),
        daddyId = c.daddyId,
        mzRaw = c.raw,
        sourceCount = c.sourceCount,
        language = c.language ?: guessLanguage(c.name, c.country),
    )

    private fun nameKey(name: String) = name.lowercase().replace(Regex("[^a-z0-9]+"), "")

    /**
     * mz-kit's merged channels first (every live source raced on play), then BUJUU's own
     * DaddyLive list and iptv-org country playlists for anything mz-kit doesn't carry.
     * [code] null means every country.
     */
    suspend fun channelsWithMz(code: String?): List<LiveChannel> = coroutineScope {
        val engine = com.nuvio.app.features.mzkit.BujuuMz.engine
        val mz = async {
            if (engine == null) emptyList()
            else kotlinx.coroutines.withTimeoutOrNull(6_000L) {
                runCatching {
                    val primary = engine.channels(code)
                    val extra = if (code != null && isAfrican(code)) {
                        engine.channels(null).filter { it.country == null && it.name.contains("africa", ignoreCase = true) }
                    } else {
                        emptyList()
                    }
                    (primary + extra).map(::fromMz)
                }.getOrDefault(emptyList())
            }.orEmpty()
        }
        val custom = async {
            kotlinx.coroutines.withTimeoutOrNull(4_000L) {
                val list = remoteCustomChannels()
                if (code == null) list else list.filter { it.country == code || it.country == null }
            }.orEmpty()
        }
        val own = async {
            kotlinx.coroutines.withTimeoutOrNull(6_000L) {
                runCatching { if (code == null) allChannels() else channelsFor(code) }.getOrDefault(emptyList())
            }.orEmpty()
        }
        val candidates = custom.await() + mz.await() + own.await()
        val seen = mutableSetOf<String>()
        candidates.filter { seen.add(nameKey(it.name)) }.distinctBy { it.key }
    }

    // ---------------------------------------------------------------- Daily schedule

    private val eventTitleRegex = Regex("""<span class="schedule__eventTitle">([^<]+)</span>""")
    private val eventTimeRegex = Regex("""data-time="([^"]+)"""")
    private val eventChannelRegex = Regex("""href="/watch\.php\?id=(\d+)"[^>]*title="([^"]*)"""")

    suspend fun schedule(nowMs: Long): List<LiveEvent> {
        scheduleCache?.let { (at, events) -> if (nowMs - at < 10 * 60_000L) return events }
        val html = fetchFromAnyHost("/index.php") ?: return emptyList()
        val events = parseSchedule(html)
        if (events.isNotEmpty()) scheduleCache = nowMs to events
        return events
    }

    internal fun parseSchedule(html: String): List<LiveEvent> =
        html.split("class=\"schedule__event\"").drop(1).mapNotNull { block ->
            val title = eventTitleRegex.find(block)?.groupValues?.get(1)?.let(::decodeEntities)?.trim()
                ?: return@mapNotNull null
            val channels = eventChannelRegex.findAll(block)
                .map { it.groupValues[1] to decodeEntities(it.groupValues[2]) }
                .distinctBy { it.first }
                .toList()
            if (channels.isEmpty()) return@mapNotNull null
            LiveEvent(title, eventTimeRegex.find(block)?.groupValues?.get(1).orEmpty(), channels)
        }

    private fun normalizeTeam(value: String): List<String> =
        value.lowercase()
            .replace(Regex("[^a-z0-9 ]"), " ")
            .split(' ')
            .filter { it.length >= 3 && it !in teamStopWords }

    private val teamStopWords = setOf("the", "club", "united", "city", "fc", "sc", "afc", "cf", "real", "and", "de", "of")

    /** Finds the schedule entry for a match: both team names (one main word each) in the title. */
    fun findEvent(events: List<LiveEvent>, home: String, away: String): LiveEvent? {
        val homeWords = normalizeTeam(home).ifEmpty { listOf(home.lowercase()) }
        val awayWords = normalizeTeam(away).ifEmpty { listOf(away.lowercase()) }
        return events.firstOrNull { event ->
            val title = event.title.lowercase()
            homeWords.any { it in title } && awayWords.any { it in title }
        }
    }

    // ---------------------------------------------------------------- Language

    private val countryLanguage = mapOf(
        "GB" to "en", "US" to "en", "CA" to "en", "AU" to "en", "NZ" to "en", "IE" to "en", "KE" to "en",
        "UG" to "en", "NG" to "en", "GH" to "en", "ZA" to "en", "ZM" to "en", "ZW" to "en", "MW" to "en",
        "RW" to "en", "AFRICA" to "en", "IN" to "en", "PK" to "en", "TZ" to "sw", "ET" to "am",
        "FR" to "fr", "SN" to "fr", "CI" to "fr", "CM" to "fr", "DE" to "de", "ES" to "es", "MX" to "es",
        "AR" to "es", "IT" to "it", "PT" to "pt", "BR" to "pt", "NL" to "nl", "PL" to "pl",
        "SA" to "ar", "AE" to "ar", "EG" to "ar",
    )

    private val nameLanguage = listOf(
        "arabic" to "ar", "arab" to "ar", "عرب" to "ar", "espanol" to "es", "español" to "es", "deportes" to "es",
        "latino" to "es", "francais" to "fr", "français" to "fr", "deutsch" to "de", "italia" to "it",
        "portugu" to "pt", "brasil" to "pt", "polsat" to "pl", "turk" to "tr", "hindi" to "hi", "urdu" to "ur",
        "swahili" to "sw", "russia" to "ru", "greek" to "el", "romania" to "ro", "serbia" to "sr", "croatia" to "hr",
    )

    /** Best guess of a channel's language from its name and country (names can mislead; it's a hint). */
    fun guessLanguage(name: String, country: String?): String? {
        val lower = name.lowercase()
        nameLanguage.firstOrNull { it.first in lower }?.let { return it.second }
        return country?.let { countryLanguage[it.uppercase()] }
    }

    private val languageNames = mapOf(
        "en" to "English", "fr" to "French", "de" to "German", "es" to "Spanish", "it" to "Italian",
        "pt" to "Portuguese", "nl" to "Dutch", "pl" to "Polish", "ar" to "Arabic", "sw" to "Swahili",
        "am" to "Amharic", "tr" to "Turkish", "hi" to "Hindi", "ur" to "Urdu", "ru" to "Russian",
        "el" to "Greek", "ro" to "Romanian", "sr" to "Serbian", "hr" to "Croatian",
    )

    fun languageName(code: String?): String? = code?.let { languageNames[it.lowercase()] ?: it.uppercase() }

    fun countryName(code: String): String = countries.firstOrNull { it.code == code }?.name ?: code

    private fun decodeEntities(value: String): String = value
        .replace("&amp;", "&").replace("&#039;", "'").replace("&#39;", "'")
        .replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">")
}

/** Persists Live TV favourites; the platform sets [store] at startup. */
object LiveTvFavorites {
    interface Store {
        fun load(): Set<String>
        fun save(keys: Set<String>)
    }

    var store: Store? = null
}

/** Opens a web page player (DaddyLive) with BUJUU ad blocking. The Android app sets [open]. */
object BujuuWebPlayer {
    /** urls are tried in order: when one fails to load the next one opens. */
    var open: ((urls: List<String>, title: String) -> Unit)? = null
}
