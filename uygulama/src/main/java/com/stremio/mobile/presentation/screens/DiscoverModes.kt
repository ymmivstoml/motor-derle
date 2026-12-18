package com.stremio.mobile.presentation.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.stremio.core.models.CatalogWithFilters
import com.stremio.core.types.addon.ResourceRequest
import com.stremio.mobile.core.theme.AccentCoral
import com.stremio.mobile.core.theme.AccentGold
import com.stremio.mobile.core.theme.AccentPurple
import com.stremio.mobile.core.theme.OutlineSubtle
import com.stremio.mobile.core.theme.SurfaceElevated
import com.stremio.mobile.core.theme.TextMuted
import com.stremio.mobile.core.theme.TextPrimary
import com.stremio.mobile.data.model.Person

const val DISCOVER_MODE_CATALOGS = "catalogs"
const val DISCOVER_MODE_GENRES = "genres"
const val DISCOVER_MODE_PEOPLE = "people"
const val DISCOVER_MODE_YEARS = "years"

private val discoverModes = listOf(
    DISCOVER_MODE_CATALOGS to "Kataloglar",
    DISCOVER_MODE_GENRES to "Türler",
    DISCOVER_MODE_PEOPLE to "Kişiler",
    DISCOVER_MODE_YEARS to "Yıllar",
)

/** Kesfet ustundeki mod secici: Kataloglar | Turler | Kisiler | Yillar. */
@Composable
fun DiscoverModeChips(
    selected: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyRow(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(discoverModes, key = { it.first }) { (mode, label) ->
            val isSelected = mode == selected
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(99.dp))
                    .background(if (isSelected) AccentPurple else SurfaceElevated)
                    .border(1.dp, if (isSelected) Color.Transparent else OutlineSubtle, RoundedCornerShape(99.dp))
                    .clickable { onSelect(mode) }
                    .padding(horizontal = 16.dp, vertical = 9.dp),
            ) {
                Text(
                    text = label,
                    color = if (isSelected) Color.White else TextMuted,
                    fontSize = 14.sp,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                )
            }
        }
    }
}

// region yardimcilar ----------------------------------------------------------------------------

private fun isYearValue(value: String?): Boolean =
    value != null && value.length == 4 && value.all { it.isDigit() }

private fun CatalogWithFilters.selectedType(): String? = selected?.request?.path?.type

/** Secili katalogun (yil olmayan) tur secenekleri; yoksa null. */
private fun CatalogWithFilters.genreExtra(): CatalogWithFilters.SelectableExtra? =
    selectable.extra.firstOrNull { extra ->
        extra.name.equals("genre", ignoreCase = true) &&
            extra.options.any { it.value != null && !isYearValue(it.value) }
    }

/** Secili katalogun yil secenekleri (Cinemeta "year" katalogunda ad "genre" ama degerler yil). */
private fun CatalogWithFilters.yearExtra(): CatalogWithFilters.SelectableExtra? =
    selectable.extra.firstOrNull { extra ->
        val values = extra.options.mapNotNull { it.value }
        values.isNotEmpty() && (
            extra.name.equals("year", ignoreCase = true) ||
                values.count { isYearValue(it) } * 2 > values.size
            )
    }

private val genreNamesTr = mapOf(
    "action" to "Aksiyon", "adventure" to "Macera", "animation" to "Animasyon",
    "biography" to "Biyografi", "comedy" to "Komedi", "crime" to "Suç",
    "documentary" to "Belgesel", "drama" to "Dram", "family" to "Aile",
    "fantasy" to "Fantastik", "film-noir" to "Kara film", "game-show" to "Yarışma",
    "history" to "Tarih", "horror" to "Korku", "music" to "Müzik", "musical" to "Müzikal",
    "mystery" to "Gizem", "news" to "Haber", "reality-tv" to "Reality", "romance" to "Romantik",
    "sci-fi" to "Bilim kurgu", "science fiction" to "Bilim kurgu", "short" to "Kısa film",
    "sport" to "Spor", "talk-show" to "Talk show", "thriller" to "Gerilim", "war" to "Savaş",
    "western" to "Western", "anime" to "Anime", "kids" to "Çocuk", "soap" to "Pembe dizi",
)

