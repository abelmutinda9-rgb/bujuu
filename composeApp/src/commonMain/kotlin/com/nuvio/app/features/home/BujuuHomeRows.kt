package com.nuvio.app.features.home

import com.nuvio.app.features.addons.ManagedAddon
import com.nuvio.app.features.addons.enabledAddons

/**
 * BUJUU Home rows: friendly names, a fixed order, "New" rows for this year and genre rows.
 * Order: Trending, New, Top rated, Anime, genres, then anything else.
 */
object BujuuHomeRows {
    const val CINEMETA_ID = "com.linvo.cinemeta"
    const val KITSU_ID = "community.anime.kitsu"

    val movieGenres = listOf(
        "Action", "Comedy", "Horror", "Romance", "Sci-Fi", "Thriller", "Animation",
        "Drama", "Crime", "Adventure", "Family", "Fantasy", "Mystery", "Documentary", "War",
    )

    private data class Named(val title: String, val rank: Int)

    private val named = mapOf(
        "$CINEMETA_ID:movie:top" to Named("Trending Movies", 0),
        "$CINEMETA_ID:series:top" to Named("Trending Shows", 1),
        "$CINEMETA_ID:movie:year" to Named("New Movies", 2),
        "$CINEMETA_ID:series:year" to Named("New Shows", 3),
        "$CINEMETA_ID:movie:imdbRating" to Named("Top Rated Movies", 4),
        "$CINEMETA_ID:series:imdbRating" to Named("Top Rated Shows", 5),
        "$KITSU_ID:anime:kitsu-anime-trending" to Named("Trending Anime", 6),
        "$KITSU_ID:anime:kitsu-anime-airing" to Named("New Anime Episodes", 7),
        "$KITSU_ID:anime:kitsu-anime-popular" to Named("Popular Anime", 8),
        "$KITSU_ID:anime:kitsu-anime-rating" to Named("Top Rated Anime", 9),
    )

    private const val GENRE_RANK = 100
    private const val OTHER_RANK = 1_000

    fun currentYear(): Int {
        val days = kotlin.time.Clock.System.now().toEpochMilliseconds() / 86_400_000.0
        return (1970 + days / 365.2425).toInt()
    }

    fun cinemetaManifestUrl(addons: List<ManagedAddon>): String? =
        addons.enabledAddons().firstOrNull { it.manifest?.id == CINEMETA_ID }?.manifestUrl

    fun isHeroSource(key: String): Boolean =
        key == "$CINEMETA_ID:movie:top" || key == "$CINEMETA_ID:series:top" ||
            key == "$KITSU_ID:anime:kitsu-anime-trending"

    fun arrange(
        addons: List<ManagedAddon>,
        definitions: List<HomeCatalogDefinition>,
    ): List<HomeCatalogDefinition> {
        val extra = mutableListOf<HomeCatalogDefinition>()
        val cinemeta = addons.enabledAddons().firstOrNull { it.manifest?.id == CINEMETA_ID }
        val template = definitions.firstOrNull { it.key == "$CINEMETA_ID:movie:top" }
        if (cinemeta != null && template != null) {
            val year = currentYear().toString()
            listOf("movie", "series").forEach { type ->
                extra += template.copy(
                    key = "$CINEMETA_ID:$type:year",
                    type = type,
                    catalogId = "year",
                    genre = year,
                    supportsPagination = true,
                    descriptorSignature = template.descriptorSignature + "|year=$year",
                )
            }
            movieGenres.forEach { genre ->
                extra += template.copy(
                    key = "$CINEMETA_ID:movie:top:genre=$genre",
                    defaultTitle = "$genre Movies",
                    catalogName = "$genre Movies",
                    genre = genre,
                    descriptorSignature = template.descriptorSignature + "|genre=$genre",
                )
            }
        }
        return (definitions + extra)
            .distinctBy { it.key }
            .map { definition ->
                val name = named[definition.key]
                if (name != null) definition.copy(defaultTitle = name.title, catalogName = name.title) else definition
            }
            .withIndex()
            .sortedWith(compareBy({ rankOf(it.value) }, { it.index }))
            .map { it.value }
    }

    private fun rankOf(definition: HomeCatalogDefinition): Int {
        named[definition.key]?.let { return it.rank }
        if (definition.key.contains(":genre=")) {
            return GENRE_RANK + movieGenres.indexOf(definition.genre).coerceAtLeast(0)
        }
        return OTHER_RANK
    }
}
