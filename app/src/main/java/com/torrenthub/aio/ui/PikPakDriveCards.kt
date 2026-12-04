package com.torrenthub.aio.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.torrenthub.aio.R
import com.torrenthub.aio.model.PikPakDriveItem
import com.torrenthub.aio.model.PikPakFolderPreview
import com.torrenthub.aio.network.HttpClient
import com.torrenthub.aio.util.Formatters
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val FolderBackYellow = Color(0xFFE5A01C)
private val FolderFrontYellow = Color(0xFFFFC53D)

private val CardDateFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.ROOT)

private fun formatCardDate(item: PikPakDriveItem): String = try {
    OffsetDateTime.parse(item.modifiedAt).atZoneSameInstant(ZoneId.systemDefault()).format(CardDateFormat)
} catch (_: Exception) {
    item.modifiedTime
}

private fun formatDuration(totalSec: Long): String {
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s)
    else String.format(Locale.ROOT, "%02d:%02d", m, s)
}

@Composable
private fun fileTypeIcon(item: PikPakDriveItem): Pair<ImageVector, Color> {
    val p = AppTheme.palette
    return when {
        item.isFolder -> Icons.Default.Folder to p.accentAmber
        item.isVideo -> Icons.Default.Movie to p.accentBlue
        item.isImage -> Icons.Default.Image to p.accentGreen
        item.isSubtitle -> Icons.Default.Subtitles to p.accentPurple
        else -> Icons.AutoMirrored.Filled.InsertDriveFile to p.textMuted
    }
}

/** Gambar dari CDN PikPak. URL-nya sudah bertanda tangan, jadi token akun tidak ikut dikirim. */
@Composable
private fun PikPakImage(url: String, modifier: Modifier, contentScale: ContentScale = ContentScale.Crop) {
    val context = LocalContext.current
    val request = remember(url) {
        ImageRequest.Builder(context)
            .data(url)
            .addHeader("User-Agent", HttpClient.DEFAULT_UA)
            .addHeader("Referer", "https://mypikpak.com/")
            .crossfade(true)
            .build()
    }
    AsyncImage(model = request, contentDescription = null, contentScale = contentScale, modifier = modifier)
}

/** Folder kuning dengan sampul yang mengintip dari balik lipatan depan. */
@Composable
private fun FolderArtwork(coverUrl: String, modifier: Modifier) {
    Box(modifier) {
        // Tab dan punggung folder
        Box(
            Modifier.align(Alignment.TopStart).fillMaxWidth(0.42f).fillMaxHeight(0.24f)
                .clip(RoundedCornerShape(topStart = 7.dp, topEnd = 7.dp))
                .background(FolderBackYellow)
        )
        Box(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(0.86f)
                .clip(RoundedCornerShape(topEnd = 7.dp, bottomStart = 9.dp, bottomEnd = 9.dp))
                .background(FolderBackYellow)
        )
        if (coverUrl.isNotBlank()) {
            Box(
                Modifier.align(Alignment.TopCenter).fillMaxWidth(0.86f).fillMaxHeight()
                    .padding(top = 11.dp, bottom = 12.dp)
                    .clip(RoundedCornerShape(5.dp))
            ) {
                PikPakImage(coverUrl, Modifier.fillMaxSize())
            }
        }
        Box(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(0.52f)
                .clip(RoundedCornerShape(9.dp))
                .background(FolderFrontYellow)
        )
    }
}

@Composable
private fun OverlayBadge(text: String, modifier: Modifier, color: Color = Color.White) {
    Text(
        text,
        fontSize = 10.sp,
        fontWeight = FontWeight.Bold,
        color = color,
        maxLines = 1,
        modifier = modifier
            .padding(5.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(Color.Black.copy(alpha = 0.72f))
            .padding(horizontal = 5.dp, vertical = 1.dp)
    )
}

@Composable
private fun folderCountText(preview: PikPakFolderPreview?): String? = when {
    preview == null || preview.itemCount < 0 -> null
    preview.hasMore -> stringResource(R.string.pikpak_item_count_more, preview.itemCount)
    else -> pluralStringResource(R.plurals.pikpak_item_count, preview.itemCount, preview.itemCount)
}

/** Meminta sampul dan jumlah item selama kartu folder terlihat. */
@Composable
private fun rememberFolderPreview(vm: AppViewModel, item: PikPakDriveItem): PikPakFolderPreview? {
    if (!item.isFolder) return null
    val preview = vm.pikpakFolderPreviews[item.id]
    LaunchedEffect(item.id, preview == null) { vm.loadPikPakFolderPreview(item.id) }
    return preview
}

@Composable
private fun MoreButton(onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(32.dp)) {
        Icon(
            Icons.Default.MoreVert,
            contentDescription = stringResource(R.string.pikpak_cd_more),
            tint = AppTheme.palette.textMuted,
            modifier = Modifier.size(20.dp)
        )
    }
}

