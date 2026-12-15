@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.nuvio.app.features.sports

import kotlinx.coroutines.launch

import androidx.compose.foundation.clickable

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.nuvio.app.core.ui.NuvioLoadingIndicator
import com.nuvio.app.core.ui.nuvioSafeBottomPadding
import kotlinx.coroutines.delay

private const val FILTER_ALL = "__all"
private const val FILTER_LOCAL = "__local"
private const val REFRESH_MS = 60_000L

/** BUJUU Sports tab: live scores, fixtures and results, local leagues first. */
@Composable
internal fun SportsScreen(modifier: Modifier = Modifier) {
    val leagues = remember { SportsRepository.allLeagues() }
    val country = remember { SportsRepository.countryLabel() }
    var matches by remember { mutableStateOf<List<SportsMatch>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var filter by remember { mutableStateOf(FILTER_ALL) }
    var query by remember { mutableStateOf("") }
    var channels by remember { mutableStateOf<List<SportsChannelGroup>>(emptyList()) }
    LaunchedEffect(Unit) { channels = SportsChannelsRepository.load() }

    LaunchedEffect(Unit) {
        while (true) {
            val fresh = SportsRepository.loadAll(leagues)
            if (fresh.isNotEmpty() || matches.isEmpty()) matches = fresh
            loading = false
            delay(REFRESH_MS)
        }
    }

    val hasLocal = leagues.any { it.isLocal }
    val visibleLeagues = leagues.filter { query.isBlank() || it.label.contains(query.trim(), ignoreCase = true) }
    val filtered = matches.filter { match ->
        val leagueOk = when (filter) {
            FILTER_ALL -> true
            FILTER_LOCAL -> match.league.isLocal
            else -> match.league.path == filter
        }
        val queryOk = query.isBlank() || match.league.label.contains(query.trim(), ignoreCase = true) ||
            match.title.contains(query.trim(), ignoreCase = true)
        leagueOk && queryOk
    }
    val leagueOrder = leagues.withIndex().associate { it.value.path to it.index }
    val sorted = filtered.sortedWith(compareBy({ leagueOrder[it.league.path] ?: 99 }, { it.dateIso }))
    val live = sorted.filter { it.state == SportsMatchState.Live }
    val upcoming = sorted.filter { it.state == SportsMatchState.Upcoming }
    val finished = sorted.filter { it.state == SportsMatchState.Finished }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 12.dp,
            bottom = nuvioSafeBottomPadding(24.dp),
        ),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                Text("Sports", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                if (country != null) {
                    Text(
                        "Showing $country leagues first",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    placeholder = { Text("Search leagues or teams") },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        item {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item {
                    FilterChip(selected = filter == FILTER_ALL, onClick = { filter = FILTER_ALL }, label = { Text("All") })
                }
                if (hasLocal) {
                    item {
                        FilterChip(selected = filter == FILTER_LOCAL, onClick = { filter = FILTER_LOCAL }, label = { Text("Local") })
                    }
                }
                items(visibleLeagues, key = { it.path }) { league ->
                    FilterChip(
                        selected = filter == league.path,
                        onClick = { filter = league.path },
                        label = { Text(league.label) },
                    )
                }
            }
        }

        item(key = "mz-live") {
            MzLiveStreamsRow(query)
        }

        item(key = "channels") {
            SportsChannelsRow(
                channels.filter { query.isBlank() || it.name.contains(query.trim(), ignoreCase = true) },
            )
        }

        if (loading) {
            item {
                Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) {
                    NuvioLoadingIndicator()
                }
            }
        } else if (sorted.isEmpty()) {
            item {
                Text(
                    "No matches right now",
                    modifier = Modifier.fillMaxWidth().padding(48.dp),
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            sportsSection("Live now", live)
            sportsSection("Upcoming", upcoming)
            sportsSection("Results", finished)
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.sportsSection(title: String, list: List<SportsMatch>) {
    if (list.isEmpty()) return
    item(key = "header_$title") {
        Text(
            title,
            modifier = Modifier.padding(start = 16.dp, top = 8.dp),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
    }
    items(list, key = { "${it.league.path}_${it.id}" }) { match ->
        SportsMatchCard(match, Modifier.padding(horizontal = 16.dp))
    }
}

@Composable
internal fun SportsMatchCard(match: SportsMatch, modifier: Modifier = Modifier) {
    // Focusable with a visible outline so a TV remote can move through the list.
    val interaction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val isLive = match.state == SportsMatchState.Live
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    // BUJUU: tapping a live match opens the channel carrying it (DaddyLive daily schedule).
    val watchModifier = if (isLive) {
        Modifier.clickable(interactionSource = interaction, indication = null) {
            scope.launch {
                com.nuvio.app.features.livetv.LiveTvLauncher.playMatch(
                    home = match.home?.name ?: match.title,
                    away = match.away?.name ?: match.title,
                    title = match.title,
                    nowMs = kotlin.time.Clock.System.now().toEpochMilliseconds(),
                )
            }
        }
    } else {
        Modifier
    }
    Surface(
        modifier = modifier.fillMaxWidth().then(watchModifier).focusable(interactionSource = interaction),
        shape = RoundedCornerShape(14.dp),
        border = if (focused) androidx.compose.foundation.BorderStroke(2.dp, MaterialTheme.colorScheme.onBackground) else null,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    match.league.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                StatusPill(match)
            }
            Spacer(Modifier.height(8.dp))
            val home = match.home
            val away = match.away
            if (home != null && away != null) {
                SideRow(home)
                Spacer(Modifier.height(6.dp))
                SideRow(away)
            } else {
                Text(match.title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            }
            if (match.state == SportsMatchState.Upcoming) {
                NotifyMeButton(match)
            }
            if (isLive) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "▶ Tap to watch live",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
private fun StatusPill(match: SportsMatch) {
    val isLive = match.state == SportsMatchState.Live
    val bg = if (isLive) Color(0xFFE53935) else MaterialTheme.colorScheme.surface
    val fg = if (isLive) Color.White else MaterialTheme.colorScheme.onSurface
    Box(
        Modifier.clip(RoundedCornerShape(50)).background(bg).padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        Text(
            if (isLive) "LIVE ${match.statusText}".trim() else match.statusText,
            color = fg,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
private fun SideRow(side: SportsSide) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        TeamBadge(side)
        Spacer(Modifier.width(10.dp))
        Text(
            side.name,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(side.score ?: "", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun TeamBadge(side: SportsSide) {
    Box(
        Modifier.size(26.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surface),
        contentAlignment = Alignment.Center,
    ) {
        if (side.logo != null) {
            AsyncImage(
                model = side.logo,
                contentDescription = side.name,
                contentScale = ContentScale.Fit,
                modifier = Modifier.size(22.dp),
            )
        } else {
            Text(side.name.take(1).uppercase(), fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
    }
}
