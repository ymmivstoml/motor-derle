package com.stremio.mobile.presentation.screens

import android.content.Intent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import kotlinx.coroutines.launch
import com.stremio.mobile.core.theme.AccentCoral
import com.stremio.mobile.core.theme.AccentGold
import com.stremio.mobile.core.theme.AccentSuccess
import com.stremio.mobile.core.theme.AccentViolet
import com.stremio.mobile.core.theme.AppFont
import com.stremio.mobile.core.theme.CardFallback
import com.stremio.mobile.core.theme.OutlineSubtle
import com.stremio.mobile.core.theme.SurfaceElevated
import com.stremio.mobile.core.theme.TextMuted
import com.stremio.mobile.core.theme.TextPrimary
import com.stremio.mobile.data.model.ExternalRating
import com.stremio.mobile.data.model.MetaDetails
import com.stremio.mobile.data.model.Person
import com.stremio.mobile.data.model.RatingStatus
import com.stremio.mobile.presentation.components.RatingBadgesRow
import com.stremio.mobile.presentation.components.rememberGlobalHapticFeedback

private val DetailBackground = Color(0xFF07070D)

/**
 * Tam ekran film / dizi sayfasi: buyuk arka plan gorseli, puanlar, "Izle" dugmesi,
 * hizli islemler (kutuphane, liste, izlendi, begen, fragman, paylas), ozet ve kadro.
 */
