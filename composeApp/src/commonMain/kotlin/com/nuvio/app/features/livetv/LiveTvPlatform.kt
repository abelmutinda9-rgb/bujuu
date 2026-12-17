package com.nuvio.app.features.livetv

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** What the Live TV player at the top of the screen should play. [id] changes on every new channel. */
data class LiveInlineRequest(
    val id: String,
    /** mz-kit kind ("channel" or "match") with its raw record, raced on the phone. */
    val kind: String? = null,
    val raw: String? = null,
    /** A plain stream address (free iptv-org channels). */
    val directUrl: String? = null,
)

/** The link playing in the Live TV player, so full screen can carry on with the same one. */
data class LiveInlineLink(
    val url: String,
    val type: String?,
    val headers: Map<String, String>,
    val unwrap: Boolean,
    val quality: String?,
)

data class LiveInlineState(
    val loading: Boolean = true,
    val failed: Boolean = false,
    val current: LiveInlineLink? = null,
)

/** Platform hooks for Live TV; the Android app sets them at startup. */
object LiveTvPlatform {
    /** BUJUU's ExoPlayer (Media3) inside the Live TV screen, with silent link failover. */
    var inlinePlayer: (@Composable (request: LiveInlineRequest, modifier: Modifier, onState: (LiveInlineState) -> Unit) -> Unit)? = null

    /** The phone's local time as HH:mm for the top bar. */
    var clockText: (() -> String)? = null
}
