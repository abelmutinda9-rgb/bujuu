package com.nuvio.app.features.downloads

import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.features.debrid.DirectDebridPlayableResult
import com.nuvio.app.features.debrid.DirectDebridPlaybackResolver
import com.nuvio.app.features.player.PlayerStreamsRepository
import com.nuvio.app.features.streams.BujuuSourcePreference
import com.nuvio.app.features.streams.StreamItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex

/** BUJUU: one-tap downloads from the title page, without showing a source list. */
enum class BujuuDownloadQuality(val label: String, val height: Int, val gbPerHour: Double) {
    Q1080("1080p", 1080, 1.6),
    Q720("720p", 720, 0.8),
    Q480("480p", 480, 0.4),
}

data class BujuuDownloadTarget(
    val contentType: String,
    val videoId: String,
    val parentMetaId: String,
    val parentMetaType: String,
    val title: String,
    val logo: String?,
    val poster: String?,
    val background: String?,
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
    val episodeTitle: String? = null,
    val episodeThumbnail: String? = null,
)

object BujuuDownloads {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lookupLock = Mutex()

    /** Queues the targets one after another; leaving the screen does not stop them. */
    fun enqueue(targets: List<BujuuDownloadTarget>, quality: BujuuDownloadQuality) {
        if (targets.isEmpty()) return
        scope.launch {
            var started = 0
            for (target in targets) {
                if (downloadOne(target, quality)) started++
            }
            NuvioToastController.show(
                if (started > 0) "Downloading $started ${if (started == 1) "item" else "items"}"
                else "Couldn't find a downloadable copy right now",
            )
        }
    }

    private suspend fun downloadOne(target: BujuuDownloadTarget, quality: BujuuDownloadQuality): Boolean {
        lookupLock.lock()
        try {
            for (stream in findCandidates(target, quality)) {
                val playable = preparePlayable(stream, target) ?: continue
                val result = DownloadsRepository.enqueueFromStream(
                    contentType = target.contentType,
                    videoId = target.videoId,
                    parentMetaId = target.parentMetaId,
                    parentMetaType = target.parentMetaType,
                    title = target.title,
                    logo = target.logo,
                    poster = target.poster,
                    background = target.background,
                    seasonNumber = target.seasonNumber,
                    episodeNumber = target.episodeNumber,
                    episodeTitle = target.episodeTitle,
                    episodeThumbnail = target.episodeThumbnail,
                    stream = playable,
                )
                if (result == DownloadEnqueueResult.Started || result == DownloadEnqueueResult.Replaced) {
                    return true
                }
            }
            return false
        } finally {
            lookupLock.unlock()
        }
    }

    private suspend fun preparePlayable(stream: StreamItem, target: BujuuDownloadTarget): StreamItem? {
        if (stream.needsServerPreparation) return null
        return try {
            if (DirectDebridPlaybackResolver.shouldResolveToPlayableStream(stream)) {
                val resolved = DirectDebridPlaybackResolver.resolveToPlayableStream(
                    stream = stream,
                    season = target.seasonNumber,
                    episode = target.episodeNumber,
                )
                (resolved as? DirectDebridPlayableResult.Success)?.stream
            } else {
                stream.takeIf { !it.playableDirectUrl.isNullOrBlank() }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            null
        }
    }

    private suspend fun findCandidates(
        target: BujuuDownloadTarget,
        quality: BujuuDownloadQuality,
    ): List<StreamItem> {
        PlayerStreamsRepository.loadEpisodeStreams(
            type = target.contentType,
            videoId = target.videoId,
            season = target.seasonNumber,
            episode = target.episodeNumber,
            parentMetaId = target.parentMetaId,
        )
        // Wait up to 30 s, stopping early once loading ends or a matching copy shows up.
        var waited = 0L
        delay(500)
        while (waited < 30_000L) {
            val state = PlayerStreamsRepository.episodeStreamsState.value
            val streams = state.groups.flatMap { it.streams }
            if (!state.isAnyLoading && waited >= 1_000L) break
            if (streams.any { heightOf(it) == quality.height && !it.playableDirectUrl.isNullOrBlank() }) break
            delay(500)
            waited += 500
        }
        val streams = PlayerStreamsRepository.episodeStreamsState.value.groups
            .flatMap { it.streams }
            .filterNot { it.needsServerPreparation }
        return BujuuSourcePreference.order(streams)
            .withIndex()
            .sortedWith(compareBy({ qualityDistance(heightOf(it.value), quality.height) }, { it.index }))
            .map { it.value }
    }

    private fun qualityDistance(height: Int?, wanted: Int): Int = when {
        height == null -> 5_000
        height == wanted -> 0
        height < wanted -> wanted - height // a smaller copy beats a bigger one
        else -> 2_000 + (height - wanted)
    }

    internal fun heightOf(stream: StreamItem): Int? {
        val text = buildString {
            append(stream.name.orEmpty()).append(' ')
            append(stream.title.orEmpty()).append(' ')
            append(stream.description.orEmpty()).append(' ')
            append(stream.behaviorHints.filename.orEmpty())
        }.lowercase()
        return when {
            "2160" in text || "4k" in text -> 2160
            "1080" in text -> 1080
            "720" in text -> 720
            "480" in text || "sd" in text.split(' ', '.', '-', '_') -> 480
            "360" in text -> 360
            else -> null
        }
    }
}
