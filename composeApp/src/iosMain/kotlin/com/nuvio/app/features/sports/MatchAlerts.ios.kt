package com.nuvio.app.features.sports

internal actual suspend fun bujuuScheduleMatchAlert(id: String, title: String, body: String, startIso: String): Boolean = false

internal actual suspend fun bujuuCancelMatchAlert(id: String) = Unit
