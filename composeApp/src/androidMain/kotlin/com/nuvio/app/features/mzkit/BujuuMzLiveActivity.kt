@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package com.nuvio.app.features.mzkit

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.nuvio.app.features.livetv.BujuuWebPlayerActivity
import dev.mzkit.MzKit
import dev.mzkit.MzPlayer
import dev.mzkit.MzStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * BUJUU live player for mz-kit channels and matches: black screen with a spinner, races every
 * source, plays the first working link and silently moves to the next one if it drops.
 * Expiring links are re-resolved once. If nothing plays, the DaddyLive web player (with BUJUU
 * ad blocking) is tried, otherwise "Not available right now".
 */
class BujuuMzLiveActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var player: ExoPlayer? = null
    private lateinit var spinner: ProgressBar
    private lateinit var message: TextView
    private var links: List<MzStream> = emptyList()
    private var reported = false
    private var reResolved = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val kind = intent.getStringExtra(EXTRA_KIND) ?: BujuuMz.LIVE_CHANNEL
        val raw = intent.getStringExtra(EXTRA_RAW) ?: return finish()
        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        val fallback = intent.getStringArrayListExtra(EXTRA_FALLBACK).orEmpty()

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val exo = dev.mzkit.MzNetwork.livePlayer(this).also { player = it }
        val view = PlayerView(this).apply {
            this.player = exo
            useController = true
            setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
            keepScreenOn = true
        }
        spinner = ProgressBar(this).apply { isIndeterminate = true }
        message = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 16f
            visibility = View.GONE
            text = "Not available right now"
        }
        root.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(spinner, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        root.addView(message, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        setContentView(root)

        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                spinner.visibility = if (state == Player.STATE_BUFFERING || state == Player.STATE_IDLE) View.VISIBLE else View.GONE
                if (state == Player.STATE_READY && !reported) {
                    reported = true
                    reportCurrent("played")
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                reportCurrent("broken")
            }
        })

        val engine = BujuuMz.engine as? AndroidBujuuMzEngine
        if (engine == null) {
            fail(title, fallback)
            return
        }
        scope.launch { start(engine, kind, raw, title, fallback) }
    }

    private suspend fun start(engine: AndroidBujuuMzEngine, kind: String, raw: String, title: String, fallback: List<String>) {
        links = runCatching { engine.resolveLive(kind, raw) }.getOrDefault(emptyList())
        val exo = player ?: return
        if (links.isEmpty()) {
            fail(title, fallback)
            return
        }
        MzPlayer.play(exo, links, MzKit.get(this).http, stallTimeoutMs = dev.mzkit.MzNetwork.stallTimeoutMs(this)) {
            // Every link failed: live links can expire, so ask the sources once more.
            if (!reResolved && links.any { it.live?.refresh == true || it.live != null }) {
                reResolved = true
                scope.launch { start(engine, kind, raw, title, fallback) }
            } else {
                fail(title, fallback)
            }
        }
    }

    private fun reportCurrent(outcome: String) {
        val uri = player?.currentMediaItem?.localConfiguration?.uri?.toString() ?: return
        val link = links.firstOrNull { it.url == uri } ?: return
        scope.launch { runCatching { BujuuMz.engine?.report(link.source, outcome, link.url) } }
    }

    private fun fail(title: String, fallback: List<String>) {
        if (isFinishing) return
        if (fallback.isNotEmpty()) {
            BujuuWebPlayerActivity.start(this, fallback, title)
            finish()
            return
        }
        spinner.visibility = View.GONE
        message.visibility = View.VISIBLE
        scope.launch {
            delay(2_500)
            finish()
        }
    }

    override fun onStop() {
        super.onStop()
        player?.pause()
    }

    override fun onStart() {
        super.onStart()
        player?.play()
    }

    override fun onDestroy() {
        scope.cancel()
        player?.release()
        player = null
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_TITLE = "bujuu_mz_title"
        private const val EXTRA_KIND = "bujuu_mz_kind"
        private const val EXTRA_RAW = "bujuu_mz_raw"
        private const val EXTRA_FALLBACK = "bujuu_mz_fallback"

        fun start(context: Context, title: String, kind: String, raw: String, fallback: List<String>) {
            val intent = Intent(context, BujuuMzLiveActivity::class.java)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_KIND, kind)
                .putExtra(EXTRA_RAW, raw)
                .putStringArrayListExtra(EXTRA_FALLBACK, ArrayList(fallback))
            if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }
}
