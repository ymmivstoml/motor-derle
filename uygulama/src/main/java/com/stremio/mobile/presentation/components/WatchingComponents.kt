package com.stremio.mobile.presentation.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.stremio.mobile.core.theme.AccentPurple
import com.stremio.mobile.core.theme.CardFallback
import com.stremio.mobile.core.theme.MutedText
import com.stremio.mobile.core.theme.ScreenGutter
import com.stremio.mobile.data.UserListItem
import com.stremio.mobile.data.UserListsStore
import com.stremio.mobile.data.model.CatalogItem

/** Library sekmeleri: "library", "watching" ya da bir kullanici listesinin kimligi. */
const val LIBRARY_TAB_LIBRARY = "library"
const val LIBRARY_TAB_WATCHING = "watching"
const val LIBRARY_TAB_FINISHED = "finished"

/** "tt123:6:5" -> "6. sezon 5. bölüm" (dizi degilse null). */
fun watchingEpisodeLabel(item: CatalogItem): String? {
    val parts = item.continueWatchingVideoId?.split(":") ?: return null
    if (parts.size < 3) return null
    val season = parts[parts.size - 2].toIntOrNull() ?: return null
    val episode = parts[parts.size - 1].toIntOrNull() ?: return null
    return "$season. sezon $episode. bölüm"
}

/** Ana sayfadaki buyuk "Izlediklerim" bolumu: en fazla 2 kart alt alta + "Tumunu gor". */
@Composable
fun WatchingSection(
    items: List<CatalogItem>,
    onPlay: (CatalogItem) -> Unit,
    onEpisodes: (CatalogItem) -> Unit,
    onAdd: (CatalogItem) -> Unit,
    onSeeAll: () -> Unit,
) {
    if (items.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = ScreenGutter, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "İzlediklerim",
                color = Color.White,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            if (items.size > 2) {
                TextButton(onClick = onSeeAll) {
                    Text("Tümünü gör (${items.size})", color = AccentPurple, fontSize = 14.sp)
                }
            }
        }
        items.take(2).forEach { item ->
            WatchingCard(
                item = item,
                onPlay = { onPlay(item) },
                onEpisodes = { onEpisodes(item) },
                onAdd = { onAdd(item) },
                modifier = Modifier.padding(horizontal = ScreenGutter),
            )
        }
    }
}

/** Izlenen bir film/dizi karti: kapak, ad, kalinan bolum, ilerleme ve Oynat / Bolumler / Ekle. */
@Composable
fun WatchingCard(
    item: CatalogItem,
    onPlay: () -> Unit,
    onEpisodes: () -> Unit,
    onAdd: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(Color.White.copy(alpha = 0.06f))
            .clickable(onClick = onPlay)
            .padding(10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AsyncImage(
            model = ImageRequest.Builder(LocalContext.current)
                .data(item.poster)
                .size(200, 300)
                .crossfade(true)
                .build(),
            contentDescription = item.name,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .width(84.dp)
                .height(126.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(CardFallback),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = item.name,
                color = Color.White,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val label = watchingEpisodeLabel(item) ?: if (item.type == "movie") "Film" else null
            if (label != null) {
                Text(text = label, color = MutedText, fontSize = 13.sp)
            }
            val progress = (item.progress ?: 0f).coerceIn(0f, 1f)
            if (progress > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.15f)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(progress)
                            .height(4.dp)
                            .background(AccentPurple),
                    )
                }
            }
            Spacer(modifier = Modifier.height(2.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                WatchingAction(Icons.Outlined.PlayArrow, "Oynat", filled = true, onClick = onPlay)
                WatchingAction(
                    Icons.Outlined.Menu,
                    if (item.type == "series") "Bölümler" else "Detay",
                    onClick = onEpisodes,
                )
                WatchingAction(Icons.Outlined.Add, "Ekle", onClick = onAdd)
            }
        }
    }
}

