// From mz-kit (https://github.com/abelmutinda9-rgb/mz-kit), GPL-3.0. Bundled into BUJUU unchanged except where noted (DASH/DRM, stall timeout).
@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
package dev.mzkit

import android.net.Uri
import android.os.Handler
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.drm.DefaultDrmSessionManagerProvider
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.nuvio.app.features.player.ClearKeyDrmSessionManager
import okhttp3.OkHttpClient
import java.io.ByteArrayOutputStream

/** Playback helpers for engine links (Media3 / ExoPlayer). */
object MzPlayer {
    private const val UA = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    /**
     * Media source that sends the link's required headers and fixes disguised live segments.
     * BUJUU: DASH (.mpd) is played as DASH, ClearKey links are unlocked on the phone with the
     * keys mz-kit returned, and Widevine links ask their own license server through the phone's
     * Widevine. A license server that refuses makes the link fail, and the next one is tried.
     */
    fun mediaSource(stream: MzStream, http: OkHttpClient = OkHttpClient()): MediaSource {
        val ua = stream.headers.entries.firstOrNull { it.key.equals("user-agent", true) }?.value ?: UA
        val headers = stream.headers.filterKeys { !it.equals("user-agent", true) }
        val base = OkHttpDataSource.Factory(http).setUserAgent(ua).setDefaultRequestProperties(headers)
        val factory: DataSource.Factory = if (stream.live?.unwrap == true) UnwrapDataSource.Factory(base) else base
        val drm = stream.drm
        val isDash = stream.isDash
        val item = MediaItem.Builder().setUri(stream.url).apply {
            when {
                isDash -> setMimeType(MimeTypes.APPLICATION_MPD)
                stream.isHls -> setMimeType(MimeTypes.APPLICATION_M3U8)
            }
            if (drm != null && drm.isWidevine) {
                setDrmConfiguration(
                    MediaItem.DrmConfiguration.Builder(C.WIDEVINE_UUID)
                        .setLicenseUri(drm.licenseUrl)
                        .setLicenseRequestHeaders(drm.headers)
                        .setMultiSession(true)
                        .build()
                )
            }
            if (stream.subtitles.isNotEmpty()) setSubtitleConfigurations(stream.subtitles.map { s ->
                MediaItem.SubtitleConfiguration.Builder(Uri.parse(s.url))
                    .setMimeType(if (s.url.contains(".srt", true)) MimeTypes.APPLICATION_SUBRIP else MimeTypes.TEXT_VTT)
                    .setLanguage(s.language).setLabel(s.language).build()
            })
        }.build()
        val clearKeys = drm?.takeIf { it.isClearKey }?.clearKeyPairs()
        // License requests carry the link's own headers (Referer, Origin, User-Agent) too.
        val licenseHttp = OkHttpDataSource.Factory(http).setUserAgent(ua)
            .setDefaultRequestProperties(headers + (drm?.headers ?: emptyMap()))
        val drmProvider: DrmSessionManagerProvider = if (clearKeys != null) {
            DrmSessionManagerProvider { ClearKeyDrmSessionManager(clearKeys) }
        } else {
            DefaultDrmSessionManagerProvider().apply { setDrmHttpDataSourceFactory(licenseHttp) }
        }
        return when {
            isDash -> DashMediaSource.Factory(factory).setDrmSessionManagerProvider(drmProvider).createMediaSource(item)
            stream.isHls -> HlsMediaSource.Factory(factory).setDrmSessionManagerProvider(drmProvider).createMediaSource(item)
            else -> ProgressiveMediaSource.Factory(factory).setDrmSessionManagerProvider(drmProvider).createMediaSource(item)
        }
    }

    /**
     * Plays the first link immediately and silently moves to the next one if it
     * fails, keeping the position. The user never sees a source list.
     */
    fun play(
        player: ExoPlayer,
        streams: List<MzStream>,
        http: OkHttpClient = OkHttpClient(),
        startMs: Long = 0,
        stallTimeoutMs: Long = STALL_TIMEOUT_MS,
        onAllFailed: () -> Unit = {},
    ): Playback {
        return Session(player, streams, http, stallTimeoutMs, onAllFailed).also { it.begin(startMs) }
    }

    /** BUJUU: a running playback; [stop] detaches it so a new channel can start cleanly. */
    interface Playback : Player.Listener {
        /** The link playing now. */
        val current: MzStream?
        fun stop()
    }

    /** How long a link may buffer without producing video before the next link is tried. */
    const val STALL_TIMEOUT_MS = 10_000L

