package com.nuvio.app.features.streams

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * BUJUU: decides which stream plays first.
 *
 * 1. Wrong title/year results are dropped from autoplay (see [matchesExpected]).
 * 2. Non-English dubs go to the back (anime follows the SUB/DUB choice instead).
 * 3. Then the tested source tiers below; Torrentio always last.
 */
object BujuuSourcePreference {
    enum class Audio { SUB, DUB }

    private val _audio = MutableStateFlow(Audio.SUB)
    val audio: StateFlow<Audio> = _audio.asStateFlow()

    fun setAudio(value: Audio) {
        _audio.value = value
    }

    /** What the user tapped, so results for a different movie can be skipped. */
    data class Expected(val title: String, val year: Int?, val isAnime: Boolean = false)

    @kotlin.concurrent.Volatile
    private var expected: Expected? = null

    fun expectedSnapshot(): Expected? = expected

    fun setExpected(title: String?, year: Int?, isAnime: Boolean = false) {
        expected = title?.takeIf { it.isNotBlank() }?.let { Expected(it, year, isAnime) }
    }

    /** Tier 1: fast, English, asked together and allowed to start playback straight away. */
    val fastTier = listOf(
        // mz-kit's on-phone race (all its sources at once, links already checked).
        "bujuufast",
        "vidlink", "vidsrc", "vidfast", "videasy", "vidlove", "vixsrc", "castle", "cinemacity",
    )

    private val animeScrapers = setOf(
        "animepahe", "hianime", "animekai", "allanime", "anizone", "animetsu", "anikototv",
        "reanime", "animegg", "animeheaven", "kickassanime"
    )

    /** Tier 2: worked in testing but slower or often French audio. */
    private val secondTier = listOf(
        "cineby", "1shows", "xpass", "mapple", "peachify", "playimdb", "netmirror", "showbox",
        "allmovieland", "moonflix", "goated", "movix", "purstream",
        // Anime and K-drama, used when the title is anime or Korean.
        "animepahe", "hianime", "animekai", "allanime", "anizone", "animetsu", "anikototv", "kisskh", "onlykdrama",
    )

    /** Backups: big MKV files, slow to start. */
    private val backupTier = listOf("reanime", "moviesdrive", "4khdhub", "animezey")

    private val nonEnglishMarkers = Regex(
        "\\b(vf|vff|vostfr|french|fran[cç]ais|truefrench|hindi|tamil|telugu|malayalam|kannada|bengali|" +
            "spanish|espa[nñ]ol|latino|castellano|italian|italiano|ita|german|deutsch|portuguese|portugu[eê]s|" +
            "dublado|russian|turkish|t[uü]rk[cç]e|arabic|persian|farsi)\\b",
    )
    private val englishMarkers = Regex("\\b(english|eng|en|original|multi)\\b")

    private fun searchable(stream: StreamItem): String = buildString {
        append(stream.addonName).append(' ')
        append(stream.name.orEmpty()).append(' ')
        append(stream.streamLabel).append(' ')
        append(stream.description.orEmpty()).append(' ')
        append(stream.behaviorHints.filename.orEmpty())
    }.lowercase()

    private fun providerKey(stream: StreamItem): String =
        searchable(stream).replace(" ", "").replace("-", "")

    fun isFastTier(stream: StreamItem): Boolean {
        val compact = providerKey(stream)
        return fastTier.any { it in compact }
    }

    private fun providerRank(stream: StreamItem): Int {
        val compact = providerKey(stream)
        if ("torrentio" in compact) return 1_000_000
        if (expected?.isAnime == false && animeScrapers.any { it in compact }) return 900_000
        fastTier.indexOfFirst { it in compact }.takeIf { it >= 0 }?.let { return it }
        secondTier.indexOfFirst { it in compact }.takeIf { it >= 0 }?.let { return 100 + it }
        backupTier.indexOfFirst { it in compact }.takeIf { it >= 0 }?.let { return 500 + it }
        return 300
    }

    private fun normalize(value: String): String =
        value.lowercase().replace(Regex("[^a-z0-9]+"), " ").trim()

    /**
     * False when the stream clearly names a different film: a release year more than one year
     * off, or a filename/title that shares no main word with what was tapped.
     * Streams that carry no title or year information are kept.
     */
    fun matchesExpected(stream: StreamItem): Boolean {
        val target = expected ?: return true
        val compact = providerKey(stream)
        if (!target.isAnime && animeScrapers.any { it in compact }) {
            return false
        }
        val text = searchable(stream)
        target.year?.let { year ->
            val years = Regex("\\b(19[3-9]\\d|20[0-4]\\d)\\b").findAll(text).map { it.value.toInt() }.toList()
            if (years.isNotEmpty() && years.none { kotlin.math.abs(it - year) <= 1 }) return false
        }
        val textForMatching = (stream.behaviorHints.filename ?: stream.description ?: stream.name.orEmpty()).takeIf { it.isNotBlank() }
        if (textForMatching != null) {
            val words = normalize(target.title).split(' ').filter { it.length >= 3 && it !in stopWords }
            if (words.isNotEmpty()) {
                val haystack = normalize(textForMatching)
                if (words.none { it in haystack }) return false
            }
        }
        return true
    }

    private val stopWords = setOf("the", "and", "for", "with", "from", "part")

    fun rank(stream: StreamItem): Int {
        val text = searchable(stream)
        val wrongTitle = if (matchesExpected(stream)) 0 else 1
        val isDub = Regex("\\bdub(bed)?\\b").containsMatchIn(text)
        val audioPenalty = when (_audio.value) {
            Audio.DUB -> if (isDub) 0 else 1
            Audio.SUB -> if (isDub && !englishMarkers.containsMatchIn(text)) 1 else 0
        }
        val languagePenalty = if (nonEnglishMarkers.containsMatchIn(text) && !englishMarkers.containsMatchIn(text)) 1 else 0
        return wrongTitle * 100_000_000 + languagePenalty * 10_000_000 + audioPenalty * 1_000_000 + providerRank(stream)
    }

    fun order(streams: List<StreamItem>): List<StreamItem> =
        streams.withIndex()
            .sortedWith(compareBy({ rank(it.value) }, { it.index }))
            .map { it.value }

    /** Autoplay only uses streams for the right title. Falls back to all if every one fails the check. */
    fun autoPlayCandidates(streams: List<StreamItem>): List<StreamItem> {
        val ordered = order(streams)
        val good = ordered.filter(::matchesExpected)
        if (expected?.isAnime == false) {
            return good
        }
        return good.ifEmpty { ordered }
    }
}
