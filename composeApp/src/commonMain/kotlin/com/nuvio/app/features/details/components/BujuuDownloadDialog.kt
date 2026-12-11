package com.nuvio.app.features.details.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.horizontalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.downloads.BujuuDownloadQuality
import com.nuvio.app.features.downloads.BujuuDownloadTarget
import com.nuvio.app.features.downloads.BujuuDownloads
import kotlin.math.roundToInt

/**
 * BUJUU download sheet. Movies: pick 1080p / 720p (default) / 480p.
 * Shows and anime: pick a quality, then tick episodes (with Select All) and see the total size.
 */
@Composable
fun BujuuDownloadDialog(
    meta: MetaDetails,
    onDismiss: () -> Unit,
) {
    var quality by remember { mutableStateOf(BujuuDownloadQuality.Q720) }
    val episodes = remember(meta.videos) {
        meta.videos
            .filter { it.season != null && it.episode != null && it.available }
            .sortedWith(compareBy({ if ((it.season ?: 0) == 0) Int.MAX_VALUE else it.season ?: 0 }, { it.episode ?: 0 }))
    }
    val isSeries = episodes.isNotEmpty()
    val seasons = remember(episodes) { episodes.mapNotNull { it.season }.distinct() }
    var selectedSeason by remember(seasons) { mutableStateOf(seasons.firstOrNull { it > 0 } ?: seasons.firstOrNull()) }
    var picked by remember(meta.id) { mutableStateOf(setOf<String>()) }
    val seasonEpisodes = episodes.filter { it.season == selectedSeason }
    val movieMinutes = parseRuntimeMinutes(meta.runtime) ?: 110

    val totalMinutes = if (isSeries) {
        episodes.filter { it.id in picked }.sumOf { it.runtime ?: parseRuntimeMinutes(meta.runtime) ?: 45 }
    } else {
        movieMinutes
    }
    val totalGb = totalMinutes / 60.0 * quality.gbPerHour

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Download") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Quality", style = MaterialTheme.typography.labelLarge)
                BujuuDownloadQuality.entries.forEach { option ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(
                                selected = quality == option,
                                role = Role.RadioButton,
                                onClick = { quality = option },
                            )
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = quality == option, onClick = null)
                        Spacer(Modifier.width(8.dp))
                        Text(option.label + if (option == BujuuDownloadQuality.Q720) "  (default)" else "")
                    }
                }

                if (isSeries) {
                    HorizontalDivider()
                    if (seasons.size > 1) {
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            seasons.forEach { season ->
                                TextButton(onClick = { selectedSeason = season }) {
                                    Text(
                                        text = if (season == 0) "Specials" else "S$season",
                                        color = if (season == selectedSeason) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                    )
                                }
                            }
                        }
                    }
                    val allPicked = seasonEpisodes.isNotEmpty() && seasonEpisodes.all { it.id in picked }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .toggleable(
                                value = allPicked,
                                role = Role.Checkbox,
                                onValueChange = { checked ->
                                    val ids = seasonEpisodes.map { it.id }.toSet()
                                    picked = if (checked) picked + ids else picked - ids
                                },
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = allPicked, onCheckedChange = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Select All", style = MaterialTheme.typography.titleSmall)
                    }
                    LazyColumn(modifier = Modifier.heightIn(max = 280.dp)) {
                        items(seasonEpisodes, key = { it.id }) { episode ->
                            EpisodeCheckRow(
                                episode = episode,
                                checked = episode.id in picked,
                                onToggle = { checked ->
                                    picked = if (checked) picked + episode.id else picked - episode.id
                                },
                            )
                        }
                    }
                    Text(
                        text = "${picked.size} selected · about ${formatGb(totalGb)}",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                } else {
                    Text(
                        text = "About ${formatGb(totalGb)}",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !isSeries || picked.isNotEmpty(),
                onClick = {
                    val targets = if (isSeries) {
                        episodes.filter { it.id in picked }.map { episode ->
                            BujuuDownloadTarget(
                                contentType = meta.type,
                                videoId = episode.id,
                                parentMetaId = meta.id,
                                parentMetaType = meta.type,
                                title = meta.name,
                                logo = meta.logo,
                                poster = meta.poster,
                                background = meta.background,
                                seasonNumber = episode.season,
                                episodeNumber = episode.episode,
                                episodeTitle = episode.title,
                                episodeThumbnail = episode.thumbnail,
                            )
                        }
                    } else {
                        listOf(
                            BujuuDownloadTarget(
                                contentType = meta.type,
                                videoId = meta.defaultVideoId ?: meta.id,
                                parentMetaId = meta.id,
                                parentMetaType = meta.type,
                                title = meta.name,
                                logo = meta.logo,
                                poster = meta.poster,
                                background = meta.background,
                            ),
                        )
                    }
                    BujuuDownloads.enqueue(targets, quality)
                    onDismiss()
                },
            ) { Text("Download") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun EpisodeCheckRow(
    episode: MetaVideo,
    checked: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = onToggle)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        Spacer(Modifier.width(8.dp))
        Text(
            text = "E${episode.episode} · ${episode.title}",
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun formatGb(gb: Double): String =
    if (gb < 1.0) "${(gb * 1024).roundToInt()} MB" else "${(gb * 10).roundToInt() / 10.0} GB"

/** Reads "120 min", "2h 5m", "1h" or "95". */
private fun parseRuntimeMinutes(raw: String?): Int? {
    val text = raw?.lowercase()?.trim().orEmpty()
    if (text.isEmpty()) return null
    val hours = Regex("(\\d+)\\s*h").find(text)?.groupValues?.get(1)?.toIntOrNull() ?: 0
    val minutes = Regex("(\\d+)\\s*m").find(text)?.groupValues?.get(1)?.toIntOrNull()
    if (hours > 0 || minutes != null) return hours * 60 + (minutes ?: 0)
    return Regex("\\d+").find(text)?.value?.toIntOrNull()
}
