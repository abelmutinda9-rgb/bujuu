package com.nuvio.app.features.tmdb

import com.nuvio.app.features.addons.httpGetText
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * BUJUU: finds TMDB IDs without a TMDB API key.
 * Cinemeta's meta includes `moviedb_id`; the Kitsu addon's meta includes `imdb_id`.
 */
internal object BujuuIdLookup {
    private val json = Json { ignoreUnknownKeys = true }

    private suspend fun meta(url: String): JsonObject? = runCatching {
        json.parseToJsonElement(httpGetText(url)) as? JsonObject
    }.getOrNull()?.get("meta") as? JsonObject

    suspend fun imdbToTmdbViaCinemeta(imdbId: String, normalizedType: String): String? {
        val types = when (normalizedType) {
            "movie" -> listOf("movie", "series")
            "tv" -> listOf("series", "movie")
            else -> listOf("movie", "series")
        }
        for (type in types) {
            val m = meta("https://v3-cinemeta.strem.io/meta/$type/$imdbId.json") ?: continue
            val raw = m["moviedb_id"] as? JsonPrimitive ?: continue
            val id = raw.intOrNull ?: raw.contentOrNull?.trim()?.toIntOrNull()
            if (id != null && id > 0) return id.toString()
        }
        return null
    }

    suspend fun kitsuToImdb(kitsuId: String): String? {
        if (kitsuId.isBlank()) return null
        for (type in listOf("series", "movie")) {
            val m = meta("https://anime-kitsu.strem.fun/meta/$type/kitsu:$kitsuId.json") ?: continue
            val imdb = (m["imdb_id"] as? JsonPrimitive)?.contentOrNull?.trim()
            if (!imdb.isNullOrBlank() && imdb.startsWith("tt")) return imdb
        }
        return null
    }
}
