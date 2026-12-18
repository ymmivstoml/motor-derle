package com.stremio.mobile.presentation.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.stremio.mobile.core.theme.AccentCoral
import com.stremio.mobile.core.theme.AccentGold
import com.stremio.mobile.core.theme.AccentSuccess
import com.stremio.mobile.core.theme.AccentViolet
import com.stremio.mobile.core.theme.AppFont
import com.stremio.mobile.core.theme.OutlineSubtle
import com.stremio.mobile.core.theme.SurfaceElevated
import com.stremio.mobile.core.theme.TextMuted
import com.stremio.mobile.core.theme.TextPrimary
import com.stremio.mobile.data.model.CatalogItem
import com.stremio.mobile.presentation.components.PosterTile
import com.stremio.mobile.presentation.components.ShelfMode
import com.stremio.mobile.presentation.state.PersonUiState

private enum class PersonSort { Popular, Newest, Imdb }

/** Oyuncu / yonetmen / senarist sayfasi: fotograf, kisa bilgi ve filmleri / dizileri. */
@Composable
fun PersonScreen(
    person: PersonUiState,
    libraryItems: List<CatalogItem>,
    onBack: () -> Unit,
    onOpenItem: (CatalogItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    val works = person.works
    val movies = works?.movies.orEmpty()
    val series = works?.series.orEmpty()
    var seriesTab by rememberSaveable(person.name) { mutableStateOf(false) }
    val showSeries = seriesTab || (movies.isEmpty() && series.isNotEmpty())
    var sortChoice by rememberSaveable(person.name) { mutableStateOf(PersonSort.Popular) }

    val watchedIds = remember(libraryItems, movies, series) {
        (libraryItems.filter { it.watched }.map { it.id } +
            (movies + series).filter { it.watched }.map { it.id }).toHashSet()
    }
    val watchedCount = remember(watchedIds, movies, series) {
        (movies + series).map { it.id }.distinct().count { it in watchedIds }
    }
    val source = if (showSeries) series else movies
    val hasImdb = (movies + series).any { it.imdbRating?.toFloatOrNull() != null }
    val sort = if (!hasImdb && sortChoice == PersonSort.Imdb) PersonSort.Popular else sortChoice
    val shown = remember(source, sort) {
        when (sort) {
            PersonSort.Popular -> source
            PersonSort.Newest -> source.sortedByDescending { yearOf(it.releaseInfo) ?: Int.MIN_VALUE }
            PersonSort.Imdb -> source.sortedByDescending { it.imdbRating?.toFloatOrNull() ?: -1f }
        }
    }
    val photo = person.photo ?: works?.photo

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF07070D))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {},
    ) {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(112.dp),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 32.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding(),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(top = 56.dp, start = 8.dp, end = 8.dp),
                ) {
                    PersonPhoto(name = person.name, photo = photo)
                    Spacer(modifier = Modifier.height(14.dp))
                    Text(
                        text = person.name,
                        color = TextPrimary,
                        fontSize = 26.sp,
                        lineHeight = 31.sp,
                        fontWeight = FontWeight.ExtraBold,
                        fontFamily = AppFont.PLUS_JAKARTA_SANS.fontFamily,
                        letterSpacing = (-0.5).sp,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = roleLabel(person.role),
                        color = AccentViolet,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(AccentViolet.copy(alpha = 0.16f))
                            .padding(horizontal = 12.dp, vertical = 5.dp),
                    )
                    val bio = works?.bio
                    if (!bio.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(14.dp))
                        PersonBio(bio)
                    }
                    if (watchedCount > 0) {
                        Spacer(modifier = Modifier.height(12.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.Check, contentDescription = null, tint = AccentSuccess, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Bu kişiden $watchedCount yapım izledin",
                                color = AccentSuccess,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                    if (works?.isFuzzy == true) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.Info, contentDescription = null, tint = TextMuted, modifier = Modifier.size(14.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Sonuçlar yaklaşık olabilir", color = TextMuted, fontSize = 12.sp)
                        }
                    }
                }
            }

            when {
                person.isLoading -> item(span = { GridItemSpan(maxLineSpan) }) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 48.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(color = AccentCoral, strokeWidth = 3.dp, modifier = Modifier.size(34.dp))
                    }
                }

                movies.isEmpty() && series.isEmpty() -> item(span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        text = "Bu kişi için yapım bulunamadı",
                        color = TextMuted,
                        fontSize = 14.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 48.dp),
                    )
                }

                else -> {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Column(
                            modifier = Modifier.padding(top = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 4.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(SurfaceElevated)
                                    .padding(4.dp),
                            ) {
                                SegmentTab(
                                    label = "Filmler (${movies.size})",
                                    selected = !showSeries,
                                    onClick = { seriesTab = false },
                                    modifier = Modifier.weight(1f),
                                )
                                SegmentTab(
                                    label = "Diziler (${series.size})",
                                    selected = showSeries,
                                    onClick = { seriesTab = true },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.padding(horizontal = 4.dp),
                            ) {
                                SortChip("Popüler", sort == PersonSort.Popular) { sortChoice = PersonSort.Popular }
                                SortChip("Yeni → Eski", sort == PersonSort.Newest) { sortChoice = PersonSort.Newest }
                                if (hasImdb) {
                                    SortChip("IMDb", sort == PersonSort.Imdb) { sortChoice = PersonSort.Imdb }
                                }
                            }
                        }
                    }
                    if (shown.isEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Text(
                                text = if (showSeries) "Bu kişinin dizisi bulunamadı" else "Bu kişinin filmi bulunamadı",
                                color = TextMuted,
                                fontSize = 14.sp,
                                textAlign = TextAlign.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 32.dp),
                            )
                        }
                    }
                    items(shown, key = { it.type + "-" + it.id }) { work ->
                        WorkTile(
                            item = work,
                            watched = work.id in watchedIds,
                            onClick = { onOpenItem(work) },
                        )
                    }
                }
            }
        }

        // Geri dugmesi
        Box(
            modifier = Modifier
                .statusBarsPadding()
                .padding(12.dp)
                .size(42.dp)
                .clip(CircleShape)
                .background(Color(0x66000000))
                .border(1.dp, Color(0x26FFFFFF), CircleShape)
                .clickable(onClick = onBack),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                contentDescription = "Geri",
                tint = Color.White,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

private fun roleLabel(role: String): String = when (role.lowercase()) {
    "director" -> "Yönetmen"
    "writer" -> "Senarist"
    else -> "Oyuncu"
}

private fun yearOf(releaseInfo: String?): Int? =
    releaseInfo?.let { Regex("\\d{4}").find(it)?.value?.toIntOrNull() }

@Composable
private fun PersonPhoto(name: String, photo: String?) {
    Box(
        modifier = Modifier
            .size(96.dp)
            .clip(CircleShape)
            .background(Brush.linearGradient(listOf(Color(0xFF2A2340), Color(0xFF1B1B29))))
            .border(2.dp, Brush.linearGradient(listOf(AccentCoral, AccentGold)), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = initialsOf(name),
            color = TextMuted,
            fontSize = 30.sp,
            fontWeight = FontWeight.Bold,
        )
        if (!photo.isNullOrBlank()) {
            AsyncImage(
                model = photo,
                contentDescription = name,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(2.dp)
                    .clip(CircleShape),
            )
        }
    }
}

@Composable
private fun PersonBio(bio: String) {
    var expanded by rememberSaveable(bio) { mutableStateOf(false) }
    var overflows by remember(bio) { mutableStateOf(false) }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = bio,
            color = Color(0xFFDCD8E8),
            fontSize = 14.sp,
            lineHeight = 20.sp,
            maxLines = if (expanded) Int.MAX_VALUE else 3,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            onTextLayout = { if (!expanded) overflows = it.hasVisualOverflow },
        )
        if (overflows || expanded) {
            Text(
                text = if (expanded) "Daha az" else "Devamı",
                color = AccentViolet,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun SegmentTab(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (selected) AccentViolet else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (selected) Color.White else TextMuted,
            fontSize = 14.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
        )
    }
}

@Composable
private fun SortChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(999.dp)
    Text(
        text = label,
        color = if (selected) TextPrimary else TextMuted,
        fontSize = 13.sp,
        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
        modifier = Modifier
            .clip(shape)
            .background(if (selected) AccentViolet.copy(alpha = 0.22f) else SurfaceElevated)
            .border(1.dp, if (selected) AccentViolet.copy(alpha = 0.6f) else OutlineSubtle, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp),
    )
}

@Composable
private fun WorkTile(item: CatalogItem, watched: Boolean, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box {
            PosterTile(
                item = item,
                mode = if (item.type == "series") ShelfMode.Series else ShelfMode.Movie,
                onClick = onClick,
            )
            if (watched) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(AccentSuccess),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Outlined.Check, contentDescription = "İzlendi", tint = Color.White, modifier = Modifier.size(14.dp))
                }
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = item.name,
            color = TextPrimary,
            fontSize = 12.sp,
            lineHeight = 15.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.width(112.dp),
        )
        val year = yearOf(item.releaseInfo)
        if (year != null) {
            Text(text = year.toString(), color = TextMuted, fontSize = 11.sp)
        }
    }
}
