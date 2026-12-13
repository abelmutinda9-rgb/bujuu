package com.nuvio.app.features.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.catalog.CatalogTarget

/** BUJUU: genres menu on Home. Tapping a genre opens its full list. */
@Composable
fun BujuuGenreChips(
    horizontalPadding: Dp,
    onOpen: (HomeCatalogSection) -> Unit,
) {
    val addonState by AddonRepository.uiState.collectAsState()
    val manifestUrl = BujuuHomeRows.cinemetaManifestUrl(addonState.addons) ?: return
    val genres = remember { BujuuHomeRows.movieGenres }
    Column(modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp)) {
        Text(
            text = "Genres",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = horizontalPadding, vertical = 6.dp),
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = horizontalPadding),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(genres, key = { it }) { genre ->
                val interaction = remember { MutableInteractionSource() }
                val focused by interaction.collectIsFocusedAsState()
                val shape = RoundedCornerShape(20.dp)
                Text(
                    text = genre,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = if (focused) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .clip(shape)
                        .background(
                            if (focused) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceVariant,
                        )
                        .border(
                            width = if (focused) 2.dp else 0.dp,
                            color = MaterialTheme.colorScheme.primary,
                            shape = shape,
                        )
                        .clickable(interactionSource = interaction, indication = null) {
                            onOpen(
                                HomeCatalogSection(
                                    key = "bujuu-genre-$genre",
                                    title = "$genre Movies",
                                    subtitle = "",
                                    addonName = "BUJUU",
                                    target = CatalogTarget.Addon(
                                        manifestUrl = manifestUrl,
                                        contentType = "movie",
                                        catalogId = "top",
                                        genre = genre,
                                        supportsPagination = true,
                                    ),
                                    items = emptyList(),
                                    hasMore = true,
                                ),
                            )
                        }
                        .padding(horizontal = 16.dp, vertical = 9.dp),
                )
            }
        }
    }
}
