package com.stremio.mobile.core.theme

import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** Shared horizontal screen gutter so Home/Discover/Library/Search align to the same left edge. */
val ScreenGutter = 16.dp

/** Space reserved at the bottom of scrollable content so the last row clears the floating bottom bar. */
val BottomBarSpace = 96.dp

// Kadraj "Gece seansı" palette. Legacy names are kept so existing call sites compile.

/** App background (#07070D). */
val StremioBackground = Color(0xFF07070D)
val SearchBackground = Color(0xFF1B1B29)
val CardFallback = Color(0xFF12121C)

/** Secondary accent: violet used for selection states (replaces the old #7457F2). */
val AccentPurple = Color(0xFF7C5CFF)
val AccentViolet = AccentPurple

/** Primary accent: ember coral used for CTAs and play affordances. */
val AccentCoral = Color(0xFFFF5A5F)

/** Gold: progress bars, "love" rating. */
val AccentGold = Color(0xFFFFB547)

/** Success: watched / completed markers. */
val AccentSuccess = Color(0xFF2BD47D)

val SurfaceBase = Color(0xFF12121C)
val SurfaceElevated = Color(0xFF1B1B29)
val OutlineSubtle = Color(0x14FFFFFF)
val TextPrimary = Color(0xFFF4F1FF)
val TextMuted = Color(0xFFA8A3B8)
val MutedText = TextMuted

/**
 * Semi-opaque surface used for sheets, chips and text fields that are not drawn
 * over a live backdrop (must stay readable without blur).
 */
val GlassSurface = Color(0xD91B1B29)

/** Subtle white tint for blurred liquid-glass surfaces. */
val GlassTint = Color(0x0FFFFFFF)

/** 1dp top hairline drawn on glass cards. */
val GlassHairline = Color(0x26FFFFFF)

/** Primary "play" affordance colour. Name kept for compatibility; now ember coral. */
val AccentGreen = AccentCoral

/** Root background: deep night gradient #0B0A16 -> #1A1236. */
val StremioBackgroundBrush = Brush.linearGradient(
    colors = listOf(Color(0xFF0B0A16), Color(0xFF1A1236)),
)
