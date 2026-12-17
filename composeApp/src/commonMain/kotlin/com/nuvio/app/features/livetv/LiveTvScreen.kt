package com.nuvio.app.features.livetv

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.features.player.PlayerLaunch
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.sports.BujuuLivePlayer
import kotlinx.coroutines.launch

private const val TAB_SPORTS = "SPORTS"
private const val TAB_LOCAL_KE = "KE"
private const val TAB_NEWS = "NEWS"
private const val TAB_ENTERTAINMENT = "ENTERTAINMENT"
private const val TAB_FAVORITES = "FAV"
private const val TAB_ALL = "ALL"

data class MozzaCategoryTab(val id: String, val label: String, val icon: String)

private val MOZZA_TABS = listOf(
    MozzaCategoryTab(TAB_SPORTS, "Sports & Matches", "⚽"),
    MozzaCategoryTab(TAB_LOCAL_KE, "Kenya Local", "🇰🇪"),
    MozzaCategoryTab(TAB_NEWS, "News", "📰"),
    MozzaCategoryTab(TAB_ENTERTAINMENT, "Entertainment", "🎬"),
    MozzaCategoryTab(TAB_FAVORITES, "Favourites", "★"),
    MozzaCategoryTab(TAB_ALL, "All Channels", "📺"),
)

/**
 * BUJUU MOZZAtv: Curated live sports, East African local TV, news & entertainment.
 * Streamlined categories, live sports ticker, and one-tap direct native ExoPlayer playback.
 */
@Composable
fun LiveTvScreen(modifier: Modifier = Modifier) {
    var activeTab by rememberSaveable { mutableStateOf(TAB_SPORTS) }
    var query by rememberSaveable { mutableStateOf("") }
    var channels by remember { mutableStateOf<List<LiveChannel>>(emptyList()) }
    var matches by remember { mutableStateOf<List<LiveEvent>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var favorites by remember { mutableStateOf(LiveTvFavorites.store?.load().orEmpty()) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        loading = true
        channels = LiveTvRepository.channelsWithMz(null)
        matches = runCatching { LiveTvRepository.schedule(System.currentTimeMillis()) }.getOrDefault(emptyList())
        loading = false
    }

    val visibleChannels = channels.filter { channel ->
        val matchesTab = when (activeTab) {
            TAB_SPORTS -> channel.category == LiveCategory.Sports
            TAB_LOCAL_KE -> channel.country.equals("KE", ignoreCase = true)
            TAB_NEWS -> channel.category == LiveCategory.News
            TAB_ENTERTAINMENT -> channel.category in listOf(LiveCategory.Entertainment, LiveCategory.Movies, LiveCategory.Music)
            TAB_FAVORITES -> channel.key in favorites
            else -> true
        }
        val matchesQuery = query.isBlank() || channel.name.contains(query.trim(), ignoreCase = true)
        matchesTab && matchesQuery
    }

    fun toggleFavorite(channel: LiveChannel) {
        favorites = if (channel.key in favorites) favorites - channel.key else favorites + channel.key
        LiveTvFavorites.store?.save(favorites)
    }

    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 155.dp),
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 14.dp, bottom = 120.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "MOZZA",
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Black,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = "tv",
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Black,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                        Spacer(Modifier.width(8.dp))
                        LivePulseBadge()
                    }
                }

                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = {
                        Text(
                            "Search channels or matches...",
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                        )
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                        focusedBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.8f),
                        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f),
                    ),
                )

                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(vertical = 4.dp),
                ) {
                    items(MOZZA_TABS, key = { it.id }) { tab ->
                        val selected = activeTab == tab.id
                        FilterChip(
                            selected = selected,
                            onClick = { activeTab = tab.id },
                            label = { Text("${tab.icon} ${tab.label}", fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal) },
                            shape = RoundedCornerShape(12.dp),
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.25f),
                                selectedLabelColor = MaterialTheme.colorScheme.primary,
                                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                                labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            ),
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = selected,
                                borderColor = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent,
                                borderWidth = 1.5.dp,
                            ),
                        )
                    }
                }

                if ((activeTab == TAB_SPORTS || activeTab == TAB_ALL) && matches.isNotEmpty() && query.isBlank()) {
                    Text(
                        text = "LIVE MATCHES & FIXTURES",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(vertical = 2.dp),
                    ) {
                        items(matches, key = { it.title + it.time }) { event ->
                            MozzaMatchCard(
                                event = event,
                                onClick = {
                                    val firstChannel = event.channels.firstOrNull()
                                    if (firstChannel != null) {
                                        val matchChannel = channels.firstOrNull { it.daddyId == firstChannel.first }
                                        if (matchChannel != null) {
                                            scope.launch { LiveTvLauncher.play(matchChannel) }
                                        } else {
                                            NuvioToastController.show("Connecting to ${firstChannel.second}...")
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }

        if (loading) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                }
            }
        } else if (visibleChannels.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Text(
                    text = if (activeTab == TAB_FAVORITES) "Long-press any channel tile to add it to Favourites." else "No channels found.",
                    modifier = Modifier.fillMaxWidth().padding(48.dp),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            items(visibleChannels, key = { it.key }) { channel ->
                MozzaChannelCard(
                    channel = channel,
                    favorite = channel.key in favorites,
                    onClick = { scope.launch { LiveTvLauncher.play(channel) } },
                    onToggleFavorite = { toggleFavorite(channel) },
                )
            }
        }
    }
}

@Composable
private fun LivePulseBadge() {
    val transition = rememberInfiniteTransition()
    val alpha by transition.animateFloat(
        initialValue = 0.4f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(tween(800), RepeatMode.Reverse),
    )
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(Color(0xFFE50914).copy(alpha = 0.2f))
            .padding(horizontal = 6.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(Color(0xFFE50914))
                .alpha(alpha),
        )
        Text(
            text = "LIVE",
            fontSize = 10.sp,
            fontWeight = FontWeight.Black,
            color = Color(0xFFE50914),
            letterSpacing = 0.5.sp,
        )
    }
}

@Composable
private fun MozzaMatchCard(
    event: LiveEvent,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = Color(0xFF141A21),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.08f)),
        modifier = Modifier.width(220.dp),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = event.time.ifBlank { "LIVE NOW" },
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = "${event.channels.size} feeds",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = event.title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                color = Color.White,
            )
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun MozzaChannelCard(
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
        color = Color(0xFF12171E),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.07f)),
    ) {
        Column {
            Box(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .background(Color(0xFF0A0D12)),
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
                        color = Color.White.copy(alpha = 0.7f),
                    )
                }

                if (favorite) {
                    Text(
                        "★",
                        color = Color(0xFFFFD700),
                        fontSize = 16.sp,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(6.dp),
                    )
                }
            }

            Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                Text(
                    text = channel.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = Color.White,
                )
                Text(
                    text = channel.category.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                )
            }
        }
    }
}