@Composable
fun DetailScreen(
    details: MetaDetails,
    inLibrary: Boolean,
    onBack: () -> Unit,
    onToggleLibrary: () -> Unit,
    onOpenStreams: () -> Unit,
    onOpenEpisodes: () -> Unit,
    onSetWatched: (Boolean) -> Unit,
    onRate: (RatingStatus?) -> Unit,
    onOpenPerson: (Person) -> Unit,
    modifier: Modifier = Modifier,
    onGenreClick: (String) -> Unit = {},
    onRetry: (() -> Unit)? = null,
) {
    val item = details.item
    val isSeries = item.type == "series"
    val scrollState = rememberScrollState()
    val density = LocalDensity.current
    val uriHandler = LocalUriHandler.current
    val context = LocalContext.current
    var showAddToList by remember { mutableStateOf(false) }

    // Icerik girisi: 220 ms'de belirip 24dp asagidan yukari kayar.
    val enterAlpha = remember(item.id) { Animatable(0f) }
    val enterOffset = remember(item.id) { Animatable(1f) }
    LaunchedEffect(item.id) {
        kotlinx.coroutines.coroutineScope {
            launch { enterAlpha.animateTo(1f, tween(220, easing = FastOutSlowInEasing)) }
            launch { enterOffset.animateTo(0f, tween(220, easing = FastOutSlowInEasing)) }
        }
    }
    val slidePx = with(density) { 24.dp.toPx() }

    if (showAddToList) {
        com.stremio.mobile.presentation.components.AddToListSheet(
            item = item,
            onDismiss = { showAddToList = false },
        )
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(DetailBackground)
            // Arkadaki ekrana dokunmalar gecmesin.
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {},
    ) {
        val heroHeight = maxHeight * 0.58f
        val heroPx = with(density) { heroHeight.toPx() }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scrollState),
        ) {
            // ---- Hero ----
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(heroHeight),
            ) {
                AsyncImage(
                    model = item.background ?: item.poster,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { translationY = scrollState.value * 0.4f }
                        .background(CardFallback),
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                colorStops = arrayOf(
                                    0.0f to Color(0x8807070D),
                                    0.22f to Color.Transparent,
                                    0.55f to Color(0x4007070D),
                                    0.85f to Color(0xE607070D),
                                    1.0f to DetailBackground,
                                ),
                            ),
                        ),
                )
                if (details.isLoading) {
                    CircularProgressIndicator(
                        color = AccentCoral,
                        strokeWidth = 3.dp,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .size(36.dp),
                    )
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp)
                        .graphicsLayer {
                            alpha = enterAlpha.value
                            translationY = enterOffset.value * slidePx
                        },
                ) {
                    TitleOrLogo(name = item.name, logo = details.logo)
                }
            }

            // ---- Icerik ----
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer {
                        alpha = enterAlpha.value
                        translationY = enterOffset.value * slidePx
                    }
                    .padding(top = 12.dp)
                    .navigationBarsPadding()
                    .padding(bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                val metaLine = listOfNotNull(
                    details.year ?: item.releaseInfo,
                    details.runtime,
                    if (isSeries) "Dizi" else "Film",
                ).filter { it.isNotBlank() }.joinToString("  ·  ")
                Text(
                    text = metaLine,
                    color = TextMuted,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 20.dp),
                )

                if (details.genres.isNotEmpty()) {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(details.genres) { genre ->
                            Chip(text = genre, onClick = { onGenreClick(genre) })
                        }
                    }
                }

                val ratings = details.ratings.ifEmpty {
                    val imdb = details.imdbRating ?: item.imdbRating
                    if (imdb != null) {
                        listOf(
                            ExternalRating(
                                source = "imdb",
                                label = "IMDb",
                                value = imdb,
                                score = null,
                                url = if (item.id.startsWith("tt")) "https://www.imdb.com/title/${item.id}/" else null,
                            ),
                        )
                    } else {
                        emptyList()
                    }
                }
                RatingBadgesRow(ratings = ratings, contentPadding = PaddingValues(horizontal = 20.dp))

                // ---- Ana dugme ----
                val progress = (details.progress ?: item.progress ?: 0f).coerceIn(0f, 1f)
                val ctaLabel = if (progress > 0.01f && progress < 0.99f) {
                    "Devam et · %${(progress * 100).toInt()}"
                } else {
                    "İzle"
                }
                Column(
                    modifier = Modifier.padding(horizontal = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    PrimaryCta(label = ctaLabel, progress = progress, onClick = onOpenStreams)
                    if (isSeries) {
                        SecondaryWideButton(
                            label = "Bölümler",
                            icon = Icons.Outlined.VideoLibrary,
                            onClick = onOpenEpisodes,
                        )
                    }
                }

                // ---- Hizli islemler ----
                val liked = details.ratingStatus == RatingStatus.LIKED
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    QuickAction(
                        icon = if (inLibrary) Icons.Outlined.Check else Icons.Outlined.Add,
                        label = "Kütüphane",
                        active = inLibrary,
                        activeColor = AccentViolet,
                        onClick = onToggleLibrary,
                    )
                    QuickAction(
                        icon = Icons.AutoMirrored.Outlined.PlaylistAdd,
                        label = "Listeye ekle",
                        onClick = { showAddToList = true },
                    )
                    QuickAction(
                        icon = if (item.watched) Icons.Filled.CheckCircle else Icons.Outlined.CheckCircle,
                        label = "İzlendi",
                        active = item.watched,
                        activeColor = AccentSuccess,
                        enabled = !details.isLoading,
                        onClick = { onSetWatched(!item.watched) },
                    )
                    QuickAction(
                        icon = if (liked) Icons.Filled.ThumbUp else Icons.Outlined.ThumbUp,
                        label = "Beğen",
                        active = liked,
                        activeColor = AccentGold,
                        enabled = !details.isLoading,
                        onClick = { onRate(if (liked) null else RatingStatus.LIKED) },
                    )
                    val trailer = details.trailer
                    if (!trailer.isNullOrBlank()) {
                        QuickAction(
                            icon = Icons.Outlined.Movie,
                            label = "Fragman",
                            onClick = { runCatching { uriHandler.openUri(trailer) } },
                        )
                    }
                    QuickAction(
                        icon = Icons.Outlined.Share,
                        label = "Paylaş",
                        onClick = {
                            val link = if (item.id.startsWith("tt")) "https://www.imdb.com/title/${item.id.substringBefore(':')}/" else null
                            val text = listOfNotNull(item.name, link).joinToString("\n")
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_SUBJECT, item.name)
                                putExtra(Intent.EXTRA_TEXT, text)
                            }
                            val chooser = Intent.createChooser(send, "Paylaş").apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            runCatching { context.startActivity(chooser) }
                        },
                    )
                }

                // ---- Hata ----
                if (details.error != null) {
                    Column(
                        modifier = Modifier
                            .padding(horizontal = 20.dp)
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(24.dp))
                            .background(SurfaceElevated)
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(text = details.error, color = Color(0xFFFFC66D), fontSize = 14.sp, lineHeight = 20.sp)
                        if (onRetry != null) {
                            Text(
                                text = "Tekrar dene",
                                color = Color.White,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(AccentViolet)
                                    .clickable(onClick = onRetry)
                                    .padding(horizontal = 18.dp, vertical = 9.dp),
                            )
                        }
                    }
                }

                // ---- Ozet ----
                val description = details.description
                if (!description.isNullOrBlank()) {
                    ExpandableText(
                        text = description,
                        modifier = Modifier.padding(horizontal = 20.dp),
                    )
                }

                // ---- Oyuncular ----
                val castPeople = details.castPeople.filter { it.role == "cast" }.ifEmpty {
                    details.cast.map { Person(name = it, role = "cast") }
                }
                if (castPeople.isNotEmpty() || details.isEnriching) {
                    SectionHeader("Oyuncular")
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        if (castPeople.isEmpty()) {
                            items(4) { CastPlaceholder() }
                        } else {
                            items(
                                castPeople.distinctBy { it.name + "|" + (it.character ?: "") },
                                key = { it.name + "|" + (it.character ?: "") },
                            ) { person ->
                                CastMember(person = person, onClick = { onOpenPerson(person) })
                            }
                        }
                    }
                }

                // ---- Yonetmen / Senarist ----
                val directors = crewPeople(details, "director", details.director)
                val writers = crewPeople(details, "writer", details.writers)
                if (directors.isNotEmpty()) {
                    CrewRow(title = "Yönetmen", people = directors, onOpenPerson = onOpenPerson)
                }
                if (writers.isNotEmpty()) {
                    CrewRow(title = "Senarist", people = writers, onOpenPerson = onOpenPerson)
                }
            }
        }

        // ---- Ust cubuk: kaydirinca koyulasir ----
        val barAlpha = (scrollState.value / (heroPx * 0.7f)).coerceIn(0f, 1f)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(DetailBackground.copy(alpha = 0.92f * barAlpha))
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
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
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = item.name,
                color = TextPrimary.copy(alpha = barAlpha),
                fontSize = 17.sp,
                fontWeight = FontWeight.ExtraBold,
                fontFamily = AppFont.PLUS_JAKARTA_SANS.fontFamily,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** Yonetmen / senarist: once kadro listesindeki (fotografli) kayitlar, yoksa isimlerden. */
