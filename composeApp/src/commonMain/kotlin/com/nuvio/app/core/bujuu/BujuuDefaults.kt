package com.nuvio.app.core.bujuu

import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.plugins.AddPluginRepositoryResult
import com.nuvio.app.features.plugins.PluginRepository

/**
 * BUJUU ships ready to watch: catalogs, posters, subtitles and stream sources are installed
 * automatically on first launch, because the app has no settings screens.
 */
object BujuuDefaults {
    const val TAGLINE = "stream, watch and enjoy."

    private val addonUrls = listOf(
        // Movie and show catalogs, posters, backdrops, episode lists.
        "https://v3-cinemeta.strem.io/manifest.json",
        // Anime catalogs and posters.
        "https://anime-kitsu.strem.fun/manifest.json",
        // English subtitles.
        "https://opensubtitles-v3.strem.io/manifest.json",
    )

    /** Community source pack: MovieBox, VidLink, VidSrc, AnimePahe, HiAnime, Kisskh and more. */
    private const val PLUGIN_REPO_URL =
        "https://raw.githubusercontent.com/NuvioPlugin/All-in-One-Nuvio/main/manifest.json"

    /**
     * Sources turned off after testing (Dec 2026): Torrentio (magnets only), MovieBox (returns the
     * same 22-second ad for every title), TopCartoons (unrelated cartoons), UHDMovies (web pages,
     * not video), MovieBlast, DesiFlix, Dahmermovies and VidRock (dead, blocked or wrong language).
     */
    private val disabledScraperIds = setOf(
        "torrentio",
        "moviebox",
        "topcartoons",
        "uhdmovies",
        "movieblast",
        "desiflix",
        "dahmermovies",
        "dahmermovies-tv",
        "vidrock",
    )

    private fun applyDisabledSources() {
        PluginRepository.uiState.value.scrapers
            .filter { s -> s.enabled && disabledScraperIds.any { s.id.endsWith(":$it", ignoreCase = true) || s.id.equals(it, ignoreCase = true) } }
            .forEach { PluginRepository.toggleScraper(it.id, false) }
    }

    private var seeded = false

    /** Runs on every launch until catalogs and the source pack are both installed (retries if offline). */
    suspend fun seed(): Boolean {
        if (seeded) return true
        var complete = true
        runCatching {
            AddonRepository.initialize()
            val installed = AddonRepository.uiState.value.addons.map { it.manifestUrl }.toSet()
            addonUrls.filterNot { it in installed }.forEach { url ->
                runCatching { AddonRepository.addAddon(url) }.onFailure { complete = false }
            }
        }.onFailure { complete = false }
        if (AppFeaturePolicy.pluginsEnabled) {
            runCatching {
                PluginRepository.initialize()
                if (PluginRepository.uiState.value.repositories.isEmpty()) {
                    val result = PluginRepository.addRepository(PLUGIN_REPO_URL)
                    if (result !is AddPluginRepositoryResult.Success) {
                        complete = false
                    }
                }
                // Applied on every launch so phones that installed an older BUJUU also lose them.
                applyDisabledSources()
            }.onFailure { complete = false }
        }
        seeded = complete
        return complete
    }
}
