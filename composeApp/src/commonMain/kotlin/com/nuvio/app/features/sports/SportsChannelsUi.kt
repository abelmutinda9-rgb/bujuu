package com.nuvio.app.features.sports

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.nuvio.app.core.ui.NuvioToastController
import kotlinx.coroutines.launch

/** Row of 24/7 sports channels. Tapping one plays it; several qualities open a picker. */
@Composable
internal fun SportsChannelsRow(groups: List<SportsChannelGroup>) {
    if (groups.isEmpty()) return
    var picking by remember { mutableStateOf<SportsChannelGroup?>(null) }
    Column(Modifier.fillMaxWidth()) {
        Text(
            "24/7 sports channels",
            modifier = Modifier.padding(start = 16.dp, top = 4.dp, bottom = 6.dp),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(groups, key = { it.name }) { group ->
                ChannelCard(group) {
                    if (group.streams.size > 1) {
                        picking = group
                    } else {
                        BujuuLivePlayer.play(group.streams.first(), group.name, group.logo)
                    }
                }
            }
        }
    }
    picking?.let { group ->
        AlertDialog(
            onDismissRequest = { picking = null },
            title = { Text(group.name) },
            text = {
                Column {
                    Text("Pick a quality", style = MaterialTheme.typography.bodySmall)
                    group.streams.forEach { stream ->
                        TextButton(
                            onClick = {
                                picking = null
                                BujuuLivePlayer.play(stream, group.name, group.logo)
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(stream.quality ?: "Auto") }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { picking = null }) { Text("Close") } },
        )
    }
}

@Composable
private fun ChannelCard(group: SportsChannelGroup, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    Surface(
        modifier = Modifier
            .width(if (focused) 132.dp else 120.dp)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        border = if (focused) BorderStroke(2.dp, MaterialTheme.colorScheme.onBackground) else null,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
    ) {
        Column(Modifier.padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                Modifier.size(64.dp).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surface),
                contentAlignment = Alignment.Center,
            ) {
                val logo = group.logo
                if (logo != null) {
                    AsyncImage(
                        model = logo,
                        contentDescription = group.name,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.size(56.dp),
                    )
                } else {
                    Text(group.name.take(2).uppercase(), fontWeight = FontWeight.Bold)
                }
            }
            Text(
                group.name,
                modifier = Modifier.padding(top = 6.dp),
                style = MaterialTheme.typography.labelMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** Matches the user asked to be alerted about (kept while the app runs). */
internal object SportsAlertState {
    val ids = mutableStateListOf<String>()
}

/** "Notify me" button for an upcoming match. */
@Composable
internal fun NotifyMeButton(match: SportsMatch) {
    val scope = rememberCoroutineScope()
    val on = match.id in SportsAlertState.ids
    TextButton(
        onClick = {
            scope.launch {
                if (on) {
                    bujuuCancelMatchAlert(match.id)
                    SportsAlertState.ids.remove(match.id)
                } else {
                    val home = match.home
                    val away = match.away
                    val title = if (home != null && away != null) "${home.name} vs ${away.name}" else match.title
                    val ok = bujuuScheduleMatchAlert(
                        id = match.id,
                        title = "Starting now: $title",
                        body = match.league.label,
                        startIso = match.dateIso,
                    )
                    if (ok) {
                        SportsAlertState.ids.add(match.id)
                        NuvioToastController.show("We'll tell you when it starts")
                    } else {
                        NuvioToastController.show("Turn on notifications for BUJUU to get alerts")
                    }
                }
            }
        },
    ) { Text(if (on) "Alert on" else "Notify me") }
}

/** Home: 24/7 sports channels row. */
@Composable
fun HomeSportsChannelsRow() {
    var groups by remember { mutableStateOf<List<SportsChannelGroup>>(emptyList()) }
    LaunchedEffect(Unit) { groups = SportsChannelsRepository.load().take(30) }
    SportsChannelsRow(groups)
}
