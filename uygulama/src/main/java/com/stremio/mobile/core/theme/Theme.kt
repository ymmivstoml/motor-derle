package com.stremio.mobile.core.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.stremio.mobile.R

private val StremioDarkScheme: ColorScheme = darkColorScheme(
    primary = AccentCoral,
    onPrimary = Color(0xFF1A0607),
    primaryContainer = Color(0xFF3A1416),
    onPrimaryContainer = Color(0xFFFFDAD9),
    secondary = AccentPurple,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFF2A2052),
    onSecondaryContainer = Color(0xFFE6DEFF),
    tertiary = AccentGold,
    onTertiary = Color(0xFF2C1B00),
    background = StremioBackground,
    onBackground = TextPrimary,
    surface = SurfaceBase,
    onSurface = TextPrimary,
    surfaceVariant = SurfaceElevated,
    onSurfaceVariant = TextMuted,
    surfaceContainerLowest = StremioBackground,
    surfaceContainerLow = Color(0xFF0F0F18),
    surfaceContainer = SurfaceBase,
    surfaceContainerHigh = SurfaceElevated,
    surfaceContainerHighest = Color(0xFF242436),
    outline = Color(0x33FFFFFF),
    outlineVariant = OutlineSubtle,
    error = Color(0xFFFF6B6B),
)

@OptIn(ExperimentalTextApi::class)
private fun createVariableFontFamily(resId: Int) = FontFamily(
    Font(resId = resId, weight = FontWeight(400), variationSettings = FontVariation.Settings(FontVariation.weight(400))),
    Font(resId = resId, weight = FontWeight(500), variationSettings = FontVariation.Settings(FontVariation.weight(500))),
    Font(resId = resId, weight = FontWeight(600), variationSettings = FontVariation.Settings(FontVariation.weight(600))),
    Font(resId = resId, weight = FontWeight(700), variationSettings = FontVariation.Settings(FontVariation.weight(700))),
    Font(resId = resId, weight = FontWeight(800), variationSettings = FontVariation.Settings(FontVariation.weight(800))),
)

enum class AppFont(val displayName: String, val resId: Int) {
    PLUS_JAKARTA_SANS("Plus Jakarta Sans", R.font.plus_jakarta_sans),
    INTER("Inter", R.font.inter),
    GEIST("Geist", R.font.geist),
    DM_SANS("DM Sans", R.font.dm_sans),
    FIGTREE("Figtree", R.font.figtree),
    ROBOTO_FLEX("Roboto Flex", R.font.roboto_flex);

    val fontFamily: FontFamily by lazy {
        createVariableFontFamily(resId)
    }
}

/**
 * Kadraj typography. [fontFamily] is used for body/label text; [titleFontFamily]
 * (defaults to [fontFamily]) is used for display/headline/title styles, which are
 * set in ExtraBold with tight tracking.
 */
fun getTypography(fontFamily: FontFamily, titleFontFamily: FontFamily = fontFamily): Typography {
    val base = Typography()
    val tight = (-0.5).sp
    val slightlyTight = (-0.2).sp
    val extraBold = FontWeight.ExtraBold
    return base.copy(
        displayLarge = base.displayLarge.copy(fontFamily = titleFontFamily, fontWeight = extraBold, letterSpacing = tight),
        displayMedium = base.displayMedium.copy(fontFamily = titleFontFamily, fontWeight = extraBold, letterSpacing = tight),
        displaySmall = base.displaySmall.copy(fontFamily = titleFontFamily, fontWeight = extraBold, letterSpacing = tight),
        headlineLarge = base.headlineLarge.copy(fontFamily = titleFontFamily, fontWeight = extraBold, letterSpacing = tight),
        headlineMedium = base.headlineMedium.copy(fontFamily = titleFontFamily, fontWeight = extraBold, letterSpacing = tight),
        headlineSmall = base.headlineSmall.copy(fontFamily = titleFontFamily, fontWeight = extraBold, letterSpacing = tight),
        titleLarge = base.titleLarge.copy(fontFamily = titleFontFamily, fontWeight = extraBold, letterSpacing = tight),
        titleMedium = base.titleMedium.copy(fontFamily = titleFontFamily, fontWeight = FontWeight.Bold, letterSpacing = slightlyTight),
        titleSmall = base.titleSmall.copy(fontFamily = titleFontFamily, fontWeight = FontWeight.Bold, letterSpacing = slightlyTight),
        bodyLarge = base.bodyLarge.copy(fontFamily = fontFamily),
        bodyMedium = base.bodyMedium.copy(fontFamily = fontFamily, fontSize = 14.sp, lineHeight = 20.sp),
        bodySmall = base.bodySmall.copy(fontFamily = fontFamily),
        labelLarge = base.labelLarge.copy(fontFamily = fontFamily),
        labelMedium = base.labelMedium.copy(fontFamily = fontFamily),
        labelSmall = base.labelSmall.copy(fontFamily = fontFamily),
    )
}

/**
 * Default look (Plus Jakarta Sans selected): titles in Plus Jakarta Sans, body in Geist.
 * Any other font chosen in settings is used for both titles and body.
 */
private fun typographyFor(appFont: AppFont): Typography =
    if (appFont == AppFont.PLUS_JAKARTA_SANS) {
        getTypography(fontFamily = AppFont.GEIST.fontFamily, titleFontFamily = AppFont.PLUS_JAKARTA_SANS.fontFamily)
    } else {
        getTypography(appFont.fontFamily)
    }

@Composable
fun StremioMobileTheme(appFont: AppFont = AppFont.PLUS_JAKARTA_SANS, content: @Composable () -> Unit) {
    val typography = remember(appFont) { typographyFor(appFont) }
    MaterialTheme(
        colorScheme = StremioDarkScheme,
        typography = typography,
        content = content,
    )
}

