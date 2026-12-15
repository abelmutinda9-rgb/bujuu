package com.nuvio.app.features.sports

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.nuvio.app.features.mzkit.BujuuMz
import com.nuvio.app.features.mzkit.BujuuMzSports
import com.nuvio.app.features.mzkit.MzMatchInfo
import kotlinx.coroutines.delay

/** BUJUU: every live event mz-kit found a stream for (football, UFC, F1, NBA...), tap to watch. */
@Composable
internal fun MzLiveStreamsRow(query: String) {
    if (BujuuMz.engine == null) return
    var matches by remember { mutableStateOf<List<MzMatchInfo>>(emptyList()) }
    LaunchedEffect(Unit) {
        while (true) {
            matches = BujuuMzSports.live(kotlin.time.Clock.System.now().toEpochMilliseconds())
            delay(120_000)
        }
    }
    val q = query.trim()
    val visible = matches.filter { m ->
        m.sourceCount > 0 && (q.isBlank() || m.title.contains(q, true) || m.league.orEmpty().contains(q, true))
    }
    if (visible.isEmpty()) return
    Column {
        Text(
            "Live streams",
            modifier = Modifier.padding(start = 16.dp, bottom = 8.dp),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(visible, key = { it.id }) { match -> MzMatchCard(match) }
        }
    }
}

@Composable
private fun MzMatchCard(match: MzMatchInfo) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    Surface(
        modifier = Modifier
            .width(220.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(interactionSource = interaction, indication = null) {
                BujuuMz.engine?.openLive(match.title, BujuuMz.LIVE_MATCH, match.raw, emptyList())
            }
            .focusable(interactionSource = interaction),
        shape = RoundedCornerShape(14.dp),
        border = if (focused) BorderStroke(2.dp, MaterialTheme.colorScheme.onBackground) else null,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "LIVE",
                    modifier = Modifier.clip(RoundedCornerShape(4.dp)).background(Color(0xFFE53935))
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                    color = Color.White,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    match.league ?: match.sport.replaceFirstChar { it.uppercase() },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(8.dp))
            if (match.home != null && match.away != null) {
                TeamLine(match.home, match.homeLogo)
                Spacer(Modifier.height(4.dp))
                TeamLine(match.away, match.awayLogo)
            } else {
                Text(match.title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
            }
            val score = listOfNotNull(match.score, match.clock).joinToString(" · ")
            if (score.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(score, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
private fun TeamLine(name: String, logo: String?) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (logo != null) {
            AsyncImage(model = logo, contentDescription = name, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
    }
}
