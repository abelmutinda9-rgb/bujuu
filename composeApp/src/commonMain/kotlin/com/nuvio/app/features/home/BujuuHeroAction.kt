package com.nuvio.app.features.home

/** BUJUU: remembers a Play/Trailer press on the Home banner until the title page is ready. */
object BujuuHeroAction {
    const val PLAY = "play"
    const val TRAILER = "trailer"

    private var pendingId: String? = null
    private var pendingAction: String? = null
    private var requestedAt = 0L

    private fun now(): Long = kotlin.time.Clock.System.now().toEpochMilliseconds()

    fun request(id: String, action: String) {
        pendingId = id
        pendingAction = action
        requestedAt = now()
    }

    fun consume(id: String, playReady: Boolean, trailerReady: Boolean): String? {
        if (pendingId != id) return null
        if (now() - requestedAt > 60_000L) {
            clear()
            return null
        }
        val action = pendingAction ?: return null
        val ready = when (action) {
            PLAY -> playReady
            TRAILER -> trailerReady
            else -> false
        }
        if (!ready) return null
        clear()
        return action
    }

    private fun clear() {
        pendingId = null
        pendingAction = null
    }
}
