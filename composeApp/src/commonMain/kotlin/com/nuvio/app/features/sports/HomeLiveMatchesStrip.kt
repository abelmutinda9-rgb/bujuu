package com.nuvio.app.features.sports

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** BUJUU: live and next-up matches on Home (local leagues first). Hidden when there's nothing to show. */
@Composable
fun HomeLiveMatchesStrip(horizontalPadding: Dp, modifier: Modifier = Modifier) {
    val leagues = remember { SportsRepository.allLeagues() }
    var matches by remember { mutableStateOf<List<SportsMatch>>(emptyList()) }

    LaunchedEffect(Unit) {
        while (true) {
            val fresh = runCatching { SportsRepository.loadAll(leagues) }.getOrDefault(emptyList())
            if (fresh.isNotEmpty()) matches = fresh
            delay(60_000L)
        }
    }

    val order = leagues.withIndex().associate { it.value.path to it.index }
    val live = matches.filter { it.state == SportsMatchState.Live }
    val upcoming = matches.filter { it.state == SportsMatchState.Upcoming }
        .sortedWith(compareBy({ order[it.league.path] ?: 99 }, { it.dateIso }))
    val shown = (live.sortedBy { order[it.league.path] ?: 99 } + upcoming).take(12)
    if (shown.isEmpty()) return

    Column(modifier = modifier.padding(vertical = 8.dp)) {
        Text(
            text = if (live.isNotEmpty()) "Live now" else "Coming up",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = horizontalPadding, vertical = 6.dp),
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = horizontalPadding),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(shown, key = { "${it.league.path}_${it.id}" }) { match ->
                SportsMatchCard(match, Modifier.width(280.dp))
            }
        }
    }
}
