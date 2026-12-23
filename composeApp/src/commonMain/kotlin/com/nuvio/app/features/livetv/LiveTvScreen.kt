@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.nuvio.app.features.livetv

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.nuvio.app.core.ui.NuvioLoadingIndicator
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.features.mzkit.BujuuMz
import com.nuvio.app.features.mzkit.BujuuMzSports
import com.nuvio.app.features.mzkit.MzMatchInfo
import com.nuvio.app.features.player.PlayerLaunch
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.sports.BujuuLivePlayer
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.app_logo_wordmark
import org.jetbrains.compose.resources.painterResource
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.focusable
import androidx.compose.foundation.clickable
import com.nuvio.app.core.ui.PlatformBackHandler

/*
 * BUJUU Live TV: a player-first layout (player on top, info strip, groups on the left and a
 * numbered channel list on the right) in BUJUU's own colours and fonts from MaterialTheme.
 */

private const val GROUP_FAVOURITES = "fav"
private const val GROUP_ALL = "all"
private const val GROUP_LIVE_SPORTS = "live-sports"
private const val GROUP_LOCAL = "local"

private data class LiveGroup(val id: String, val label: String)

/** English first (default), English only, or every language in the sources' order. */
enum class LiveLanguageMode(val label: String) {
    EnglishFirst("English first"),
    EnglishOnly("English only"),
    All("All languages"),
}

/** One row in the "Live sports" group: an mz-kit match or a DaddyLive schedule entry. */
private data class LiveSportsRow(
    val key: String,
    val title: String,
    val subtitle: String,
    val logo: String?,
    val match: MzMatchInfo? = null,
    val channel: LiveChannel? = null,
)

/** What is on the player now. */
private data class NowPlaying(
    val key: String,
    val number: Int?,
    val name: String,
    val logo: String?,
    val subtitle: String,
    val request: LiveInlineRequest,
    val channel: LiveChannel? = null,
    val match: MzMatchInfo? = null,
)

private fun nowMs(): Long = kotlin.time.Clock.System.now().toEpochMilliseconds()

private fun LiveChannel.isEnglish() = language.equals("en", ignoreCase = true)

private fun List<LiveChannel>.byLanguage(mode: LiveLanguageMode): List<LiveChannel> = when (mode) {
    LiveLanguageMode.EnglishFirst -> sortedBy { if (it.isEnglish()) 0 else 1 }
    LiveLanguageMode.EnglishOnly -> filter { it.isEnglish() }
    LiveLanguageMode.All -> this
}

private fun LiveChannel.describe(): String =
    listOfNotNull(LiveTvRepository.languageName(language), category.label).joinToString(" · ")

private fun LiveChannel.toRequest() = LiveInlineRequest(
    id = "ch:$key:${nowMs()}",
    kind = if (mzRaw != null && BujuuMz.engine != null) BujuuMz.LIVE_CHANNEL else null,
    raw = if (BujuuMz.engine != null) mzRaw else null,
    directUrl = streamUrl,
)

