package com.stremio.mobile.presentation.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.stremio.mobile.core.theme.AccentPurple
import com.stremio.mobile.core.theme.GlassSurface
import com.stremio.mobile.core.theme.MutedText
import com.stremio.mobile.core.theme.StremioBackgroundBrush
import com.stremio.mobile.data.model.EpisodeOption
import com.stremio.mobile.data.model.StreamOption
import com.stremio.mobile.data.model.StreamSortCriterion
import com.stremio.mobile.data.model.parseSeedCount
import com.stremio.mobile.data.model.parseSizeBytes
import com.stremio.mobile.data.model.qualityScore
import com.stremio.mobile.presentation.components.ThemedCard
import com.stremio.mobile.presentation.components.ThemedChip
import com.stremio.mobile.presentation.components.ThemedIconButton
import com.stremio.mobile.presentation.state.StreamsUiState

@Composable
fun StreamsSheet(
    state: StreamsUiState,
    preferredQuality: String,
    onBack: () -> Unit,
    onSelect: (StreamOption) -> Unit,
    onSelectEpisode: (EpisodeOption) -> Unit,
    onSelectSeason: (Int) -> Unit,
    onSelectProvider: (String?) -> Unit,
    onSelectSortCriterion: (StreamSortCriterion) -> Unit,
    modifier: Modifier = Modifier,
    onDownload: ((StreamOption) -> Unit)? = null,
    onRetry: (() -> Unit)? = null,
    onDownloadSeason: ((StreamOption) -> Unit)? = null,
    onStartSeasonDownload: ((Int) -> Unit)? = null,
    onToggleEpisodeWatched: ((EpisodeOption) -> Unit)? = null,
) {
    // Dizide torrent kaynagina indir denince: sadece bu bolum mu, tum sezon mu?
    var downloadChoice by remember { mutableStateOf<StreamOption?>(null) }
    downloadChoice?.let { option ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { downloadChoice = null },
            title = { Text("İndir") },
            text = {
                Text(
                    "Sadece bu bölümü mü, yoksa bu paketten bütün sezonu mu indireyim? " +
                        "Sezon indirmesinde bölümler sırayla iner."
                )
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    downloadChoice = null
                    onDownloadSeason?.invoke(option)
                }) { Text("Bütün sezon") }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = {
                    downloadChoice = null
                    onDownload?.invoke(option)
                }) { Text("Sadece bu bölüm") }
            },
        )
    }
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(StremioBackgroundBrush)
            .windowInsetsPadding(WindowInsets.statusBars)
            .padding(horizontal = 18.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Header
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            ThemedIconButton(
                imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                contentDescription = "Back",
                onClick = onBack,
                modifier = Modifier
                    .size(40.dp),
                containerColor = GlassSurface,
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (state.showingEpisodes) "Episodes" else "Streams",
                    color = Color.White,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.ExtraBold,
                )
                state.forItem?.let {
                    Text(
                        text = buildString {
                            append(it.name)
                            state.selectedEpisodeLabel?.let { label ->
                                append(" · $label")
                            }
                        },
                        color = MutedText,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                state.releaseDateLabel?.takeIf { it.isNotBlank() }?.let { releaseDate ->
                    Text(
                        text = "Released $releaseDate",
                        color = MutedText,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (state.isResolving) {
                CircularProgressIndicator(color = AccentPurple, modifier = Modifier.size(24.dp))
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

        when {
            state.error != null && state.streams.isEmpty() && state.episodes.isEmpty() -> {
                StreamsMessage(
                    message = state.error,
                    onRetry = onRetry,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                )
            }
            state.isLoading && state.streams.isEmpty() && state.episodes.isEmpty() -> {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    CircularProgressIndicator(color = AccentPurple, modifier = Modifier.size(36.dp))
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = if (state.isSeries) "Bölümler yükleniyor…" else "Eklentilerden kaynaklar aranıyor…",
                        color = MutedText,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium
                    )
                    PendingAddonsLine(state.pendingAddons)
                }
            }
            state.showingEpisodes -> {
                // Season selector row
                if (state.seasons.size > 1) {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(end = 8.dp),
                    ) {
                        items(state.seasons) { season ->
                            val selected = season == state.selectedSeason
                            ThemedChip(
                                selected = selected,
                                onClick = { onSelectSeason(season) },
                            ) {
                                Text(
                                    text = "Season $season",
                                    color = if (selected) Color.White else MutedText,
                                    fontSize = 13.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                )
                            }
                        }
                    }
                }
                // Sezon indirme: once bir sezon paketi secilir, o paketten butun sezon iner.
                val seasonForDownload = state.selectedSeason
                if (onStartSeasonDownload != null && seasonForDownload != null && seasonForDownload > 0) {
                    androidx.compose.material3.OutlinedButton(
                        onClick = { onStartSeasonDownload(seasonForDownload) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("⬇  $seasonForDownload. sezonu indir", color = Color.White, fontSize = 14.sp)
                    }
                }
                // Episode list filtered by selected season
                val filteredEpisodes = state.episodes.filter {
                    state.selectedSeason == null || it.season == state.selectedSeason
                }
                val listState = rememberLazyListState()
                val targetIndex = remember(filteredEpisodes) {
                    val currentIndex = filteredEpisodes.indexOfFirst { it.isCurrent }
                    if (currentIndex != -1) {
                        currentIndex
                    } else {
                        filteredEpisodes.indexOfLast { it.watched }
                    }
                }
                LaunchedEffect(targetIndex) {
                    if (targetIndex != -1) {
                        listState.scrollToItem(targetIndex)
                    } else {
                        listState.scrollToItem(0)
                    }
                }
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                ) {
                    items(filteredEpisodes, key = { it.videoId }) { episode ->
                        EpisodeRow(
                            episode = episode,
                            onClick = { onSelectEpisode(episode) },
                            onLongClick = onToggleEpisodeWatched?.let { cb -> { cb(episode) } },
                        )
                    }
                }
            }
            else -> {
                // Loading streams for a selected episode
                if (!state.isLoading && state.streams.isEmpty() && state.error != null) {
                    // Bolum secildi ama kaynak gelmedi: onceden bos bir liste gorunuyordu.
                    StreamsMessage(
                        message = state.error,
                        onRetry = onRetry,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    )
                } else if (state.isLoading) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        CircularProgressIndicator(color = AccentPurple, modifier = Modifier.size(36.dp))
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = "Eklentilerden kaynaklar aranıyor…",
                            color = MutedText,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium
                        )
                        PendingAddonsLine(state.pendingAddons)
                    }
                } else {
                    val providers = remember(state.streams) { state.streams.map { it.addonTitle }.distinct() }
                    val visibleStreams = remember(state.streams, state.selectedProvider, state.sortCriterion, preferredQuality) {
                        state.streams
                            .filter { state.selectedProvider == null || it.addonTitle == state.selectedProvider }
                            .let { filtered ->
                                when (state.sortCriterion) {
                                    StreamSortCriterion.DEFAULT -> filtered
                                    StreamSortCriterion.SEEDS -> filtered.sortedByDescending { parseSeedCount(it.seeds) }
                                    StreamSortCriterion.SIZE -> filtered.sortedByDescending { parseSizeBytes(it.size) }
                                    // Ayni kalitedekiler arasinda seed'i cok olan ustte: daha hizli acilir.
                                    StreamSortCriterion.QUALITY -> filtered.sortedWith(
                                        compareByDescending<com.stremio.mobile.data.model.StreamOption> { qualityScore(it.quality, preferredQuality) }
                                            .thenByDescending { parseSeedCount(it.seeds) }
                                    )
                                }
                            }
                    }

                    state.seasonDownloadSeason?.let { season ->
                        Text(
                            text = "Sezon $season indirme: bir sezon paketi seç (adında \"Season\", \"" +
                                String.format(java.util.Locale.US, "S%02d", season) + "\" ya da \"Complete\" geçen, " +
                                "büyük boyutlu torrent). Seçtiğin paketten bütün bölümler sırayla iner.",
                            color = Color.White,
                            fontSize = 13.sp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(AccentPurple.copy(alpha = 0.25f), RoundedCornerShape(12.dp))
                                .padding(12.dp),
                        )
                    }

                    if (providers.size > 1 || state.sortCriterion != StreamSortCriterion.DEFAULT) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (providers.size > 1) {
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    item {
                                        FilterChip(label = "All", selected = state.selectedProvider == null, onClick = { onSelectProvider(null) })
                                    }
                                    items(providers) { provider ->
                                        FilterChip(label = provider, selected = state.selectedProvider == provider, onClick = { onSelectProvider(provider) })
                                    }
                                }
                            }
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(StreamSortCriterion.entries.toList()) { criterion ->
                                    FilterChip(
                                        label = "Sort: ${criterion.label}",
                                        selected = state.sortCriterion == criterion,
                                        onClick = { onSelectSortCriterion(criterion) },
                                    )
                                }
                            }
                        }
                    }

                    // Liste acilirken kaynaklar parca parca gelip yeniden siralaniyor. Satirlar
                    // torrent kimligine gore anahtarlaninca ekran, en ustte duran torrenti takip
                    // edip (o alta dusunce) listenin sonuna kayiyordu. Artik sira numarasina gore:
                    // en ustteysen en ustte kalirsin. Siralama/eklenti degisince de en uste donulur.
                    val streamListState = rememberLazyListState()
                    LaunchedEffect(state.sortCriterion, state.selectedProvider) {
                        streamListState.scrollToItem(0)
                    }
                    LazyColumn(
                        state = streamListState,
                        contentPadding = PaddingValues(bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    ) {
                        items(visibleStreams) { option ->
                            StreamRow(
                                option = option,
                                enabled = !state.isResolving,
                                onSelect = {
                                    if (state.seasonDownloadSeason != null && onDownloadSeason != null) {
                                        onDownloadSeason(option)
                                    } else {
                                        onSelect(option)
                                    }
                                },
                                onDownload = onDownload?.let { cb ->
                                    {
                                        val seasonable = onDownloadSeason != null && state.isSeries &&
                                            option.core.stream.source is com.stremio.core.types.resource.Stream.Source.Tramvai
                                        if (seasonable) downloadChoice = option else cb(option)
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StreamsMessage(
    message: String,
    onRetry: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = message,
            color = Color(0xFFFFC66D),
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        if (onRetry != null) {
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = "Tekrar dene",
                color = Color.White,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(AccentPurple)
                    .clickable(onClick = onRetry)
                    .padding(horizontal = 22.dp, vertical = 10.dp),
            )
        }
    }
}

@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun EpisodeRow(
    episode: EpisodeOption,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
) {
    ThemedCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 14.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(if (episode.isCurrent) Color(0x332A2042) else Color.Transparent)
                .combinedClickable(onClick = onClick, onLongClick = onLongClick)
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
        Box(
            modifier = Modifier
                .width(86.dp)
                .height(48.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFF202033)),
        ) {
            if (!episode.thumbnail.isNullOrBlank()) {
                AsyncImage(
                    model = episode.thumbnail,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "E${episode.episode}",
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(5.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(if (episode.isCurrent) AccentPurple else Color(0xB3000000))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(
                    text = "E${episode.episode}",
                    color = Color.White,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "E${episode.episode}. ${episode.title}",
                color = if (episode.watched) Color.White.copy(alpha = 0.55f) else Color.White,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            episode.releaseDate?.takeIf { it.isNotBlank() }?.let { releaseDate ->
                Text(
                    text = releaseDate,
                    color = MutedText,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
            val partial = episode.progress?.takeIf { !episode.watched && it > 0.01f && it < 0.95f }
            if (partial != null) {
                // Yarim kalan bolum: ince ilerleme cubugu.
                Box(
                    modifier = Modifier
                        .width(44.dp)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.15f))
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(partial)
                            .height(4.dp)
                            .background(AccentPurple)
                    )
                }
            }
            if (episode.watched) {
                // Izlenen bolum: acik "Izlendi" etiketi.
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(99.dp))
                        .background(AccentPurple.copy(alpha = 0.85f))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("✓ İzlendi", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun StreamRow(
    option: StreamOption,
    enabled: Boolean,
    onSelect: () -> Unit,
    onDownload: (() -> Unit)? = null,
) {
    ThemedCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 16.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = enabled, onClick = onSelect)
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(AccentPurple),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Outlined.PlayArrow,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(22.dp),
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Quality Badge (if available, e.g. 4K, 1080p)
                option.quality?.let { qual ->
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color(0xFF3B3B4F))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = qual.uppercase(),
                            color = Color.White,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                // Addon Provider Badge
                if (option.addonTitle.isNotBlank()) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(AccentPurple.copy(alpha = 0.12f))
                            .border(1.dp, AccentPurple.copy(alpha = 0.24f), RoundedCornerShape(4.dp))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = option.addonTitle,
                            color = AccentPurple,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                
                Text(
                    text = option.name,
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
            }
            
            // Metadata Badges Row (Seeds, Size, Origin)
            if (option.seeds != null || option.size != null || option.origin != null) {
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    option.seeds?.let { s ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Person,
                                contentDescription = "Seeds",
                                tint = Color(0xFF4CAF50), // Green for healthy seeds
                                modifier = Modifier.size(12.dp)
                            )
                            Text(
                                text = s,
                                color = Color(0xFF81C784),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                    option.size?.let { sz ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Storage,
                                contentDescription = "Size",
                                tint = MutedText,
                                modifier = Modifier.size(12.dp)
                            )
                            Text(
                                text = sz,
                                color = MutedText,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                    option.origin?.let { o ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Cloud,
                                contentDescription = "Origin",
                                tint = MutedText,
                                modifier = Modifier.size(12.dp)
                            )
                            Text(
                                text = o,
                                color = MutedText,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }
            
            // Clean Description Underneath
            val cleanDesc = option.cleanDescription ?: option.description ?: option.addonTitle
            if (cleanDesc.isNotBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = cleanDesc,
                    color = MutedText,
                    fontSize = 12.sp,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (onDownload != null) {
            // Oynaticiyi acmadan indir
            androidx.compose.material3.IconButton(
                onClick = onDownload,
                enabled = enabled,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Download,
                    contentDescription = "İndir",
                    tint = Color.White,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}
}

@Composable
private fun FilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    ThemedChip(
        selected = selected,
        onClick = onClick,
    ) {
        Text(
            text = label,
            color = if (selected) Color.White else MutedText,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
        )
    }
}

/** Bekleme ekraninda: hangi eklentinin cevabi bekleniyor ve kac saniyedir. */
@Composable
private fun PendingAddonsLine(pending: List<String>) {
    if (pending.isEmpty()) return
    var seconds by remember(pending) { mutableStateOf(0) }
    LaunchedEffect(pending) {
        while (true) {
            kotlinx.coroutines.delay(1_000)
            seconds++
        }
    }
    Spacer(modifier = Modifier.height(8.dp))
    Text(
        text = "Cevap bekleniyor: " + pending.joinToString(", ") + if (seconds >= 3) " (${seconds} sn)" else "",
        color = MutedText.copy(alpha = 0.7f),
        fontSize = 12.sp,
        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        modifier = Modifier.padding(horizontal = 24.dp),
    )
}