fun genreLabelTr(value: String): String = genreNamesTr[value.trim().lowercase()] ?: value

private fun normGenre(value: String): String =
    value.trim().lowercase(java.util.Locale.ROOT).replace("i̇", "i").replace('-', ' ').replace(Regex("\\s+"), " ")

/**
 * Katalogdaki tur degeri [optionValue] ile aranan tur [query] ayni mi (buyuk/kucuk harf,
 * tire ve Turkce/Ingilizce ad farki gozetmeden: "Bilim Kurgu" == "Sci-Fi").
 */
fun genreMatches(optionValue: String, query: String): Boolean {
    if (optionValue.trim().equals(query.trim(), ignoreCase = true)) return true
    val q = normGenre(query)
    if (normGenre(optionValue) == q) return true
    val tr = genreNamesTr[optionValue.trim().lowercase()] ?: return false
    return normGenre(tr) == q
}

private val genreGradients = listOf(
    listOf(Color(0xFFFF5A5F), Color(0xFF7C2D4F)),
    listOf(Color(0xFF7C5CFF), Color(0xFF2B1B6B)),
    listOf(Color(0xFFFFB547), Color(0xFF8A3B12)),
    listOf(Color(0xFF2BD47D), Color(0xFF0F4D3A)),
    listOf(Color(0xFF3BA7FF), Color(0xFF16306B)),
    listOf(Color(0xFFE85DFF), Color(0xFF4A1A6B)),
    listOf(Color(0xFFFF7A3D), Color(0xFF5E1F2E)),
    listOf(Color(0xFF20C5C9), Color(0xFF123F55)),
)