@Composable
private fun WatchingAction(icon: ImageVector, label: String, filled: Boolean = false, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(99.dp))
            .background(if (filled) AccentPurple else Color.White.copy(alpha = 0.10f))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
        Text(label, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

/** Kutuphane ustundeki sekmeler: Kutuphane, Izlediklerim, kullanici listeleri, + Yeni liste. */
@Composable
fun LibraryTabsRow(
    selected: String,
    onSelect: (String) -> Unit,
    onCreateList: () -> Unit,
) {
    val lists by UserListsStore.lists.collectAsState()
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = ScreenGutter),
    ) {
        item { LibraryTab("Kütüphane", selected == LIBRARY_TAB_LIBRARY) { onSelect(LIBRARY_TAB_LIBRARY) } }
        item { LibraryTab("İzlediklerim", selected == LIBRARY_TAB_WATCHING) { onSelect(LIBRARY_TAB_WATCHING) } }
        item { LibraryTab("İzlenenler", selected == LIBRARY_TAB_FINISHED) { onSelect(LIBRARY_TAB_FINISHED) } }
        items(lists, key = { it.id }) { list ->
            LibraryTab("${list.name} (${list.items.size})", selected == list.id) { onSelect(list.id) }
        }
        item { LibraryTab("＋ Yeni liste", selected = false, onClick = onCreateList) }
    }
}

@Composable
private fun LibraryTab(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(99.dp))
            .background(if (selected) AccentPurple else Color.White.copy(alpha = 0.08f))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Text(
            label,
            color = if (selected) Color.White else MutedText,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
        )
    }
}

/** "Ekle": hangi listelerde oldugunu gosterir, dokununca ekler/cikarir; yeni liste de acilabilir. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddToListSheet(
    item: CatalogItem,
    onDismiss: () -> Unit,
) {
    val lists by UserListsStore.lists.collectAsState()
    var newName by remember { mutableStateOf("") }
    val listItem = remember(item) { UserListItem(item.type, item.id, item.name, item.poster) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Color(0xFF1B1A26),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Listeye ekle", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text(item.name, color = MutedText, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(modifier = Modifier.height(4.dp))
            lists.forEach { list ->
                val inList = list.items.any { it.type == item.type && it.id == item.id }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (inList) AccentPurple.copy(alpha = 0.25f) else Color.White.copy(alpha = 0.06f))
                        .clickable { UserListsStore.toggle(list.id, listItem) }
                        .padding(horizontal = 14.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = list.name,
                        color = Color.White,
                        fontSize = 16.sp,
                        modifier = Modifier.weight(1f),
                    )
                    Text("${list.items.size}", color = MutedText, fontSize = 13.sp)
                    Spacer(modifier = Modifier.width(10.dp))
                    Box(
                        modifier = Modifier
                            .size(24.dp)
                            .clip(CircleShape)
                            .background(if (inList) AccentPurple else Color.Transparent)
                            .border(1.5.dp, if (inList) AccentPurple else MutedText, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (inList) {
                            Icon(Icons.Outlined.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it.take(40) },
                    placeholder = { Text("Yeni liste adı", color = MutedText) },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedBorderColor = AccentPurple,
                    ),
                )
                TextButton(
                    onClick = {
                        UserListsStore.create(newName)?.let { created ->
                            if (!UserListsStore.contains(created.id, item.type, item.id)) {
                                UserListsStore.toggle(created.id, listItem)
                            }
                        }
                        newName = ""
                    },
                    enabled = newName.isNotBlank(),
                ) { Text("Oluştur", color = AccentPurple) }
            }
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

/** Kutuphaneden yeni liste olusturma penceresi. */
@Composable
fun CreateListDialog(onDismiss: () -> Unit, onCreated: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Yeni liste") },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(40) },
                placeholder = { Text("Örn. Hafta sonu filmleri") },
                singleLine = true,
            )
        },
        confirmButton = {
            TextButton(
                onClick = { UserListsStore.create(name)?.let { onCreated(it.id) }; onDismiss() },
                enabled = name.isNotBlank(),
            ) { Text("Oluştur") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Vazgeç") } },
    )
}

/** Bir kullanici listesinin basligi: liste adi + sil. */
@Composable
fun UserListHeader(name: String, count: Int, onDelete: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ScreenGutter),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "$name · $count",
            color = MutedText,
            fontSize = 14.sp,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = { confirm = true }) {
            Icon(Icons.Outlined.Delete, contentDescription = null, tint = MutedText, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(4.dp))
            Text("Listeyi sil", color = MutedText, fontSize = 13.sp)
        }
    }
    if (confirm) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Liste silinsin mi?") },
            text = { Text("\"$name\" listesi silinecek. İçindeki filmler/diziler kütüphanenden silinmez.") },
            confirmButton = { TextButton(onClick = { confirm = false; onDelete() }) { Text("Sil") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Vazgeç") } },
        )
    }
}
