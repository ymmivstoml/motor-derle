package com.stremio.mobile.presentation.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.stremio.core.types.addon.ResourceRequest
import com.stremio.mobile.core.theme.AccentPurple
import com.stremio.mobile.core.theme.GlassSurface
import com.stremio.mobile.core.theme.MutedText
import com.stremio.mobile.data.model.AddonItem
import com.stremio.mobile.presentation.components.AddonRow
import com.stremio.mobile.presentation.components.EmptyState
import com.stremio.mobile.presentation.components.LoadingRow
import com.stremio.mobile.presentation.components.ThemedButton
import com.stremio.mobile.presentation.state.AddonsUiState
import androidx.compose.ui.graphics.Color

@Composable
fun AddonsScreen(
    state: AddonsUiState,
    backdrop: LayerBackdrop?,
    onBack: () -> Unit,
    onSelectFilter: (ResourceRequest) -> Unit,
    onOpenDetails: (String) -> Unit,
    onInstall: (AddonItem) -> Unit,
    onUninstall: (AddonItem) -> Unit,
    onInstallByUrl: (String) -> Boolean,
) {
    Column(
        modifier = Modifier.padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        AddonsHeaderAndControls(
            state = state,
            backdrop = backdrop,
            onBack = onBack,
            onSelectFilter = onSelectFilter,
            onInstallByUrl = onInstallByUrl,
        )

        when {
            state.isLoading -> LoadingRow()
            state.error != null -> EmptyState(state.error)
            state.items.isEmpty() -> EmptyState(
                if (state.isBrowsingRemote) "No addons found in this catalog." else "No addons installed."
            )
            else -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                state.items.forEach { addon ->
                    AddonRow(
                        addon = addon,
                        onClick = { onOpenDetails(addon.transportUrl) },
                        onInstall = { onInstall(addon) },
                        onUninstall = { onUninstall(addon) },
                    )
                }
            }
        }
    }
}

@Composable
fun AddonsHeaderAndControls(
    state: AddonsUiState,
    backdrop: LayerBackdrop?,
    onBack: () -> Unit,
    onSelectFilter: (ResourceRequest) -> Unit,
    onInstallByUrl: (String) -> Boolean,
    modifier: Modifier = Modifier,
) {
    var urlInput by rememberSaveable { mutableStateOf("") }
    var urlError by rememberSaveable { mutableStateOf(false) }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        SettingsHeader(title = "Addons", onBack = onBack)

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                OutlinedTextField(
                    value = urlInput,
                    onValueChange = { urlInput = it; urlError = false },
                    modifier = Modifier.weight(1f),
                    placeholder = {
                        Text(
                            text = "Paste addon manifest URL...",
                            color = MutedText,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = GlassSurface,
                        unfocusedContainerColor = GlassSurface,
                        focusedBorderColor = Color(0x33FFFFFF),
                        unfocusedBorderColor = Color(0x19FFFFFF),
                        cursorColor = AccentPurple,
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                    ),
                )
                ThemedButton(
                    text = "Add",
                    onClick = {
                        if (onInstallByUrl(urlInput)) urlInput = "" else urlError = true
                    },
                    containerColor = AccentPurple,
                )
            }
            if (urlError) {
                Text(
                    text = "Enter a valid http(s) addon manifest URL.",
                    color = Color(0xFFE57373),
                    fontSize = 12.sp,
                )
            }
        }

        if (state.selectableCatalogs.isNotEmpty() || state.selectableTypes.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.selectableCatalogs.isNotEmpty()) {
                    val selectedIndex = state.selectableCatalogs.indexOfFirst { it.selected }
                    DropdownFilter(
                        label = state.selectableCatalogs.getOrNull(selectedIndex)?.label ?: "Source",
                        options = state.selectableCatalogs.map { it.label },
                        selectedIndex = selectedIndex,
                        onSelectIndex = { index -> onSelectFilter(state.selectableCatalogs[index].request) },
                        backdrop = backdrop,
                    )
                }
                if (state.selectableTypes.isNotEmpty()) {
                    val selectedIndex = state.selectableTypes.indexOfFirst { it.selected }
                    DropdownFilter(
                        label = state.selectableTypes.getOrNull(selectedIndex)?.label ?: "Type",
                        options = state.selectableTypes.map { it.label },
                        selectedIndex = selectedIndex,
                        onSelectIndex = { index -> onSelectFilter(state.selectableTypes[index].request) },
                        backdrop = backdrop,
                    )
                }
            }
        }
    }
}

