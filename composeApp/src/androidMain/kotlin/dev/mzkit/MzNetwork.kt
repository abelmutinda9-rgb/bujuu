// BUJUU addition to the bundled mz-kit player: adapts live playback to weak connections.
@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
package dev.mzkit

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter

/**
 * How good the phone's connection is, read from Android's own estimate. On a weak connection
 * live links get more time before they are called broken, playback starts on the lowest
 * quality and steps up once the connection keeps up.
 */
object MzNetwork {
    /** Below this download speed (kbps) the connection counts as weak. */
    private const val WEAK_KBPS = 1_500

    /** Starting bandwidth guess on a weak connection, so the lowest quality is picked first. */
    private const val WEAK_START_BITRATE = 250_000L

    fun isWeak(context: Context): Boolean = runCatching {
        val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return true
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) return true
        val down = caps.linkDownstreamBandwidthKbps
        down in 1 until WEAK_KBPS
    }.getOrDefault(false)

    /** How long a link may buffer before the next one is tried. */
    fun stallTimeoutMs(context: Context): Long = if (isWeak(context)) 25_000L else 10_000L

    /** Time allowed for checking whether links answer. */
    fun probeTimeoutMs(context: Context): Long = if (isWeak(context)) 18_000L else 9_000L

    /** Per-request timeout for link checks, in seconds. */
    fun probeRequestSeconds(context: Context): Long = if (isWeak(context)) 12L else 5L

    /**
     * ExoPlayer for live TV: starts at a low quality on weak connections and keeps a larger
     * buffer there, so short drops in signal do not stop the picture.
     */
    fun livePlayer(context: Context): ExoPlayer {
        val weak = isWeak(context)
        val meter = DefaultBandwidthMeter.Builder(context.applicationContext).apply {
            if (weak) setInitialBitrateEstimate(WEAK_START_BITRATE)
        }.build()
        val load = DefaultLoadControl.Builder().apply {
            if (weak) setBufferDurationsMs(
                /* minBufferMs = */ 30_000,
                /* maxBufferMs = */ 60_000,
                /* bufferForPlaybackMs = */ 1_500,
                /* bufferForPlaybackAfterRebufferMs = */ 4_000,
            )
        }.build()
        return ExoPlayer.Builder(context)
            .setBandwidthMeter(meter)
            .setLoadControl(load)
            .build()
    }
}