@Composable
fun PikPakGridCard(
    vm: AppViewModel,
    item: PikPakDriveItem,
    subtitleState: Boolean?,
    busy: Boolean,
    onClick: () -> Unit,
    onMore: () -> Unit
) {
    val p = AppTheme.palette
    val preview = rememberFolderPreview(vm, item)
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(12.dp),
        border = p.cardBorder,
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick)
    ) {
        Column {
            Box(
                modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f),
                contentAlignment = Alignment.Center
            ) {
                if (item.isFolder) {
                    FolderArtwork(
                        coverUrl = item.thumbnailUrl.ifBlank { preview?.coverUrl.orEmpty() },
                        modifier = Modifier.fillMaxHeight(0.82f).aspectRatio(1.3f)
                    )
                } else {
                    // Ikon tetap tergambar di belakang bila thumbnail kosong atau gagal dimuat
                    val (icon, tint) = fileTypeIcon(item)
                    if (item.thumbnailUrl.isBlank() && item.iconUrl.isNotBlank()) {
                        PikPakImage(item.iconUrl, Modifier.size(48.dp), ContentScale.Fit)
                    } else {
                        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(40.dp))
                    }
                    if (item.thumbnailUrl.isNotBlank()) PikPakImage(item.thumbnailUrl, Modifier.matchParentSize())
                    if (item.isVideo && item.durationSec > 0) {
                        OverlayBadge(formatDuration(item.durationSec), Modifier.align(Alignment.BottomEnd))
                    }
                    if (subtitleState != null) {
                        OverlayBadge(
                            stringResource(if (subtitleState) R.string.pikpak_sub_yes else R.string.pikpak_sub_no),
                            Modifier.align(Alignment.TopStart),
                            if (subtitleState) Color(0xFF4ADE80) else Color.White
                        )
                    }
                }
                if (busy) CircularProgressIndicator(Modifier.size(26.dp), strokeWidth = 3.dp)
            }
            Column(modifier = Modifier.padding(start = 9.dp, end = 2.dp, top = 6.dp, bottom = 3.dp)) {
                Text(
                    item.name,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 12.5.sp,
                    lineHeight = 16.sp,
                    color = p.textPrimary,
                    minLines = 2,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(end = 7.dp)
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val info = listOfNotNull(
                        if (item.isFolder) folderCountText(preview) else Formatters.formatBytes(item.size),
                        formatCardDate(item).takeIf { it.isNotBlank() }
                    ).joinToString(" · ")
                    Text(
                        info,
                        fontSize = 10.5.sp,
                        color = p.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    MoreButton(onMore)
                }
            }
        }
    }
}

@Composable
fun PikPakListRow(
    vm: AppViewModel,
    item: PikPakDriveItem,
    subtitleState: Boolean?,
    busy: Boolean,
    onClick: () -> Unit,
    onPlay: () -> Unit,
    onMore: () -> Unit
) {
    val p = AppTheme.palette
    val preview = rememberFolderPreview(vm, item)
    Surface(
        color = p.cardSurface,
        shape = RoundedCornerShape(10.dp),
        border = p.cardBorder,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(start = 10.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier.size(width = 64.dp, height = 44.dp).clip(RoundedCornerShape(6.dp)).background(p.chipBg),
                contentAlignment = Alignment.Center
            ) {
                if (item.isFolder) {
                    FolderArtwork(
                        coverUrl = item.thumbnailUrl.ifBlank { preview?.coverUrl.orEmpty() },
                        modifier = Modifier.size(width = 48.dp, height = 38.dp)
                    )
                } else {
                    val (icon, tint) = fileTypeIcon(item)
                    Icon(icon, contentDescription = null, tint = tint)
                    if (item.thumbnailUrl.isNotBlank()) PikPakImage(item.thumbnailUrl, Modifier.matchParentSize())
                }
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    item.name,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                    color = p.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                val meta = listOfNotNull(
                    if (item.isFolder) folderCountText(preview) else Formatters.formatBytes(item.size),
                    item.durationSec.takeIf { it > 0 }?.let { formatDuration(it) },
                    formatCardDate(item).takeIf { it.isNotBlank() }
                ).joinToString(" · ")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(meta, fontSize = 10.5.sp, color = p.textMuted, maxLines = 1, modifier = Modifier.weight(1f, fill = false))
                    if (subtitleState != null) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            stringResource(if (subtitleState) R.string.pikpak_sub_yes else R.string.pikpak_sub_no),
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = if (subtitleState) p.accentGreen else p.textMuted,
                            maxLines = 1
                        )
                    }
                }
            }
            if (busy) {
                CircularProgressIndicator(Modifier.padding(horizontal = 10.dp).size(20.dp), strokeWidth = 2.dp)
            } else if (item.isVideo) {
                IconButton(onClick = onPlay) {
                    Icon(Icons.Default.PlayCircle, contentDescription = stringResource(R.string.pikpak_btn_open_with), tint = p.accentGreen)
                }
            }
            MoreButton(onMore)
        }
    }
}
