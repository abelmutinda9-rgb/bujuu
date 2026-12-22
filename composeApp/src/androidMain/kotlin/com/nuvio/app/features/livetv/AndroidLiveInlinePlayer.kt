@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package com.nuvio.app.features.livetv

import android.graphics.Color as AndroidColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.nuvio.app.features.mzkit.AndroidBujuuMzEngine
import com.nuvio.app.features.mzkit.BujuuMz
import dev.mzkit.MzKit
import dev.mzkit.MzPlayer
import dev.mzkit.MzStream
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Installs the Android Live TV hooks (inline ExoPlayer and clock). */
object AndroidLiveTv {
    private const val PREFS_NAME = "bujuu_live_tv"
    private const val KEY_LAST_CHANNEL = "last_channel_key"
    private const val KEY_CACHED_CHANNELS = "cached_channels_json"

    fun install(appContext: android.content.Context) {
        val prefs = appContext.getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE)
        LiveTvPlatform.inlinePlayer = { request, modifier, onState -> AndroidLiveInlinePlayer(request, modifier, onState) }
        LiveTvPlatform.clockText = { SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date()) }
        LiveTvPlatform.readLastChannelKey = { prefs.getString(KEY_LAST_CHANNEL, null) }
        LiveTvPlatform.saveLastChannelKey = { key -> prefs.edit().putString(KEY_LAST_CHANNEL, key).apply() }
        LiveTvPlatform.readCachedChannels = { prefs.getString(KEY_CACHED_CHANNELS, null) }
        LiveTvPlatform.saveCachedChannels = { json -> prefs.edit().putString(KEY_CACHED_CHANNELS, json).apply() }
    }

    fun install() {
        // Fallback for callers without context; MainActivity passes context
        LiveTvPlatform.inlinePlayer = { request, modifier, onState -> AndroidLiveInlinePlayer(request, modifier, onState) }
        LiveTvPlatform.clockText = { SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date()) }
    }
}

private fun MzStream.toInline() = LiveInlineLink(
    url = url,
    type = type,
    headers = headers,
    unwrap = live?.unwrap == true,
    quality = quality.takeIf { it.isNotBlank() },
    clearKeys = drm?.takeIf { it.isClearKey }?.clearKeyPairs(),
    widevine = drm?.isWidevine == true,
)

/**
 * The player at the top of Live TV: Media3 ExoPlayer with English audio preferred. Links are
 * ranked on the phone (working English feeds first) and played in order; a link that errors or
 * buffers for 10 seconds (25 on a weak connection) is dropped for the next one without any message. Expiring links are
 * looked up again once before giving up.
 */
@Composable
private fun AndroidLiveInlinePlayer(
    request: LiveInlineRequest,
    modifier: Modifier,
    onState: (LiveInlineState) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestOnState by rememberUpdatedState(onState)
    val player = remember {
        dev.mzkit.MzNetwork.livePlayer(context).apply {
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .setPreferredAudioLanguages("en")
                .build()
            playWhenReady = true
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> player.pause()
                Lifecycle.Event.ON_START -> player.play()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            player.release()
        }
    }

    LaunchedEffect(request.id) {
        latestOnState(LiveInlineState(loading = true, weak = dev.mzkit.MzNetwork.isWeak(context)))
        player.stop()
        player.clearMediaItems()
        val engine = BujuuMz.engine as? AndroidBujuuMzEngine
        val http = runCatching { MzKit.get(context).http }.getOrNull() ?: okhttp3.OkHttpClient()

        suspend fun lookUp(): List<MzStream> = when {
            request.kind != null && request.raw != null && engine != null ->
                runCatching { engine.orderedLive(request.kind, request.raw) }.getOrDefault(emptyList())
            request.directUrl != null -> listOf(
                MzStream(
                    url = request.directUrl,
                    type = if (request.directUrl.contains(".m3u8", true)) "hls" else "file",
                    quality = "",
                    source = "iptv",
                    headers = emptyMap(),
                    subtitles = emptyList(),
                    durationSec = null,
                    live = null,
                ),
            )
            else -> emptyList()
        }

        var session: MzPlayer.Playback? = null
        var retried = false
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_READY -> {
                        val link = session?.current
                        latestOnState(LiveInlineState(loading = false, current = link?.toInline()))
                        if (link != null && engine != null && link.source != "iptv") {
                            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launchReport(engine, link, "played")
                        }
                    }
                    Player.STATE_BUFFERING -> latestOnState(
                        LiveInlineState(loading = true, weak = dev.mzkit.MzNetwork.isWeak(context), current = session?.current?.toInline()),
                    )
                    else -> Unit
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                val link = session?.current ?: return
                if (engine != null && link.source != "iptv") {
                    kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launchReport(engine, link, "broken")
                }
            }
        }
        player.addListener(listener)

        fun start(links: List<MzStream>, onAllFailed: () -> Unit) {
            session?.stop()
            session = MzPlayer.play(
                player = player,
                streams = links,
                http = http,
                startMs = 0,
                stallTimeoutMs = dev.mzkit.MzNetwork.stallTimeoutMs(context),
                onAllFailed = onAllFailed,
            )
        }

        val failed = kotlinx.coroutines.CompletableDeferred<Unit>()
        val links = lookUp()
        if (links.isEmpty()) {
            latestOnState(LiveInlineState(loading = false, failed = true))
        } else {
            start(links) { failed.complete(Unit) }
        }
        try {
            if (links.isNotEmpty()) {
                failed.await()
                // Live links can expire: look them up once more before giving up.
                if (!retried && request.raw != null) {
                    retried = true
                    val again = lookUp()
                    if (again.isNotEmpty()) {
                        val secondFail = kotlinx.coroutines.CompletableDeferred<Unit>()
                        start(again) { secondFail.complete(Unit) }
                        secondFail.await()
                    }
                }
                latestOnState(LiveInlineState(loading = false, failed = true))
            }
            awaitCancellation()
        } finally {
            session?.stop()
            player.removeListener(listener)
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            PlayerView(ctx).apply {
                this.player = player
                useController = false
                setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                setShutterBackgroundColor(AndroidColor.BLACK)
                setBackgroundColor(AndroidColor.BLACK)
                keepScreenOn = true
                isFocusable = false
                isFocusableInTouchMode = false
                descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
            }
        },
    )
}

private fun kotlinx.coroutines.CoroutineScope.launchReport(engine: AndroidBujuuMzEngine, link: MzStream, outcome: String) {
    launch { runCatching { engine.report(link.source, outcome, link.url) } }
}