/**
 * Starts live channels and matches in BUJUU's own player (Media3/ExoPlayer, PlayerRoute).
 * The engine checks every link in parallel and hands over the first one that answers.
 * Links that need segment unwrapping go to the native mz live player instead (also ExoPlayer).
 * No web player is used.
 */
object LiveTvLauncher {
    suspend fun play(channel: LiveChannel) {
        val engine = com.nuvio.app.features.mzkit.BujuuMz.engine
        val raw = channel.mzRaw
        if (engine != null && raw != null) {
            playResolved(engine, channel.name, com.nuvio.app.features.mzkit.BujuuMz.LIVE_CHANNEL, raw, channel.logo, channel.category.label, "bujuu-live:${channel.key}")
            return
        }
        val url = channel.streamUrl ?: run {
            NuvioToastController.show("Not available right now")
            return
        }
        openInBujuuPlayer(
            title = channel.name,
            url = url,
            headers = emptyMap(),
            streamType = null,
            poster = channel.logo,
            subtitle = channel.category.label,
            metaId = "bujuu-live:${channel.key}",
        )
    }

    /** Live match -> its mz-kit streams in BUJUU's player; "No stream for this match" otherwise. */
    suspend fun playMatch(home: String, away: String, title: String, nowMs: Long) {
        val engine = com.nuvio.app.features.mzkit.BujuuMz.engine
        if (engine == null) {
            NuvioToastController.show("No stream for this match")
            return
        }
        val mzMatches = com.nuvio.app.features.mzkit.BujuuMzSports.live(nowMs)
        val mzMatch = com.nuvio.app.features.mzkit.BujuuMzSports.find(mzMatches, home, away, title)
        if (mzMatch == null) {
            NuvioToastController.show("No stream for this match")
            return
        }
        playResolved(engine, title, com.nuvio.app.features.mzkit.BujuuMz.LIVE_MATCH, mzMatch.raw, null, "Live match", "bujuu-match:${mzMatch.id}")
    }

    private suspend fun playResolved(
        engine: com.nuvio.app.features.mzkit.BujuuMzEngine,
        title: String,
        kind: String,
        raw: String,
        poster: String?,
        subtitle: String,
        metaId: String,
    ) {
        NuvioToastController.show("Finding a working stream…")
        val link = runCatching { engine.pickLive(kind, raw) }.getOrNull()
        when {
            link == null -> NuvioToastController.show("Not available right now")
            link.unwrap -> engine.openLive(title, kind, raw, emptyList())
            else -> openInBujuuPlayer(
                title = title,
                url = link.url,
                headers = link.headers,
                streamType = link.type,
                poster = poster,
                subtitle = listOfNotNull(subtitle, link.quality.takeIf { it.isNotBlank() }).joinToString(" · "),
                metaId = metaId,
            )
        }
    }

    private fun openInBujuuPlayer(
        title: String,
        url: String,
        headers: Map<String, String>,
        streamType: String?,
        poster: String?,
        subtitle: String,
        metaId: String,
    ) {
        val open = BujuuLivePlayer.open ?: run {
            NuvioToastController.show("Not available right now")
            return
        }
        open(
            PlayerLaunch(
                profileId = ProfileRepository.activeProfileId,
                title = title,
                sourceUrl = url,
                sourceHeaders = headers,
                streamType = streamType,
                poster = poster,
                streamTitle = title,
                streamSubtitle = subtitle,
                providerName = "BUJUU Live TV",
                contentType = "tv",
                videoId = "bujuu-live:${url.hashCode()}",
                parentMetaId = metaId,
                parentMetaType = "tv",
            ),
        )
    }
}