@Composable
fun LiveTvScreen(modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    var countryCode by rememberSaveable { mutableStateOf(LiveTvRepository.localCountryCode()) }
    var languageMode by rememberSaveable { mutableStateOf(LiveLanguageMode.EnglishFirst) }
    var group by rememberSaveable { mutableStateOf(GROUP_LOCAL) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var menuOpen by remember { mutableStateOf(false) }
    var countryPicker by remember { mutableStateOf(false) }

    val initialCached = remember { LiveTvRepository.loadCachedChannels() }
    var allChannels by remember { mutableStateOf<List<LiveChannel>>(initialCached) }
    var localChannels by remember { mutableStateOf<List<LiveChannel>>(initialCached.filter { it.country == countryCode }) }
    var sportsRows by remember { mutableStateOf<List<LiveSportsRow>>(emptyList()) }
    var loading by remember { mutableStateOf(initialCached.isEmpty()) }
    var favorites by remember { mutableStateOf(LiveTvFavorites.store?.load().orEmpty()) }

    var now by remember { mutableStateOf<NowPlaying?>(null) }
    var previousChannel by remember { mutableStateOf<LiveChannel?>(null) }
    var inlineActive by remember { mutableStateOf(true) }
    var playerState by remember { mutableStateOf(LiveInlineState()) }
    var clock by remember { mutableStateOf(LiveTvPlatform.clockText?.invoke().orEmpty()) }

    // TV channel side-drawer state
    var tvDrawerOpen by rememberSaveable { mutableStateOf(false) }

    // TV direct channel-number dialing state (0-9)
    var dialedDigits by remember { mutableStateOf("") }
    var dialedMessage by remember { mutableStateOf<String?>(null) }
    val focusRequester = remember { FocusRequester() }
    // TV remote: the top bar (search, menu) and the search box get the remote's keys
    // themselves; the screen-wide shortcuts below only apply to the channel area.
    val searchFieldFocus = remember { FocusRequester() }
    val searchButtonFocus = remember { FocusRequester() }
    var topBarFocused by remember { mutableStateOf(false) }
    var screenFocused by remember { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    fun closeSearch() {
        searching = false
        query = ""
        keyboard?.hide()
        runCatching { focusRequester.requestFocus() }
    }
    LaunchedEffect(searching) {
        if (searching) {
            // Put the cursor in the box and bring up the keyboard as soon as search opens.
            delay(50)
            runCatching { searchFieldFocus.requestFocus() }
            keyboard?.show()
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            clock = LiveTvPlatform.clockText?.invoke().orEmpty()
            delay(20_000)
        }
    }

    LaunchedEffect(countryCode) {
        if (allChannels.isEmpty()) loading = true
        coroutineScope {
            val all = async { runCatching { LiveTvRepository.channelsWithMz(null) }.getOrDefault(emptyList()) }
            val local = async { runCatching { LiveTvRepository.channelsWithMz(countryCode) }.getOrDefault(emptyList()) }
            val sports = async { runCatching { loadSportsRows() }.getOrDefault(emptyList()) }
            val freshLocal = local.await()
            // Keep a logo we already had when a fresh list comes back without one
            // (the engine fills missing logos a moment after it answers).
            val knownLogos = allChannels.mapNotNull { c -> c.logo?.takeIf { it.isNotBlank() }?.let { c.key to it } }.toMap()
            fun LiveChannel.keepLogo() = if (logo.isNullOrBlank() && knownLogos[key] != null) copy(logo = knownLogos[key]) else this
            val freshAll = (all.await() + freshLocal).distinctBy { it.key }.map { it.keepLogo() }
            if (freshAll.isNotEmpty()) {
                allChannels = freshAll
                localChannels = freshLocal.map { it.keepLogo() }
                LiveTvRepository.saveCachedChannels(freshAll)
            }
            sportsRows = sports.await()
        }
        loading = false
    }

    // Stable channel numbers, like a TV: the order of the full list (English first).
    val numbered = remember(allChannels) {
        allChannels.byLanguage(LiveLanguageMode.EnglishFirst)
            .mapIndexed { i, c -> c.key to (i + 1) }
            .toMap()
    }

    val countryName = LiveTvRepository.countryName(countryCode)
    val groups = remember(countryName) {
        buildList {
            add(LiveGroup(GROUP_FAVOURITES, "★ Favourites"))
            add(LiveGroup(GROUP_ALL, "All"))
            add(LiveGroup(GROUP_LIVE_SPORTS, "⚽ Live sports"))
            add(LiveGroup(GROUP_LOCAL, countryName))
            listOf(
                LiveCategory.Sports, LiveCategory.Kids, LiveCategory.News, LiveCategory.Movies,
                LiveCategory.Entertainment, LiveCategory.Documentary, LiveCategory.Music,
                LiveCategory.Religion, LiveCategory.Shopping, LiveCategory.Weather,
            ).forEach { add(LiveGroup(it.name, it.label)) }
        }
    }

    val visible: List<LiveChannel> = run {
        val base = when (group) {
            GROUP_FAVOURITES -> allChannels.filter { it.key in favorites }
            GROUP_ALL -> allChannels
            GROUP_LOCAL -> localChannels
            GROUP_LIVE_SPORTS -> emptyList()
            else -> allChannels.filter { it.category.name == group }
        }
        val searched = if (query.isBlank()) base else allChannels.filter { it.name.contains(query.trim(), ignoreCase = true) }
        searched.byLanguage(languageMode)
    }

    fun play(channel: LiveChannel) {
        inlineActive = true
        if (now?.channel != null && now?.channel?.key != channel.key) {
            previousChannel = now?.channel
        }
        now = NowPlaying(
            key = channel.key,
            number = numbered[channel.key],
            name = channel.name,
            logo = channel.logo,
            subtitle = channel.describe(),
            request = channel.toRequest(),
            channel = channel,
        )
        LiveTvPlatform.saveLastChannelKey?.invoke(channel.key)
    }

    fun play(row: LiveSportsRow) {
        val match = row.match
        val channel = row.channel
        when {
            match != null && BujuuMz.engine != null -> {
                inlineActive = true
                now = NowPlaying(
                    key = row.key,
                    number = null,
                    name = row.title,
                    logo = row.logo,
                    subtitle = row.subtitle,
                    request = LiveInlineRequest(id = "m:${row.key}:${nowMs()}", kind = BujuuMz.LIVE_MATCH, raw = match.raw),
                    match = match,
                )
            }
            channel != null -> play(channel)
            else -> NuvioToastController.show("No stream for this match")
        }
    }

    fun toggleFavorite(channel: LiveChannel) {
        favorites = if (channel.key in favorites) favorites - channel.key else favorites + channel.key
        LiveTvFavorites.store?.save(favorites)
    }

    fun zap(step: Int) {
        val list = visible.ifEmpty { allChannels }
        if (list.isEmpty()) return
        val index = list.indexOfFirst { it.key == now?.key }
        val next = if (index < 0) 0 else (index + step).mod(list.size)
        play(list[next])
    }

    fun openFullScreen() {
        val current = now ?: return
        val link = playerState.current
        inlineActive = false
        scope.launch {
            when {
                link != null && !link.unwrap && !link.widevine -> LiveTvLauncher.openInBujuuPlayer(
                    title = current.name,
                    url = link.url,
                    headers = link.headers,
                    streamType = link.type,
                    poster = current.logo,
                    subtitle = listOfNotNull(current.subtitle.takeIf { it.isNotBlank() }, link.quality).joinToString(" · "),
                    metaId = "bujuu-live:${current.key}",
                    clearKeys = link.clearKeys,
                )
                current.match != null -> BujuuMz.engine?.openLive(current.name, BujuuMz.LIVE_MATCH, current.match.raw, emptyList())
                current.channel?.mzRaw != null && BujuuMz.engine != null ->
                    BujuuMz.engine?.openLive(current.name, BujuuMz.LIVE_CHANNEL, current.channel.mzRaw, emptyList())
                current.channel != null -> LiveTvLauncher.play(current.channel)
            }
        }
    }

    // Start the last saved channel (or first local channel on first launch), like a real TV.
    LaunchedEffect(localChannels, allChannels) {
        if (now == null) {
            val savedKey = LiveTvPlatform.readLastChannelKey?.invoke()
            val saved = if (!savedKey.isNullOrBlank()) allChannels.firstOrNull { it.key == savedKey } else null
            val first = saved ?: localChannels.byLanguage(languageMode).firstOrNull() ?: allChannels.byLanguage(languageMode).firstOrNull()
            if (first != null) play(first)
        }
    }


    fun commitDialed() {
        val digits = dialedDigits
        dialedDigits = ""
        if (digits.isBlank()) return
        val num = digits.toIntOrNull()
        if (num == null) return
        if (num == 0) {
            // "0" recalls previous channel
            val prev = previousChannel
            if (prev != null) {
                play(prev)
                dialedMessage = "Recalled ${prev.name}"
            } else {
                dialedMessage = "No previous channel"
            }
            return
        }
        val target = allChannels.firstOrNull { numbered[it.key] == num }
        if (target != null) {
            play(target)
            dialedMessage = "Ch $num: ${target.name}"
        } else {
            dialedMessage = "Channel $num not found"
        }
    }

    fun handleDigit(d: String) {
        dialedMessage = null
        val next = (dialedDigits + d).take(4)
        dialedDigits = next
    }

    LaunchedEffect(dialedDigits) {
        if (dialedDigits.isNotEmpty()) {
            delay(1800L)
            commitDialed()
        }
    }

    LaunchedEffect(dialedMessage) {
        if (dialedMessage != null) {
            delay(2500L)
            dialedMessage = null
        }
    }

    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
    }

    val colors = MaterialTheme.colorScheme
    Box(
        modifier = modifier
            .fillMaxSize()
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                if (searching) {
                    // Typing goes to the search box: numbers type, OK/Enter search, Back closes search.
                    return@onPreviewKeyEvent if (event.key == Key.Back || event.key == Key.Escape) {
                        closeSearch(); true
                    } else false
                }
                if (topBarFocused) {
                    // Let the search and menu buttons get OK, Left and Right normally.
                    return@onPreviewKeyEvent when (event.key) {
                        Key.ChannelUp -> { zap(-1); true }
                        Key.ChannelDown -> { zap(1); true }
                        else -> false
                    }
                }
                when (event.key) {
                    Key.DirectionUp -> {
                        // From the channel area, Up reaches the search button in the top bar.
                        if (screenFocused && !tvDrawerOpen && dialedDigits.isEmpty()) {
                            runCatching { searchButtonFocus.requestFocus() }.isSuccess
                        } else false
                    }
                    Key.ChannelUp -> { zap(-1); true }
                    Key.ChannelDown -> { zap(1); true }
                    Key.DirectionLeft -> {
                        if (!tvDrawerOpen) { tvDrawerOpen = true; true } else false
                    }
                    Key.DirectionCenter, Key.Enter -> {
                        if (dialedDigits.isNotEmpty()) {
                            commitDialed()
                            true
                        } else if (!tvDrawerOpen) {
                            tvDrawerOpen = true
                            true
                        } else {
                            false
                        }
                    }
                    Key.Back, Key.Escape -> {
                        if (dialedDigits.isNotEmpty()) {
                            dialedDigits = ""
                            dialedMessage = null
                            true
                        } else if (tvDrawerOpen) {
                            tvDrawerOpen = false
                            true
                        } else {
                            false
                        }
                    }
                    Key.Zero, Key.NumPad0 -> { handleDigit("0"); true }
                    Key.One, Key.NumPad1 -> { handleDigit("1"); true }
                    Key.Two, Key.NumPad2 -> { handleDigit("2"); true }
                    Key.Three, Key.NumPad3 -> { handleDigit("3"); true }
                    Key.Four, Key.NumPad4 -> { handleDigit("4"); true }
                    Key.Five, Key.NumPad5 -> { handleDigit("5"); true }
                    Key.Six, Key.NumPad6 -> { handleDigit("6"); true }
                    Key.Seven, Key.NumPad7 -> { handleDigit("7"); true }
                    Key.Eight, Key.NumPad8 -> { handleDigit("8"); true }
                    Key.Nine, Key.NumPad9 -> { handleDigit("9"); true }
                    else -> false
                }
            },
    ) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .focusRequester(focusRequester)
            .onFocusChanged { screenFocused = it.isFocused }
            .focusable(),
    ) {
        // ---------------------------------------------------------------- top bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.surface)
                .padding(start = 16.dp, end = 4.dp)
                .height(56.dp)
                .onFocusChanged { topBarFocused = it.hasFocus },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (searching) {
                TextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.weight(1f).focusRequester(searchFieldFocus),
                    singleLine = true,
                    placeholder = { Text("Search channels", color = colors.onSurfaceVariant) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                    textStyle = MaterialTheme.typography.bodyLarge,
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                        focusedIndicatorColor = colors.primary,
                        unfocusedIndicatorColor = colors.outline,
                        cursorColor = colors.primary,
                    ),
                )
                IconButton(onClick = { closeSearch() }) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close search", tint = colors.onSurface)
                }
            } else {
                Image(
                    painter = painterResource(Res.drawable.app_logo_wordmark),
                    contentDescription = "BUJUU",
                    modifier = Modifier.height(26.dp),
                    contentScale = ContentScale.Fit,
                )
                Spacer(Modifier.weight(1f))
                Text(clock, style = MaterialTheme.typography.titleMedium, color = colors.onSurfaceVariant)
                IconButton(onClick = { searching = true }, modifier = Modifier.focusRequester(searchButtonFocus)) {
                    Icon(Icons.Rounded.Search, contentDescription = "Search", tint = colors.onSurface)
                }
            }
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(Icons.Rounded.MoreVert, contentDescription = "Menu", tint = colors.onSurface)
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    LiveLanguageMode.entries.forEach { mode ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    (if (mode == languageMode) "✓ " else "    ") + mode.label,
                                    color = if (mode == languageMode) colors.primary else colors.onSurface,
                                )
                            },
                            onClick = { languageMode = mode; menuOpen = false },
                        )
                    }
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text("Country: $countryName") },
                        onClick = { menuOpen = false; countryPicker = true },
                    )
                    now?.channel?.let { channel ->
                        DropdownMenuItem(
                            text = { Text(if (channel.key in favorites) "Remove from Favourites" else "Add to Favourites") },
                            onClick = { toggleFavorite(channel); menuOpen = false },
                        )
                    }
                }
            }
        }

        // ---------------------------------------------------------------- player
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .background(Color.Black)
                .pointerInput(now?.key) {
                    var total = 0f
                    detectVerticalDragGestures(
                        onDragStart = { total = 0f },
                        onDragEnd = {
                            if (total < -120f) zap(1) else if (total > 120f) zap(-1)
                        },
                        onVerticalDrag = { _, amount -> total += amount },
                    )
                }
                .combinedClickable(onClick = { if (inlineActive) openFullScreen() else now?.let { inlineActive = true } }),
            contentAlignment = Alignment.Center,
        ) {
            val current = now
            val host = LiveTvPlatform.inlinePlayer
            if (current != null && inlineActive && host != null) {
                host(current.request, Modifier.fillMaxSize()) { playerState = it }
                if (playerState.loading) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        NuvioLoadingIndicator(color = colors.primary, modifier = Modifier.size(40.dp), active = true)
                        if (playerState.weak) {
                            Spacer(Modifier.height(10.dp))
                            Text("Weak connection, still trying…", color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                } else if (playerState.failed) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier.padding(16.dp),
                    ) {
                        Text(
                            "Channel currently unavailable",
                            color = Color.White.copy(alpha = 0.9f),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                        )
                        Spacer(Modifier.height(8.dp))
                        Surface(
                            onClick = { current.channel?.let { play(it) } },
                            shape = RoundedCornerShape(20.dp),
                            color = colors.primary,
                            contentColor = Color.Black,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                            ) {
                                Icon(Icons.Rounded.PlayArrow, contentDescription = "Retry", modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Retry", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            } else if (current != null) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = "Play", tint = Color.White, modifier = Modifier.size(56.dp))
            } else if (loading) {
                CircularProgressIndicator(color = colors.primary, modifier = Modifier.size(40.dp))
            }
        }

        // ---------------------------------------------------------------- info strip
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.surface)
                .padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                now?.number?.let {
                    Text("$it", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = colors.primary)
                    Spacer(Modifier.width(12.dp))
                }
                ChannelLogo(now?.logo, now?.name.orEmpty(), Modifier.size(width = 40.dp, height = 28.dp))
                Spacer(Modifier.width(10.dp))
                Text(
                    now?.name ?: if (loading) "Loading channels…" else "Pick a channel",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val sub = now?.subtitle.orEmpty()
            if (sub.isNotBlank()) {
                Text(sub, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
            }
        }
        HorizontalDivider(color = colors.outline)

        // ---------------------------------------------------------------- groups + channels
        Row(Modifier.fillMaxWidth().weight(1f)) {
            LazyColumn(
                modifier = Modifier
                    .width(124.dp)
                    .fillMaxHeight()
                    .background(colors.background),
                contentPadding = PaddingValues(bottom = 120.dp),
            ) {
                items(groups, key = { it.id }) { g ->
                    GroupRow(
                        label = g.label,
                        selected = g.id == group && query.isBlank(),
                        onClick = { group = g.id; query = ""; searching = false },
                    )
                }
            }
            Box(Modifier.width(1.dp).fillMaxHeight().background(colors.outline))
            val listState = rememberLazyListState()
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxHeight(),
                contentPadding = PaddingValues(bottom = 120.dp),
            ) {
                when {
                    loading -> item {
                        Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = colors.primary)
                        }
                    }
                    group == GROUP_LIVE_SPORTS && query.isBlank() -> {
                        if (sportsRows.isEmpty()) {
                            item { EmptyNote("No live matches right now.") }
                        } else {
                            items(sportsRows, key = { it.key }) { row ->
                                ChannelRow(
                                    number = null,
                                    logo = row.logo,
                                    name = row.title,
                                    subtitle = row.subtitle,
                                    playing = row.key == now?.key,
                                    favourite = false,
                                    onClick = { play(row) },
                                    onLongClick = {},
                                )
                            }
                        }
                    }
                    visible.isEmpty() -> item {
                        EmptyNote(
                            when {
                                group == GROUP_FAVOURITES && query.isBlank() -> "Long-press a channel to add it to Favourites."
                                languageMode == LiveLanguageMode.EnglishOnly -> "No English channels here. Switch to All languages in the menu."
                                else -> "No channels here right now."
                            },
                        )
                    }
                    else -> itemsIndexed(visible, key = { _, c -> c.key }) { _, channel ->
                        ChannelRow(
                            number = numbered[channel.key],
                            logo = channel.logo,
                            name = channel.name,
                            subtitle = channel.describe(),
                            playing = channel.key == now?.key,
                            favourite = channel.key in favorites,
                            onClick = { play(channel) },
                            onLongClick = { toggleFavorite(channel) },
                        )
                    }
                }
            }
        }
    }


    // ---------------------------------------------------------------- TV Number dialing HUD overlay
    if (dialedDigits.isNotEmpty() || dialedMessage != null) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = 70.dp, end = 24.dp),
            contentAlignment = Alignment.TopEnd,
        ) {
            Surface(
                color = Color.Black.copy(alpha = 0.85f),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, colors.primary),
                shadowElevation = 8.dp,
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (dialedDigits.isNotEmpty()) {
                        Text(
                            text = dialedDigits,
                            style = MaterialTheme.typography.displaySmall,
                            fontWeight = FontWeight.Bold,
                            color = colors.primary,
                        )
                        Text(
                            text = "Press OK or wait to switch",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.7f),
                        )
                    }
                    if (dialedMessage != null) {
                        Text(
                            text = dialedMessage.orEmpty(),
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------- Translucent TV Side Drawer (MOZZAtv style with BUJUU theme)
    if (tvDrawerOpen) {
        PlatformBackHandler(enabled = true) { tvDrawerOpen = false }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.55f))
                .clickable { tvDrawerOpen = false },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(0.60f)
                    .background(colors.surface.copy(alpha = 0.94f))
                    .clickable(enabled = false) {}, // prevent dismiss on drawer content click
            ) {
                // Left category column
                LazyColumn(
                    modifier = Modifier
                        .width(130.dp)
                        .fillMaxHeight()
                        .background(colors.background.copy(alpha = 0.85f)),
                    contentPadding = PaddingValues(vertical = 12.dp),
                ) {
                    items(groups, key = { it.id }) { g ->
                        GroupRow(
                            label = g.label,
                            selected = g.id == group,
                            onClick = { group = g.id },
                        )
                    }
                }

                Box(Modifier.width(1.dp).fillMaxHeight().background(colors.outline))

                // Right channel column
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    contentPadding = PaddingValues(vertical = 8.dp, horizontal = 8.dp),
                ) {
                    itemsIndexed(visible, key = { _, c -> c.key }) { _, channel ->
                        ChannelRow(
                            number = numbered[channel.key],
                            logo = channel.logo,
                            name = channel.name,
                            subtitle = channel.describe(),
                            playing = channel.key == now?.key,
                            favourite = channel.key in favorites,
                            onClick = {
                                play(channel)
                                tvDrawerOpen = false
                            },
                            onLongClick = { toggleFavorite(channel) },
                        )
                    }
                }
            }
        }
    }

    } // end root Box

    if (countryPicker) {
        AlertDialog(
            onDismissRequest = { countryPicker = false },
            confirmButton = { TextButton(onClick = { countryPicker = false }) { Text("Close") } },
            title = { Text("Country") },
            text = {
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(LiveTvRepository.orderedCountries(), key = { it.code }) { c ->
                        Text(
                            "${c.flag}  ${c.name}",
                            color = if (c.code == countryCode) colors.primary else colors.onSurface,
                            fontWeight = if (c.code == countryCode) FontWeight.Bold else FontWeight.Normal,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .combinedClickable(onClick = {
                                    countryCode = c.code
                                    group = GROUP_LOCAL
                                    countryPicker = false
                                })
                                .padding(vertical = 12.dp, horizontal = 8.dp),
                        )
                    }
                }
            },
        )
    }
}

