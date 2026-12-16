package com.stremio.mobile.download

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

private val RowBackground = Color(0x14FFFFFF)
private val Muted = Color(0xFF9D92AD)
private val Danger = Color(0xFFFF7B7B)
private val Accent = Color(0xFF9B87FF)

/**
 * Ana menudeki "Downloads" sekmesinin icerigi.
 * Ustte inen/duraklatilmis indirmeler, altta dizi ve film klasorleri.
 */
@Composable
fun DownloadsSection(
    onPlay: (File) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var groups by remember { mutableStateOf(emptyList<DownloadGroup>()) }
    var storage by remember { mutableStateOf<Pair<Long, Long>?>(null) }

    LaunchedEffect(Unit) {
        var tick = 0
        while (true) {
            // Dosya taramasi arka planda: kaydirirken takilma yapmasin.
            groups = withContext(Dispatchers.IO) { StreamDownloader.groups(context) }
            if (tick % 5 == 0) {
                storage = withContext(Dispatchers.IO) { StreamDownloader.storageInfo(context) }
            }
            tick++
            delay(2000)
        }
    }

    fun toast(message: String) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = "İndirilenler",
            color = Color.White,
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(bottom = 4.dp, top = 4.dp)
        )
        storage?.let { (free, used) ->
            fun gb(bytes: Long) = String.format(java.util.Locale("tr"), "%.1f GB", bytes / (1024.0 * 1024.0 * 1024.0))
            Text(
                text = "Boş alan ${gb(free)}  ·  İndirilenler ${gb(used)}",
                color = Color.White.copy(alpha = 0.6f),
                fontSize = 13.sp,
                modifier = Modifier.padding(bottom = 10.dp),
            )
        }

        // Inen ve duraklatilmis olanlar
        StreamDownloader.active.forEach { item ->
            DownloadCard(
                title = item.name,
                subtitle = item.status + "  ·  " + StreamDownloader.progressText(item),
                onClick = null,
            ) {
                if (item.isRunning) {
                    ActionIcon(Icons.Filled.Pause, "Duraklat", Color.White) {
                        StreamDownloader.pause(item)
                    }
                } else {
                    ActionIcon(Icons.Filled.PlayArrow, "Devam et", Accent) {
                        StreamDownloader.resume(item)
                    }
                }
                ActionIcon(Icons.Outlined.Delete, "Sil", Danger) {
                    StreamDownloader.deleteActive(item)
                }
            }
        }

        if (groups.isEmpty() && StreamDownloader.active.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 40.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "Henüz indirilen bir şey yok.\nKaynak listesinde ya da oynatıcıda indirme simgesine bas.",
                    color = Muted,
                    fontSize = 14.sp
                )
            }
        }

        groups.forEach { group ->
            Text(
                text = group.name,
                color = Color.White,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 16.dp, bottom = 6.dp)
            )
            group.files.forEach { entry ->
                val subtitle = if (entry.isPartial) {
                    val total = entry.total
                    if (total != null && total > 0) {
                        val percent = (entry.size * 100 / total).toInt().coerceIn(0, 100)
                        "Yarım kaldı  ·  " + StreamDownloader.readableSize(entry.size) +
                            " / " + StreamDownloader.readableSize(total) + " (%" + percent + ")"
                    } else {
                        "Yarım kaldı  ·  " + StreamDownloader.readableSize(entry.size)
                    }
                } else {
                    StreamDownloader.readableSize(entry.size)
                }

                DownloadCard(
                    title = entry.displayName,
                    subtitle = subtitle,
                    onClick = { onPlay(entry.file) },
                ) {
                    if (entry.isPartial) {
                        ActionIcon(Icons.Filled.PlayArrow, "Devam et", Accent) {
                            toast(StreamDownloader.resumePartial(context, entry.file))
                        }
                    }
                    ActionIcon(Icons.Outlined.Delete, "Sil", Danger) {
                        StreamDownloader.delete(entry.file)
                        groups = groups.map { g -> g.copy(files = g.files.filter { it.file != entry.file }) }
                            .filter { it.files.isNotEmpty() }
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloadCard(
    title: String,
    subtitle: String,
    onClick: (() -> Unit)?,
    actions: @Composable () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(RowBackground)
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(start = 12.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = Color.White,
                fontSize = 14.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                color = Muted,
                fontSize = 12.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            actions()
        }
    }
}

@Composable
private fun ActionIcon(
    icon: ImageVector,
    description: String,
    tint: Color,
    onClick: () -> Unit,
) {
    IconButton(onClick = onClick) {
        Icon(
            imageVector = icon,
            contentDescription = description,
            tint = tint,
            modifier = Modifier.size(22.dp)
        )
    }
}