private fun crewPeople(details: MetaDetails, role: String, names: List<String>): List<Person> {
    val fromCast = details.castPeople.filter { it.role == role }
    val byName = fromCast.associateBy { it.name.lowercase() }
    val merged = names.map { name -> byName[name.lowercase()] ?: Person(name = name, role = role) }
    val extra = fromCast.filter { p -> names.none { it.equals(p.name, ignoreCase = true) } }
    return (merged + extra).distinctBy { it.name.lowercase() }.take(6)
}

@Composable
private fun TitleOrLogo(name: String, logo: String?) {
    var logoFailed by remember(logo) { mutableStateOf(false) }
    if (!logo.isNullOrBlank() && !logoFailed) {
        AsyncImage(
            model = logo,
            contentDescription = name,
            contentScale = ContentScale.Fit,
            alignment = Alignment.BottomStart,
            onError = { logoFailed = true },
            modifier = Modifier
                .widthIn(max = 280.dp)
                .heightIn(max = 96.dp)
                .fillMaxWidth(0.75f)
                .height(96.dp),
        )
    } else {
        Text(
            text = name,
            color = TextPrimary,
            fontSize = 28.sp,
            lineHeight = 33.sp,
            fontWeight = FontWeight.ExtraBold,
            fontFamily = AppFont.PLUS_JAKARTA_SANS.fontFamily,
            letterSpacing = (-0.5).sp,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        text = title,
        color = TextPrimary,
        fontSize = 18.sp,
        fontWeight = FontWeight.ExtraBold,
        fontFamily = AppFont.PLUS_JAKARTA_SANS.fontFamily,
        letterSpacing = (-0.3).sp,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 4.dp),
    )
}

@Composable
private fun Chip(text: String, onClick: () -> Unit) {
    val shape = RoundedCornerShape(999.dp)
    Text(
        text = text,
        color = TextPrimary,
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        modifier = Modifier
            .clip(shape)
            .background(SurfaceElevated)
            .border(1.dp, OutlineSubtle, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp),
    )
}

@Composable
private fun PrimaryCta(label: String, progress: Float, onClick: () -> Unit) {
    val haptic = rememberGlobalHapticFeedback()
    val shape = RoundedCornerShape(999.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .clip(shape)
            .background(
                Brush.horizontalGradient(listOf(AccentCoral, Color(0xFFFF7A59))),
            )
            .clickable {
                haptic()
                onClick()
            },
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Filled.PlayArrow,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(26.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = label,
                color = Color.White,
                fontSize = 17.sp,
                fontWeight = FontWeight.ExtraBold,
                fontFamily = AppFont.PLUS_JAKARTA_SANS.fontFamily,
                maxLines = 1,
            )
        }
        if (progress > 0.01f && progress < 0.99f) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .height(3.dp)
                    .background(Color(0x33000000)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progress)
                        .height(3.dp)
                        .background(AccentGold),
                )
            }
        }
    }
}

