package com.nuvio.app.features.sports

import com.nuvio.app.features.addons.httpGetText
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** The device time zone id, used to guess the user's country without asking. */
internal expect fun bujuuDeviceTimeZoneId(): String

internal data class SportsLeague(
    val label: String,
    /** ESPN sport/league path, for example `soccer/eng.1`. */
    val path: String,
    val isLocal: Boolean = false,
)

internal data class SportsSide(
    val name: String,
    val logo: String?,
    val score: String?,
)

internal enum class SportsMatchState { Upcoming, Live, Finished }

internal data class SportsMatch(
    val id: String,
    val league: SportsLeague,
    val title: String,
    val home: SportsSide?,
    val away: SportsSide?,
    val state: SportsMatchState,
    val statusText: String,
    val dateIso: String,
)

/**
 * BUJUU Sports: live scores, fixtures and results from ESPN's public scoreboard feed.
 * Local leagues are picked from the device time zone and shown first.
 */
internal object SportsRepository {
    private const val BASE = "https://site.api.espn.com/apis/site/v2/sports/"
    private val json = Json { ignoreUnknownKeys = true }

    val globalLeagues: List<SportsLeague> = listOf(
        SportsLeague("Premier League", "soccer/eng.1"),
        SportsLeague("Champions League", "soccer/uefa.champions"),
        SportsLeague("La Liga", "soccer/esp.1"),
        SportsLeague("Serie A", "soccer/ita.1"),
        SportsLeague("Bundesliga", "soccer/ger.1"),
        SportsLeague("Ligue 1", "soccer/fra.1"),
        SportsLeague("Europa League", "soccer/uefa.europa"),
        SportsLeague("Conference League", "soccer/uefa.europa.conf"),
        SportsLeague("Championship", "soccer/eng.2"),
        SportsLeague("FA Cup", "soccer/eng.fa"),
        SportsLeague("Carabao Cup", "soccer/eng.league_cup"),
        SportsLeague("Eredivisie", "soccer/ned.1"),
        SportsLeague("Liga Portugal", "soccer/por.1"),
        SportsLeague("Saudi Pro League", "soccer/ksa.1"),
        SportsLeague("Süper Lig", "soccer/tur.1"),
        SportsLeague("Scottish Premiership", "soccer/sco.1"),
        SportsLeague("MLS", "soccer/usa.1"),
        SportsLeague("Liga MX", "soccer/mex.1"),
        SportsLeague("Brasileirão", "soccer/bra.1"),
        SportsLeague("Argentine Primera", "soccer/arg.1"),
        SportsLeague("Copa Libertadores", "soccer/conmebol.libertadores"),
        SportsLeague("CAF Champions League", "soccer/caf.champions"),
        SportsLeague("AFCON", "soccer/caf.nations"),
        SportsLeague("World Cup", "soccer/fifa.world"),
        SportsLeague("Club World Cup", "soccer/fifa.cwc"),
        SportsLeague("NBA", "basketball/nba"),
        SportsLeague("WNBA", "basketball/wnba"),
        SportsLeague("College Basketball", "basketball/mens-college-basketball"),
        SportsLeague("NFL", "football/nfl"),
        SportsLeague("College Football", "football/college-football"),
        SportsLeague("NHL", "hockey/nhl"),
        SportsLeague("MLB", "baseball/mlb"),
        SportsLeague("F1", "racing/f1"),
        SportsLeague("UFC", "mma/ufc"),
        SportsLeague("Tennis", "tennis/atp"),
    )

    private val localByTimeZone: Map<String, List<Pair<String, String>>> = mapOf(
        "Africa/Nairobi" to listOf(
            "Kenyan Premier League" to "soccer/ken.1",
            "World Cup Qualifying (CAF)" to "soccer/fifa.worldq.caf",
            "AFCON" to "soccer/caf.nations",
        ),
        "Africa/Kampala" to listOf("Ugandan Premier League" to "soccer/uga.1", "AFCON" to "soccer/caf.nations"),
        "Africa/Lagos" to listOf("Nigerian League" to "soccer/nga.1", "AFCON" to "soccer/caf.nations"),
        "Africa/Accra" to listOf("Ghanaian Premier League" to "soccer/gha.1", "AFCON" to "soccer/caf.nations"),
        "Africa/Johannesburg" to listOf("South African Premiership" to "soccer/rsa.1", "AFCON" to "soccer/caf.nations"),
        "Europe/London" to listOf("Premier League" to "soccer/eng.1"),
        "Europe/Madrid" to listOf("La Liga" to "soccer/esp.1"),
        "Europe/Rome" to listOf("Serie A" to "soccer/ita.1"),
        "Europe/Berlin" to listOf("Bundesliga" to "soccer/ger.1"),
        "Europe/Paris" to listOf("Ligue 1" to "soccer/fra.1"),
        "Asia/Kolkata" to listOf("Indian Super League" to "soccer/ind.1"),
    )