/** Kadraj'in onerdigi eklentiler. */
private data class RecommendedAddon(
    val name: String,
    val description: String,
    val note: String?,
    val host: String,
    val manifestUrl: String?,
    val configureUrl: String?,
    val accent: Color,
)

private val recommendedAddons = listOf(
    RecommendedAddon(
        name = "The Movie Database",
        description = "Türkçe başlık ve açıklamalar, oyuncu fotoğrafları, kişi araması.",
        note = "Dil: Türkçe seç, sonra Install'a bas.",
        host = "94c8cb9f702d-tmdb-addon.baby-beamup.club",
        manifestUrl = null,
        configureUrl = "https://94c8cb9f702d-tmdb-addon.baby-beamup.club/configure",
        accent = Color(0xFF01B4E4),
    ),
    RecommendedAddon(
        name = "OpenSubtitles v3",
        description = "Türkçe altyazı (resmi Stremio eklentisi).",
        note = null,
        host = "opensubtitles-v3.strem.io",
        manifestUrl = "https://opensubtitles-v3.strem.io/manifest.json",
        configureUrl = null,
        accent = com.stremio.mobile.core.theme.AccentSuccess,
    ),
    RecommendedAddon(
        name = "Türkçe Altyazı",
        description = "turkcealtyazi.org altyazıları (resmi değil).",
        note = null,
        host = "turkcealtyazi-stremio-mycodelab.koyeb.app",
        manifestUrl = "https://turkcealtyazi-stremio-mycodelab.koyeb.app/manifest.json",
        configureUrl = null,
        accent = com.stremio.mobile.core.theme.AccentGold,
    ),
)

private fun hostOf(url: String): String? =
    runCatching { java.net.URI(url.trim()).host?.lowercase() }.getOrNull()

/**
 * "Önerilen addonlar": tek dokunusla kurulum (eklenti penceresi acilir, orada "Kur"a basilir)
 * ya da tarayicida ayar sayfasi. Kurulu olanlar "Kurulu" olarak isaretlenir.
 */
@Composable
fun RecommendedAddonsSection(
    installedUrls: Set<String>,
    onInstallByUrl: (String) -> Boolean,
    modifier: Modifier = Modifier,
) {
    val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
    val installedHosts = remember(installedUrls) { installedUrls.mapNotNull { hostOf(it) }.toSet() }
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = "Önerilen addonlar",
            color = com.stremio.mobile.core.theme.TextPrimary,
            fontSize = 18.sp,
            fontWeight = androidx.compose.ui.text.font.FontWeight.ExtraBold,
        )
        recommendedAddons.forEach { addon ->
            val installed = addon.host.lowercase() in installedHosts
            RecommendedAddonCard(
                addon = addon,
                installed = installed,
                onAction = {
                    when {
                        addon.configureUrl != null -> runCatching { uriHandler.openUri(addon.configureUrl) }
                        addon.manifestUrl != null -> onInstallByUrl(addon.manifestUrl)
                    }
                },
            )
        }
    }
}

@Composable
private fun RecommendedAddonCard(
    addon: RecommendedAddon,
    installed: Boolean,
    onAction: () -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(com.stremio.mobile.core.theme.SurfaceElevated)
            .border(1.dp, com.stremio.mobile.core.theme.OutlineSubtle, shape)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(42.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(addon.accent.copy(alpha = 0.18f)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = addon.name.take(1),
                color = addon.accent,
                fontSize = 18.sp,
                fontWeight = androidx.compose.ui.text.font.FontWeight.ExtraBold,
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = addon.name,
                color = com.stremio.mobile.core.theme.TextPrimary,
                fontSize = 15.sp,
                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
            )
            Text(
                text = addon.description,
                color = MutedText,
                fontSize = 12.sp,
                lineHeight = 16.sp,
            )
            if (addon.note != null && !installed) {
                Text(
                    text = addon.note,
                    color = com.stremio.mobile.core.theme.AccentGold,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                )
            }
        }
        if (installed) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(99.dp))
                    .background(com.stremio.mobile.core.theme.AccentSuccess.copy(alpha = 0.16f))
                    .padding(horizontal = 12.dp, vertical = 7.dp),
            ) {
                Text(
                    text = "✓ Kurulu",
                    color = com.stremio.mobile.core.theme.AccentSuccess,
                    fontSize = 12.sp,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                )
            }
        } else {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(99.dp))
                    .background(com.stremio.mobile.core.theme.AccentCoral)
                    .clickable(onClick = onAction)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Text(
                    text = if (addon.configureUrl != null) "Ayarla ve kur" else "Kur",
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                )
            }
        }
    }
}