/** Live matches: mz-kit's merged live matches (English streams tried first), then DaddyLive's schedule. */
private suspend fun loadSportsRows(): List<LiveSportsRow> = coroutineScope {
    val mz = async { runCatching { BujuuMzSports.live(nowMs()) }.getOrDefault(emptyList()) }
    val daddy = async { runCatching { LiveTvRepository.schedule(nowMs()) }.getOrDefault(emptyList()) }
    val mzRows = mz.await().map { m ->
        LiveSportsRow(
            key = "m:${m.id}",
            title = m.title.ifBlank { listOfNotNull(m.home, m.away).joinToString(" vs ") },
            subtitle = listOfNotNull(m.league, m.score, m.clock, "${m.sourceCount} streams".takeIf { m.sourceCount > 0 })
                .joinToString(" · "),
            logo = m.homeLogo,
            match = m,
        )
    }
    val seen = mzRows.map { it.title.lowercase() }.toMutableSet()
    val daddyRows = daddy.await().mapNotNull { e ->
        if (!seen.add(e.title.lowercase())) return@mapNotNull null
        val (id, name) = e.channels.firstOrNull() ?: return@mapNotNull null
        LiveSportsRow(
            key = "d:${e.title}:${e.time}",
            title = e.title,
            subtitle = listOf(e.time.ifBlank { "Live" }, name).joinToString(" · "),
            logo = null,
            channel = LiveChannel(
                key = "dlhd:$id",
                name = name,
                logo = null,
                country = null,
                category = LiveCategory.Sports,
                daddyId = id,
            ),
        )
    }
    mzRows + daddyRows
}