/** Film / Dizi secici (secili katalogun turu). */
@Composable
private fun TypeToggle(
    discover: CatalogWithFilters,
    onSelectRequest: (ResourceRequest) -> Unit,
) {
    val current = discover.selectedType()
    val choices = listOf("movie" to "Film", "series" to "Dizi").mapNotNull { (type, label) ->
        discover.selectable.types.firstOrNull { it.type.equals(type, ignoreCase = true) }?.let { Triple(type, label, it.request) }
    }
    if (choices.size < 2) return
    Row(
        modifier = Modifier
            .padding(horizontal = 16.dp)
            .clip(RoundedCornerShape(99.dp))
            .background(SurfaceElevated)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        choices.forEach { (type, label, request) ->
            val isSelected = current.equals(type, ignoreCase = true)
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(99.dp))
                    .background(if (isSelected) AccentCoral else Color.Transparent)
                    .clickable(enabled = !isSelected) { onSelectRequest(request) }
                    .padding(horizontal = 22.dp, vertical = 8.dp),
            ) {
                Text(
                    text = label,
                    color = if (isSelected) Color.White else TextMuted,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

@Composable
private fun HintText(text: String) {
    Text(
        text = text,
        color = TextMuted,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 24.dp),
    )
}

// endregion

// region Turler ---------------------------------------------------------------------------------

@Composable
fun DiscoverGenresMode(
    discover: CatalogWithFilters?,
    onSelectRequest: (ResourceRequest) -> Unit,
    onShowResults: () -> Unit,
) {
    if (discover == null) {
        HintText("Kataloglar yükleniyor…")
        return
    }
    val genreExtra = discover.genreExtra()
    val selectedRequest = discover.selected?.request
    // Secili katalogda tur yoksa ayni turun "Popüler" (top) kataloguna gec.
    // Bu moda her giriste en fazla bir kez otomatik gecis (katalog arasinda gidip gelmesin).
    var autoSwitched by remember { mutableStateOf(false) }
    LaunchedEffect(selectedRequest, genreExtra == null) {
        if (genreExtra == null && !autoSwitched) {
            val type = discover.selectedType()
            val candidates = discover.selectable.catalogs.filter {
                !it.selected && it.request.path.id == "top" && it.request.path.type.equals(type, ignoreCase = true)
            }
            // Cinemeta "top" katalogunun tur secenekleri oldugu biliniyor; once onu dene.
            val target = candidates.firstOrNull { it.request.base.contains("cinemeta", ignoreCase = true) }
                ?: candidates.firstOrNull()
            if (target != null) {
                autoSwitched = true
                onSelectRequest(target.request)
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        TypeToggle(discover, onSelectRequest)
        val options = genreExtra?.options?.filter { it.value != null && !isYearValue(it.value) }.orEmpty()
        if (options.isEmpty()) {
            HintText("Bu katalogda tür listesi yok. Kataloglar sekmesinden başka bir katalog seçebilirsin.")
            return@Column
        }
        Column(
            modifier = Modifier.padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            options.chunked(2).forEachIndexed { rowIndex, row ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    row.forEachIndexed { colIndex, option ->
                        val value = option.value.orEmpty()
                        val colors = genreGradients[(rowIndex * 2 + colIndex) % genreGradients.size]
                        GenreTile(
                            label = genreLabelTr(value),
                            original = value,
                            colors = colors,
                            selected = option.selected,
                            onClick = {
                                onSelectRequest(option.request)
                                onShowResults()
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (row.size < 2) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun GenreTile(
    label: String,
    original: String,
    colors: List<Color>,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(20.dp)
    Box(
        modifier = modifier
            .aspectRatio(1.9f)
            .clip(shape)
            .background(Brush.linearGradient(colors))
            .then(if (selected) Modifier.border(2.dp, Color.White, shape) else Modifier)
            .clickable(onClick = onClick),
    ) {
        // Hafif parlama: sag ustte buyuk yumusak daire.
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 0.dp)
                .size(72.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.10f)),
        )
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(14.dp),
        ) {
            Text(
                text = label,
                color = Color.White,
                fontSize = 17.sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!label.equals(original, ignoreCase = true)) {
                Text(
                    text = original,
                    color = Color.White.copy(alpha = 0.7f),
                    fontSize = 11.sp,
                    maxLines = 1,
                )
            }
        }
    }
}

// endregion

// region Kisiler --------------------------------------------------------------------------------

@Composable
fun DiscoverPeopleMode(
    frequentPeople: List<Pair<Person, Int>>,
    onLoadFrequentPeople: () -> Unit,
    onSearchPerson: (String) -> Unit,
    onOpenPerson: (Person) -> Unit,
) {
    LaunchedEffect(Unit) { onLoadFrequentPeople() }
    var query by rememberSaveable { mutableStateOf("") }
    val focus = LocalFocusManager.current
    val submit = {
        val name = query.trim()
        if (name.isNotEmpty()) {
            focus.clearFocus()
            onSearchPerson(name)
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            placeholder = { Text("Oyuncu veya yönetmen ara", color = TextMuted, fontSize = 14.sp) },
            leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null, tint = TextMuted) },
            trailingIcon = {
                if (query.isNotBlank()) {
                    Box(
                        modifier = Modifier
                            .padding(end = 6.dp)
                            .clip(RoundedCornerShape(99.dp))
                            .background(AccentCoral)
                            .clickable { submit() }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Text("Ara", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { submit() }),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = SurfaceElevated,
                unfocusedContainerColor = SurfaceElevated,
                focusedBorderColor = AccentPurple,
                unfocusedBorderColor = OutlineSubtle,
                cursorColor = AccentPurple,
                focusedTextColor = TextPrimary,
                unfocusedTextColor = TextPrimary,
            ),
        )

        Text(
            text = "İzlediklerinin kadrosu",
            color = TextPrimary,
            fontSize = 18.sp,
            fontWeight = FontWeight.ExtraBold,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        if (frequentPeople.isEmpty()) {
            HintText("Detay sayfasını açtığın yapımların kadrosu burada birikir")
        } else {
            Column(
                modifier = Modifier.padding(horizontal = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                frequentPeople.chunked(4).forEach { row ->
                    Row(modifier = Modifier.fillMaxWidth()) {
                        row.forEach { (person, count) ->
                            PersonCircle(
                                person = person,
                                count = count,
                                onClick = { onOpenPerson(person) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun PersonCircle(
    person: Person,
    count: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .size(68.dp)
                .clip(CircleShape)
                .background(SurfaceElevated)
                .border(
                    1.5.dp,
                    if (person.role == "director") AccentGold else Color(0x26FFFFFF),
                    CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (person.photo != null) {
                AsyncImage(
                    model = person.photo,
                    contentDescription = person.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(Icons.Outlined.Person, contentDescription = null, tint = TextMuted, modifier = Modifier.size(30.dp))
            }
        }
        Text(
            text = person.name,
            color = TextPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            lineHeight = 15.sp,
            textAlign = TextAlign.Center,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = if (person.role == "director") "Yönetmen · $count yapım" else "$count yapım",
            color = TextMuted,
            fontSize = 11.sp,
            maxLines = 1,
        )
    }
}

// endregion

// region Yillar ---------------------------------------------------------------------------------

private data class Decade(val key: String, val label: String, val range: IntRange)

private val decades = listOf(
    Decade("2020", "2020'ler", 2020..2099),
    Decade("2010", "2010'lar", 2010..2019),
    Decade("2000", "2000'ler", 2000..2009),
    Decade("1990", "90'lar", 1990..1999),
    Decade("1980", "80'ler", 1980..1989),
    Decade("old", "Daha eski", 0..1979),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DiscoverYearsMode(
    discover: CatalogWithFilters?,
    onSelectRequest: (ResourceRequest) -> Unit,
    onShowResults: () -> Unit,
) {
    if (discover == null) {
        HintText("Kataloglar yükleniyor…")
        return
    }
    val yearExtra = discover.yearExtra()
    val selectedRequest = discover.selected?.request
    // Secili katalogda yil secimi yoksa ayni turun "year" (Yeni) kataloguna gec.
    var autoSwitched by remember { mutableStateOf(false) }
    LaunchedEffect(selectedRequest, yearExtra == null) {
        if (yearExtra == null && !autoSwitched) {
            val type = discover.selectedType()
            // Ayni turde, istegi yil degeri tasiyan (ya da Cinemeta'nin) "year" katalogu.
            val target = discover.selectable.catalogs.firstOrNull {
                !it.selected && it.request.path.id == "year" &&
                    it.request.path.type.equals(type, ignoreCase = true) &&
                    (it.request.path.extra.any { e -> isYearValue(e.value) } ||
                        it.request.base.contains("cinemeta", ignoreCase = true))
            }
            if (target != null) {
                autoSwitched = true
                onSelectRequest(target.request)
            }
        }
    }
    val yearOptions = yearExtra?.options
        ?.mapNotNull { option -> option.value?.takeIf { isYearValue(it) }?.let { it.toInt() to option } }
        ?.sortedByDescending { it.first }
        .orEmpty()
    val available = decades.filter { d -> yearOptions.any { it.first in d.range } }
    var decadeKey by rememberSaveable { mutableStateOf<String?>(null) }
    val decade = available.firstOrNull { it.key == decadeKey } ?: available.firstOrNull()

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        TypeToggle(discover, onSelectRequest)
        if (yearOptions.isEmpty()) {
            HintText("Bu türde yıla göre katalog bulunamadı. Kataloglar sekmesinden başka bir katalog seçebilirsin.")
            return@Column
        }
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(available, key = { it.key }) { d ->
                val isSelected = d.key == decade?.key
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(99.dp))
                        .background(if (isSelected) AccentGold else SurfaceElevated)
                        .clickable { decadeKey = d.key }
                        .padding(horizontal = 16.dp, vertical = 9.dp),
                ) {
                    Text(
                        text = d.label,
                        color = if (isSelected) Color(0xFF1A1236) else TextMuted,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
        val years = yearOptions.filter { decade != null && it.first in decade.range }
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            years.forEach { (year, option) ->
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (option.selected) AccentPurple else SurfaceElevated)
                        .border(1.dp, OutlineSubtle, RoundedCornerShape(14.dp))
                        .clickable {
                            onSelectRequest(option.request)
                            onShowResults()
                        }
                        .padding(horizontal = 18.dp, vertical = 12.dp),
                ) {
                    Text(
                        text = year.toString(),
                        color = TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
        Spacer(Modifier.height(4.dp))
    }
}

// endregion
