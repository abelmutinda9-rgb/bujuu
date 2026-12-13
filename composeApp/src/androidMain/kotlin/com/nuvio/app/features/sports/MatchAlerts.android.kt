package com.nuvio.app.features.sports

import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.nuvio.app.features.notifications.EpisodeReleaseNotificationPlatform
import com.nuvio.app.features.notifications.EpisodeReleaseNotificationWorker
import java.time.Instant
import java.time.OffsetDateTime
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private fun parseStartMs(iso: String): Long? =
    runCatching { Instant.parse(iso).toEpochMilli() }.getOrNull()
        ?: runCatching { OffsetDateTime.parse(iso).toInstant().toEpochMilli() }.getOrNull()
        ?: runCatching { Instant.parse(iso.removeSuffix("Z") + ":00Z").toEpochMilli() }.getOrNull()

private fun workName(id: String) = "bujuu-match-alert-$id"

internal actual suspend fun bujuuScheduleMatchAlert(id: String, title: String, body: String, startIso: String): Boolean {
    val startMs = parseStartMs(startIso) ?: return false
    val delayMs = startMs - System.currentTimeMillis()
    if (delayMs <= 0L) return false
    if (!EpisodeReleaseNotificationPlatform.notificationsAuthorized() &&
        !EpisodeReleaseNotificationPlatform.requestAuthorization()
    ) {
        return false
    }
    val context = EpisodeReleaseNotificationPlatform.applicationContextOrNull() ?: return false
    return withContext(Dispatchers.IO) {
        val data = Data.Builder()
            .putString(EpisodeReleaseNotificationPlatform.workerRequestIdKey, "bujuu-match-$id")
            .putString(EpisodeReleaseNotificationPlatform.workerTitleKey, title)
            .putString(EpisodeReleaseNotificationPlatform.workerBodyKey, body)
            .putString(EpisodeReleaseNotificationPlatform.workerDeepLinkKey, "bujuu://sports")
            .build()
        val request = OneTimeWorkRequestBuilder<EpisodeReleaseNotificationWorker>()
            .setInputData(data)
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(workName(id), ExistingWorkPolicy.REPLACE, request)
        true
    }
}

internal actual suspend fun bujuuCancelMatchAlert(id: String) {
    val context = EpisodeReleaseNotificationPlatform.applicationContextOrNull() ?: return
    withContext(Dispatchers.IO) { WorkManager.getInstance(context).cancelUniqueWork(workName(id)) }
}