@Composable
private fun GroupRow(label: String, selected: Boolean, onClick: () -> Unit) {


    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(60.dp)
            .background(if (focused) colors.primary.copy(alpha = 0.18f) else Color.Transparent)
            .combinedClickable(interactionSource = interaction, indication = null, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .width(3.dp)
                .fillMaxHeight(0.55f)
                .background(if (selected) colors.primary else Color.Transparent),
        )
        Text(
            label,
            modifier = Modifier.padding(start = 14.dp, end = 8.dp),
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            color = if (selected) colors.onSurface else colors.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun ChannelRow(
    number: Int?,
    logo: String?,
    name: String,
    subtitle: String,
    playing: Boolean,
    favourite: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {


    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(78.dp)
                .background(if (focused) colors.primary.copy(alpha = 0.18f) else Color.Transparent)
                .border(BorderStroke(2.dp, if (focused) colors.primary else Color.Transparent))
                .combinedClickable(
                    interactionSource = interaction,
                    indication = null,
                    onClick = onClick,
                    onLongClick = onLongClick,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .width(3.dp)
                    .fillMaxHeight()
                    .background(if (playing) colors.primary else Color.Transparent),
            )
            Text(
                number?.toString() ?: "",
                modifier = Modifier.width(52.dp).padding(start = 14.dp),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (playing) colors.primary else colors.onSurface,
            )
            ChannelLogo(logo, name, Modifier.size(width = 46.dp, height = 46.dp))
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f).padding(end = 10.dp)) {
                Text(
                    (if (favourite) "★ " else "") + name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle.isNotBlank()) {
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        HorizontalDivider(color = colors.outline)
    }
}

@Composable
private fun ChannelLogo(logo: String?, name: String, modifier: Modifier) {


    val colors = MaterialTheme.colorScheme
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(colors.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        if (logo != null) {
            AsyncImage(
                model = logo,
                contentDescription = name,
                modifier = Modifier.fillMaxSize().padding(3.dp),
                contentScale = ContentScale.Fit,
            )
        } else if (name.isNotBlank()) {
            Text(
                name.split(' ').filter { it.isNotBlank() }.take(2).joinToString("") { it.take(1) }.uppercase(),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = colors.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun EmptyNote(text: String) {
    Text(
        text,
        modifier = Modifier.fillMaxWidth().padding(28.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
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
        val link = runCatching { engine.pickLive(kind, raw) }.getOrNull()
        when {
            link == null -> NuvioToastController.show("Not available right now")
            // Unwrapping and Widevine are handled by the mz live player (also ExoPlayer).
            link.unwrap || link.drmScheme == "widevine" -> engine.openLive(title, kind, raw, emptyList())
            else -> openInBujuuPlayer(
                title = title,
                url = link.url,
                headers = link.headers,
                streamType = link.type,
                poster = poster,
                subtitle = listOfNotNull(subtitle, link.quality.takeIf { it.isNotBlank() }).joinToString(" · "),
                metaId = metaId,
                clearKeys = link.clearKeys,
            )
        }
    }

    internal fun openInBujuuPlayer(
        title: String,
        url: String,
        headers: Map<String, String>,
        streamType: String?,
        poster: String?,
        subtitle: String,
        metaId: String,
        clearKeys: String? = null,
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
                // ClearKey links: the player reads the keys from the stream's hints and uses ExoPlayer.
                stream = clearKeys?.let { keys ->
                    com.nuvio.app.features.streams.StreamItem(
                        name = title,
                        title = subtitle,
                        url = url,
                        addonName = "BUJUU Live TV",
                        addonId = "bujuu-live",
                        streamType = streamType,
                        behaviorHints = com.nuvio.app.features.streams.StreamBehaviorHints(
                            clearKeys = keys,
                            proxyHeaders = com.nuvio.app.features.streams.StreamProxyHeaders(request = headers),
                        ),
                    )
                },
            ),
        )
    }
}