    private class Session(
        private val player: ExoPlayer,
        private val streams: List<MzStream>,
        private val http: OkHttpClient,
        private val stallTimeoutMs: Long,
        private val onAllFailed: () -> Unit,
    ) : Playback {
        private var index = 0
        private var done = false
        private val handler = Handler(player.applicationLooper)

        // A link that connects but never sends video leaves ExoPlayer buffering forever without
        // an error, so this watchdog moves on to the next link.
        private val stall = Runnable {
            if (!done && player.playbackState == Player.STATE_BUFFERING) next()
        }

        override val current: MzStream? get() = streams.getOrNull(index)

        override fun stop() {
            done = true
            handler.removeCallbacks(stall)
            player.removeListener(this)
        }

        fun begin(startMs: Long) {
            if (streams.isEmpty()) { done = true; onAllFailed(); return }
            player.addListener(this)
            load(startMs)
        }

        private fun load(at: Long) {
            player.setMediaSource(mediaSource(streams[index], http), at)
            player.prepare(); player.playWhenReady = true
        }

        private fun next() {
            handler.removeCallbacks(stall)
            if (done) return
            val pos = player.currentPosition.coerceAtLeast(0)
            if (++index < streams.size) {
                load(pos)
            } else {
                done = true
                player.removeListener(this)
                onAllFailed()
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            handler.removeCallbacks(stall)
            if (playbackState == Player.STATE_BUFFERING && !done) handler.postDelayed(stall, stallTimeoutMs)
        }

        override fun onPlayerError(error: PlaybackException) {
            next()
        }
    }
}

/**
 * Some live sources hide MPEG-TS video segments behind a fake image header.
 * This reads each segment and drops everything before the first real TS packet.
 * Playlists and normal segments pass through unchanged.
 */
class UnwrapDataSource(private val upstream: DataSource) : DataSource {
    class Factory(private val base: DataSource.Factory) : DataSource.Factory {
        override fun createDataSource(): DataSource = UnwrapDataSource(base.createDataSource())
    }

    private var uri: Uri? = null
    private var headerBuffer: ByteArray = ByteArray(0)
    private var headerPos: Int = 0
    private var isPassThrough: Boolean = false

    override fun addTransferListener(transferListener: TransferListener) = upstream.addTransferListener(transferListener)

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        val upstreamLength = upstream.open(dataSpec)

        // Only inspect and strip at the very beginning of the stream
        if (dataSpec.position != 0L) {
            isPassThrough = true
            return upstreamLength
        }

        // Peek up to 64KB to inspect initial bytes without buffering the whole stream
        val peek = ByteArray(64 * 1024)
        var totalRead = 0
        while (totalRead < peek.size) {
            val n = upstream.read(peek, totalRead, peek.size - totalRead)
            if (n == C.RESULT_END_OF_INPUT) break
            totalRead += n
        }

        if (totalRead == 0) {
            isPassThrough = true
            return upstreamLength
        }

        val initial = if (totalRead == peek.size) peek else peek.copyOf(totalRead)

        // If it is already an M3U8 playlist or standard MPEG-TS, pass through without buffering
        if (String(initial, 0, minOf(7, initial.size)) == "#EXTM3U" ||
            (initial.size >= 189 && initial[0] == 0x47.toByte() && initial[188] == 0x47.toByte())
        ) {
            headerBuffer = initial
            headerPos = 0
            isPassThrough = false
            return upstreamLength
        }

        // Search for disguised sync byte offset (0x47 spaced by 188 bytes)
        val limit = minOf(initial.size - 377, 1 shl 16)
        var syncOffset = -1
        for (i in 0 until limit) {
            if (initial[i] == 0x47.toByte() && initial[i + 188] == 0x47.toByte() && initial[i + 376] == 0x47.toByte()) {
                syncOffset = i
                break
            }
        }

        if (syncOffset > 0) {
            headerBuffer = initial.copyOfRange(syncOffset, initial.size)
            headerPos = 0
            isPassThrough = false
            return if (upstreamLength != C.LENGTH_UNSET.toLong()) upstreamLength - syncOffset else C.LENGTH_UNSET.toLong()
        } else {
            headerBuffer = initial
            headerPos = 0
            isPassThrough = false
            return upstreamLength
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (isPassThrough) {
            return upstream.read(buffer, offset, length)
        }
        if (headerPos < headerBuffer.size) {
            val toCopy = minOf(length, headerBuffer.size - headerPos)
            System.arraycopy(headerBuffer, headerPos, buffer, offset, toCopy)
            headerPos += toCopy
            return toCopy
        }
        return upstream.read(buffer, offset, length)
    }

    override fun getUri(): Uri? = uri
    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders
    override fun close() {
        headerBuffer = ByteArray(0)
        headerPos = 0
        isPassThrough = false
        upstream.close()
    }
}
