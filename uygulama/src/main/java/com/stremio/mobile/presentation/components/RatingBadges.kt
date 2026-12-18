package com.stremio.mobile.presentation.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.stremio.mobile.core.theme.TextMuted
import com.stremio.mobile.core.theme.TextPrimary
import com.stremio.mobile.data.model.ExternalRating

/** Dis puanlar: her site icin kendi renginde bir hap. Dokununca sitenin sayfasi acilir. */
@Composable
fun RatingBadgesRow(
    ratings: List<ExternalRating>,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    if (ratings.isEmpty()) return
    val uriHandler = LocalUriHandler.current
    Row(
        modifier = modifier
            .horizontalScroll(rememberScrollState())
            .padding(contentPadding),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ratings.forEach { rating ->
            RatingPill(
                rating = rating,
                onClick = rating.url?.let { url -> { runCatching { uriHandler.openUri(url) } } },
            )
        }
    }
}

@Composable
private fun RatingPill(rating: ExternalRating, onClick: (() -> Unit)?) {
    val brand = ratingBrandColor(rating)
    val shape = RoundedCornerShape(999.dp)
    Row(
        modifier = Modifier
            .clip(shape)
            .background(Color(0xFF1B1B29))
            .border(1.dp, brand.copy(alpha = 0.45f), shape)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(start = 4.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(brand)
                .padding(horizontal = 8.dp, vertical = 3.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = shortLabel(rating),
                color = if (brand.luminanceApprox() > 0.55f) Color(0xFF111111) else Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1,
            )
        }
        Text(
            text = rating.value,
            color = TextPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
    }
}

private fun shortLabel(rating: ExternalRating): String = when (rating.source.lowercase()) {
    "imdb" -> "IMDb"
    "tomatoes" -> "RT"
    "popcorn" -> "RT Seyirci"
    "metacritic" -> "Metacritic"
    "metacriticuser" -> "MC Kullanıcı"
    "letterboxd" -> "Letterboxd"
    "tmdb" -> "TMDB"
    "trakt" -> "Trakt"
    "rogerebert" -> "Ebert"
    "myanimelist" -> "MAL"
    else -> rating.label
}

/** Plandaki marka renkleri. */
fun ratingBrandColor(rating: ExternalRating): Color {
    val score = rating.score
    return when (rating.source.lowercase()) {
        "imdb" -> Color(0xFFF5C518)
        "tomatoes", "popcorn" -> if (score == null || score >= 60) Color(0xFFFA320A) else Color(0xFF7BA428)
        "metacritic", "metacriticuser" -> when {
            score == null -> Color(0xFF66CC33)
            score >= 61 -> Color(0xFF66CC33)
            score >= 40 -> Color(0xFFFFCC33)
            else -> Color(0xFFFF0000)
        }
        "letterboxd" -> Color(0xFF00E054)
        "tmdb" -> Color(0xFF01B4E4)
        "trakt" -> Color(0xFFED1C24)
        "myanimelist" -> Color(0xFF2E51A2)
        else -> TextMuted
    }
}

private fun Color.luminanceApprox(): Float = 0.299f * red + 0.587f * green + 0.114f * blue