@Composable
private fun SecondaryWideButton(label: String, icon: ImageVector, onClick: () -> Unit) {
    val shape = RoundedCornerShape(999.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .clip(shape)
            .background(SurfaceElevated)
            .border(1.dp, OutlineSubtle, shape)
            .clickable(onClick = onClick),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = TextPrimary, modifier = Modifier.size(20.dp))
        Spacer(modifier = Modifier.width(8.dp))
        Text(label, color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun QuickAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    active: Boolean = false,
    activeColor: Color = AccentViolet,
    enabled: Boolean = true,
) {
    val haptic = rememberGlobalHapticFeedback()
    val bg by animateColorAsState(
        targetValue = if (active) activeColor.copy(alpha = 0.22f) else SurfaceElevated,
        label = "quickActionBg",
    )
    val tint = when {
        !enabled -> TextMuted.copy(alpha = 0.5f)
        active -> activeColor
        else -> TextPrimary
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(60.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(enabled = enabled) {
                haptic()
                onClick()
            }
            .padding(vertical = 4.dp),
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(bg)
                .border(1.dp, if (active) activeColor.copy(alpha = 0.5f) else OutlineSubtle, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(22.dp))
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = label,
            color = if (active) activeColor else TextMuted,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun ExpandableText(text: String, modifier: Modifier = Modifier, collapsedLines: Int = 3) {
    var expanded by rememberSaveable(text) { mutableStateOf(false) }
    var overflows by remember(text) { mutableStateOf(false) }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = text,
            color = Color(0xFFDCD8E8),
            fontSize = 14.sp,
            lineHeight = 21.sp,
            maxLines = if (expanded) Int.MAX_VALUE else collapsedLines,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { result -> if (!expanded) overflows = result.hasVisualOverflow },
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
                    .padding(vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun PersonAvatar(person: Person, size: androidx.compose.ui.unit.Dp) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(
                Brush.linearGradient(listOf(Color(0xFF2A2340), Color(0xFF1B1B29))),
            )
            .border(1.dp, OutlineSubtle, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = initialsOf(person.name),
            color = TextMuted,
            fontSize = (size.value * 0.3f).sp,
            fontWeight = FontWeight.Bold,
        )
        if (!person.photo.isNullOrBlank()) {
            AsyncImage(
                model = person.photo,
                contentDescription = person.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .clip(CircleShape),
            )
        }
    }
}

internal fun initialsOf(name: String): String =
    name.split(' ', '-').filter { it.isNotBlank() }.take(2).joinToString("") { it.first().uppercase() }

@Composable
private fun CastMember(person: Person, onClick: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(76.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 2.dp),
    ) {
        PersonAvatar(person = person, size = 64.dp)
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = person.name,
            color = TextPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            lineHeight = 15.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
        if (!person.character.isNullOrBlank()) {
            Text(
                text = person.character,
                color = TextMuted,
                fontSize = 11.sp,
                lineHeight = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun CastPlaceholder() {
    val transition = rememberInfiniteTransition(label = "castShimmer")
    val alpha by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 0.8f,
        animationSpec = infiniteRepeatable(tween(800), RepeatMode.Reverse),
        label = "castShimmerAlpha",
    )
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(76.dp)
            .graphicsLayer { this.alpha = alpha },
    ) {
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(CircleShape)
                .background(SurfaceElevated),
        )
        Spacer(modifier = Modifier.height(8.dp))
        Box(
            modifier = Modifier
                .width(52.dp)
                .height(10.dp)
                .clip(RoundedCornerShape(5.dp))
                .background(SurfaceElevated),
        )
    }
}

@Composable
private fun CrewRow(title: String, people: List<Person>, onOpenPerson: (Person) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = title,
            color = TextMuted,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 20.dp),
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(people, key = { it.name }) { person ->
                val shape = RoundedCornerShape(999.dp)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(shape)
                        .background(SurfaceElevated)
                        .border(1.dp, OutlineSubtle, shape)
                        .clickable { onOpenPerson(person) }
                        .padding(start = 4.dp, end = 14.dp, top = 4.dp, bottom = 4.dp),
                ) {
                    PersonAvatar(person = person, size = 28.dp)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = person.name,
                        color = TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
