package com.nuvio.app.features.streams

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * BUJUU: decides which stream plays first.
 * Order: audio preference (anime SUB/DUB), then the source order below, Torrentio always last.
 */
object BujuuSourcePreference {
    enum class Audio { SUB, DUB }

    private val _audio = MutableStateFlow(Audio.SUB)
    val audio: StateFlow<Audio> = _audio.asStateFlow()

    fun setAudio(value: Audio) {
        _audio.value = value
    }

    private val providerOrder = listOf(
        "moviebox",
        "vidlink",
        "vidsrc",
        "2embed",
        "animepahe",
        "hianime",
        "kisskh",
    )

    private fun searchable(stream: StreamItem): String = buildString {
        append(stream.addonName).append(' ')
        append(stream.name.orEmpty()).append(' ')
        append(stream.streamLabel).append(' ')
        append(stream.description.orEmpty())
    }.lowercase()

    fun rank(stream: StreamItem): Int {
        val text = searchable(stream)
        val compact = text.replace(" ", "").replace("-", "")
        if ("torrentio" in compact) return 1_000_000
        val providerIndex = providerOrder.indexOfFirst { it in compact }
        val providerRank = if (providerIndex >= 0) providerIndex else providerOrder.size
        val isDub = Regex("\\bdub(bed)?\\b").containsMatchIn(text)
        val audioPenalty = when (_audio.value) {
            Audio.DUB -> if (isDub) 0 else 1
            Audio.SUB -> if (isDub) 1 else 0
        }
        return audioPenalty * 1_000 + providerRank
    }

    fun order(streams: List<StreamItem>): List<StreamItem> =
        streams.withIndex()
            .sortedWith(compareBy({ rank(it.value) }, { it.index }))
            .map { it.value }
}
