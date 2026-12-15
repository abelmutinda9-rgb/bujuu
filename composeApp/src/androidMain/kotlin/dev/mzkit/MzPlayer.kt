// From mz-kit (https://github.com/abelmutinda9-rgb/mz-kit), GPL-3.0. Bundled into BUJUU unchanged except where noted.
@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
package dev.mzkit

import android.net.Uri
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
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import okhttp3.OkHttpClient
import java.io.ByteArrayOutputStream

/** Playback helpers for engine links (Media3 / ExoPlayer). */
object MzPlayer {
    private const val UA = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    /** Media source that sends the link's required headers and fixes disguised live segments. */
    fun mediaSource(stream: MzStream, http: OkHttpClient = OkHttpClient()): MediaSource {
        val ua = stream.headers.entries.firstOrNull { it.key.equals("user-agent", true) }?.value ?: UA
        val headers = stream.headers.filterKeys { !it.equals("user-agent", true) }
        val base = OkHttpDataSource.Factory(http).setUserAgent(ua).setDefaultRequestProperties(headers)
        val factory: DataSource.Factory = if (stream.live?.unwrap == true) UnwrapDataSource.Factory(base) else base
        val item = MediaItem.Builder().setUri(stream.url).apply {
            if (stream.isHls) setMimeType(MimeTypes.APPLICATION_M3U8)
            if (stream.subtitles.isNotEmpty()) setSubtitleConfigurations(stream.subtitles.map { s ->
                MediaItem.SubtitleConfiguration.Builder(Uri.parse(s.url))
                    .setMimeType(if (s.url.contains(".srt", true)) MimeTypes.APPLICATION_SUBRIP else MimeTypes.TEXT_VTT)
                    .setLanguage(s.language).setLabel(s.language).build()
            })
        }.build()
        return if (stream.isHls) HlsMediaSource.Factory(factory).createMediaSource(item)
        else ProgressiveMediaSource.Factory(factory).createMediaSource(item)
    }

    /**
     * Plays the first link immediately and silently moves to the next one if it
     * fails, keeping the position. The user never sees a source list.
     */
    fun play(player: ExoPlayer, streams: List<MzStream>, http: OkHttpClient = OkHttpClient(), startMs: Long = 0, onAllFailed: () -> Unit = {}): Player.Listener {
        var index = 0
        fun load(at: Long) {
            player.setMediaSource(mediaSource(streams[index], http), at)
            player.prepare(); player.playWhenReady = true
        }
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                val pos = player.currentPosition.coerceAtLeast(0)
                if (++index < streams.size) load(pos) else { player.removeListener(this); onAllFailed() }
            }
        }
        if (streams.isEmpty()) { onAllFailed(); return listener }
        player.addListener(listener)
        load(startMs)
        return listener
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

    private var data: ByteArray = ByteArray(0)
    private var pos = 0
    private var uri: Uri? = null

    override fun addTransferListener(transferListener: TransferListener) = upstream.addTransferListener(transferListener)

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        upstream.open(dataSpec)
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        try {
            while (true) {
                val n = upstream.read(buf, 0, buf.size)
                if (n == C.RESULT_END_OF_INPUT) break
                out.write(buf, 0, n)
            }
        } finally { upstream.close() }
        val raw = out.toByteArray()
        data = if (dataSpec.position == 0L) strip(raw) else raw
        pos = 0
        return data.size.toLong()
    }

    private fun strip(b: ByteArray): ByteArray {
        if (b.size < 400) return b
        if (b[0] == 0x47.toByte() && b[188] == 0x47.toByte()) return b
        if (String(b, 0, minOf(7, b.size)) == "#EXTM3U") return b
        val limit = minOf(b.size - 377, 1 shl 16)
        for (i in 0 until limit) {
            if (b[i] == 0x47.toByte() && b[i + 188] == 0x47.toByte() && b[i + 376] == 0x47.toByte()) return b.copyOfRange(i, b.size)
        }
        return b
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (pos >= data.size) return C.RESULT_END_OF_INPUT
        val n = minOf(length, data.size - pos)
        System.arraycopy(data, pos, buffer, offset, n)
        pos += n
        return n
    }

    override fun getUri(): Uri? = uri
    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders
    override fun close() { data = ByteArray(0); pos = 0 }
}