    fun localLeagues(timeZoneId: String = runCatching { bujuuDeviceTimeZoneId() }.getOrDefault("")): List<SportsLeague> {
        val exact = localByTimeZone[timeZoneId]
        val fallback = when {
            exact != null -> exact
            timeZoneId.startsWith("America/") -> listOf("MLS" to "soccer/usa.1")
            timeZoneId.startsWith("Africa/") -> listOf("AFCON" to "soccer/caf.nations")
            else -> emptyList()
        }
        return fallback.map { (label, path) -> SportsLeague(label, path, isLocal = true) }
    }

    fun countryLabel(timeZoneId: String = runCatching { bujuuDeviceTimeZoneId() }.getOrDefault("")): String? = when (timeZoneId) {
        "Africa/Nairobi" -> "Kenya"
        "Africa/Kampala" -> "Uganda"
        "Africa/Lagos" -> "Nigeria"
        "Africa/Accra" -> "Ghana"
        "Africa/Johannesburg" -> "South Africa"
        "Europe/London" -> "United Kingdom"
        "Asia/Kolkata" -> "India"
        else -> null
    }

    /** Local leagues first, then the global ones, without duplicates. */
    fun allLeagues(): List<SportsLeague> {
        val local = localLeagues()
        val localPaths = local.map { it.path }.toSet()
        return local + globalLeagues.filterNot { it.path in localPaths }
    }

    suspend fun loadAll(leagues: List<SportsLeague>): List<SportsMatch> = coroutineScope {
        leagues.map { league -> async { runCatching { load(league) }.getOrDefault(emptyList()) } }
            .awaitAll()
            .flatten()
    }

    suspend fun load(league: SportsLeague): List<SportsMatch> {
        val root = json.parseToJsonElement(httpGetText(BASE + league.path + "/scoreboard")).obj() ?: return emptyList()
        return root.arr("events").mapNotNull { parseEvent(league, it.obj() ?: return@mapNotNull null) }
    }

    private fun parseEvent(league: SportsLeague, event: JsonObject): SportsMatch? {
        val id = event.str("id") ?: return null
        val statusType = event.obj("status")?.obj("type")
        val state = when (statusType?.str("state")) {
            "in" -> SportsMatchState.Live
            "post" -> SportsMatchState.Finished
            else -> SportsMatchState.Upcoming
        }
        val competitors = event.arr("competitions").firstOrNull()?.obj()?.arr("competitors").orEmpty()
        val sides = competitors.mapNotNull { it.obj() }
        var home: SportsSide? = null
        var away: SportsSide? = null
        if (sides.size == 2) {
            val parsed = sides.map { side ->
                val who = side.obj("team") ?: side.obj("athlete")
                val logo = who?.str("logo")?.takeIf { it.isNotBlank() }
                    ?: who?.obj("flag")?.str("href")
                SportsSide(
                    name = who?.str("displayName") ?: who?.str("shortDisplayName") ?: "TBD",
                    logo = logo,
                    score = side.str("score")?.takeIf { state != SportsMatchState.Upcoming },
                ) to side.str("homeAway")
            }
            home = parsed.firstOrNull { it.second == "home" }?.first ?: parsed[0].first
            away = parsed.firstOrNull { it.second == "away" }?.first ?: parsed[1].first
        }
        val status = when (state) {
            SportsMatchState.Live -> event.obj("status")?.str("displayClock")?.takeIf { it.isNotBlank() && it != "0'" }
                ?: statusType?.str("shortDetail") ?: "LIVE"
            else -> statusType?.str("shortDetail") ?: ""
        }
        return SportsMatch(
            id = id,
            league = league,
            title = event.str("name") ?: event.str("shortName") ?: league.label,
            home = home,
            away = away,
            state = state,
            statusText = status,
            dateIso = event.str("date") ?: "",
        )
    }

    private fun JsonElement.obj(): JsonObject? = this as? JsonObject
    private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
    private fun JsonObject.arr(key: String): List<JsonElement> = (this[key] as? JsonArray)?.toList().orEmpty()
    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
}
