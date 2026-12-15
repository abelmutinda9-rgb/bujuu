package com.nuvio.app.features.livetv

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.features.player.PlayerLaunch
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.sports.BujuuLivePlayer
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

private const val COUNTRY_ALL = "ALL"
private const val CATEGORY_ALL = "ALL"
private const val CATEGORY_FAVORITES = "FAV"

/** BUJUU Live TV: ElephTV-style channel grid by country and category. */
@Composable
fun LiveTvScreen(modifier: Modifier = Modifier) {
    val countries = remember { LiveTvRepository.orderedCountries() }
    var country by rememberSaveable { mutableStateOf(countries.first().code) }
    var category by rememberSaveable { mutableStateOf(CATEGORY_ALL) }
    var query by rememberSaveable { mutableStateOf("") }
    var channels by remember { mutableStateOf<List<LiveChannel>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var favorites by remember { mutableStateOf(LiveTvFavorites.store?.load().orEmpty()) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(country) {
        loading = true
        channels = LiveTvRepository.channelsWithMz(if (country == COUNTRY_ALL) null else country)
        loading = false
    }

    val visible = channels.filter { channel ->
        val categoryOk = when (category) {
            CATEGORY_ALL -> true
            CATEGORY_FAVORITES -> channel.key in favorites
            else -> channel.category.name == category
        }
        categoryOk && (query.isBlank() || channel.name.contains(query.trim(), ignoreCase = true))
    }

    fun toggleFavorite(channel: LiveChannel) {
        favorites = if (channel.key in favorites) favorites - channel.key else favorites + channel.key
        LiveTvFavorites.store?.save(favorites)
    }

    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 150.dp),
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 120.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Live TV", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(countries, key = { it.code }) { item ->
                        FilterChip(
                            selected = country == item.code,
                            onClick = { country = item.code },
                            label = { Text("${item.flag} ${item.name}") },
                        )
                    }
                    item(key = COUNTRY_ALL) {
                        FilterChip(
                            selected = country == COUNTRY_ALL,
                            onClick = { country = COUNTRY_ALL },
                            label = { Text("🌍 All countries") },
                        )
                    }
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        FilterChip(selected = category == CATEGORY_ALL, onClick = { category = CATEGORY_ALL }, label = { Text("All") })
                    }
                    item {
                        FilterChip(
                            selected = category == CATEGORY_FAVORITES,
                            onClick = { category = CATEGORY_FAVORITES },
                            label = { Text("★ Favourites") },
                        )
                    }
                    items(LiveCategory.entries.toList(), key = { it.name }) { item ->
                        FilterChip(
                            selected = category == item.name,
                            onClick = { category = item.name },
                            label = { Text(item.label) },
                        )
                    }
                }
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text("Search channels") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    shape = RoundedCornerShape(14.dp),
                )
            }
        }
        if (loading) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
        } else if (visible.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Text(
                    if (category == CATEGORY_FAVORITES) "Long-press a channel to add it to Favourites." else "No channels here right now.",
                    modifier = Modifier.fillMaxWidth().padding(48.dp),
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            items(visible, key = { it.key }) { channel ->
                ChannelCard(
                    channel = channel,
                    favorite = channel.key in favorites,
                    onClick = { scope.launch { LiveTvLauncher.play(channel) } },
                    onToggleFavorite = { toggleFavorite(channel) },
                )
            }
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun ChannelCard(
    channel: LiveChannel,
    favorite: Boolean,
    onClick: () -> Unit,
    onToggleFavorite: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .border(
                BorderStroke(2.dp, if (focused) MaterialTheme.colorScheme.primary else Color.Transparent),
                RoundedCornerShape(14.dp),
            )
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
                onLongClick = onToggleFavorite,
            )
            .focusable(interactionSource = interaction),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
    ) {
        Column {
            Box(
                Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color(0xFF101418)),
                contentAlignment = Alignment.Center,
            ) {
                if (channel.logo != null) {
                    AsyncImage(
                        model = channel.logo,
                        contentDescription = channel.name,
                        modifier = Modifier.fillMaxSize().padding(14.dp),
                        contentScale = ContentScale.Fit,
                    )
                } else {
                    Text(
                        channel.name.split(' ').filter { it.isNotBlank() }.take(2).joinToString("") { it.take(1) }.uppercase(),
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Black,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Row(
                    Modifier.align(Alignment.TopStart).padding(6.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        "LIVE",
                        modifier = Modifier.clip(RoundedCornerShape(4.dp)).background(Color(0xFFE53935)).padding(horizontal = 5.dp, vertical = 1.dp),
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                    )
                }
                if (favorite) {
                    Text("★", modifier = Modifier.align(Alignment.TopEnd).padding(6.dp), color = Color(0xFFFFC107))
                }
            }
            Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                Text(
                    channel.name,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    channel.category.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Starts a channel: DaddyLive in the ad-blocked web player, free channels in the BUJUU player. */
object LiveTvLauncher {
    suspend fun play(channel: LiveChannel) {
        val engine = com.nuvio.app.features.mzkit.BujuuMz.engine
        val raw = channel.mzRaw
        if (engine != null && raw != null) {
            val fallback = channel.daddyId?.let { runCatching { LiveTvRepository.daddyPlayerUrls(it) }.getOrNull() }.orEmpty()
            engine.openLive(channel.name, com.nuvio.app.features.mzkit.BujuuMz.LIVE_CHANNEL, raw, fallback)
            return
        }
        val daddyId = channel.daddyId
        if (daddyId != null) {
            val open = BujuuWebPlayer.open
            if (open == null) {
                NuvioToastController.show("Not available right now")
                return
            }
            open(LiveTvRepository.daddyPlayerUrls(daddyId), channel.name)
            return
        }
        val url = channel.streamUrl ?: run {
            NuvioToastController.show("Not available right now")
            return
        }
        BujuuLivePlayer.open?.invoke(
            PlayerLaunch(
                profileId = ProfileRepository.activeProfileId,
                title = channel.name,
                sourceUrl = url,
                poster = channel.logo,
                streamTitle = channel.name,
                streamSubtitle = channel.category.label,
                providerName = "BUJUU Live TV",
                contentType = "tv",
                videoId = "bujuu-live:${url.hashCode()}",
                parentMetaId = "bujuu-live:${channel.name.lowercase()}",
                parentMetaType = "tv",
            ),
        )
    }

    /** Live match → the channel carrying it from the daily schedule; "No stream for this match" otherwise. */
    suspend fun playMatch(home: String, away: String, title: String, nowMs: Long) {
        val (mzMatches, events) = kotlinx.coroutines.coroutineScope {
            val mz = async { com.nuvio.app.features.mzkit.BujuuMzSports.live(nowMs) }
            val daddy = async { runCatching { LiveTvRepository.schedule(nowMs) }.getOrDefault(emptyList()) }
            mz.await() to daddy.await()
        }
        val event = LiveTvRepository.findEvent(events, home, away)
        val daddyUrls = event?.channels.orEmpty().take(4).flatMap { (id, _) -> LiveTvRepository.daddyPlayerUrls(id).take(2) }
        // mz-kit: every live source carrying this match (DaddyLive, SS99, PPV...) raced; DaddyLive web player as backup.
        val engine = com.nuvio.app.features.mzkit.BujuuMz.engine
        val mzMatch = com.nuvio.app.features.mzkit.BujuuMzSports.find(mzMatches, home, away, title)
        if (engine != null && mzMatch != null) {
            engine.openLive(title, com.nuvio.app.features.mzkit.BujuuMz.LIVE_MATCH, mzMatch.raw, daddyUrls)
            return
        }
        val open = BujuuWebPlayer.open
        if (event == null || open == null) {
            NuvioToastController.show("No stream for this match")
            return
        }
        open(daddyUrls, title)
    }
}
