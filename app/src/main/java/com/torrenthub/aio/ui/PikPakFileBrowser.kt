package com.torrenthub.aio.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.Sort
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.torrenthub.aio.R
import com.torrenthub.aio.model.PikPakDriveItem
import com.torrenthub.aio.util.ExternalPlayerHelper
import com.torrenthub.aio.util.Formatters
import kotlinx.coroutines.launch
import java.util.Locale

private fun sortPikPakItems(items: List<PikPakDriveItem>, mode: String): List<PikPakDriveItem> {
    val byName = compareBy<PikPakDriveItem> { it.name.lowercase(Locale.ROOT) }
    val secondary = when (mode) {
        "size" -> compareByDescending<PikPakDriveItem> { it.size }.then(byName)
        "date" -> compareByDescending<PikPakDriveItem> { it.modifiedTime }.then(byName)
        else -> byName
    }
    return items.sortedWith(compareByDescending<PikPakDriveItem> { it.isFolder }.then(secondary))
}

private fun formatDuration(totalSec: Long): String {
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s)
    else String.format(Locale.ROOT, "%02d:%02d", m, s)
}

/**
 * Browser file My Drive PikPak. Seluruh layar adalah satu LazyColumn:
 * [header] ikut tergulung, sedangkan bilah navigasi menempel di atas.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PikPakFileBrowser(
    vm: AppViewModel,
    modifier: Modifier = Modifier,
    header: @Composable () -> Unit
) {
    val p = AppTheme.palette
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var busyLinkId by remember { mutableStateOf<String?>(null) }
    var actionItem by remember { mutableStateOf<PikPakDriveItem?>(null) }
    var previewItem by remember { mutableStateOf<PikPakDriveItem?>(null) }

    val allItems = vm.pikpakDirItems.toList()
    val visibleItems = remember(allItems, vm.pikpakSortMode, vm.pikpakNameFilter) {
        val query = vm.pikpakNameFilter.trim()
        val filtered = if (query.isEmpty()) allItems
        else allItems.filter { it.name.contains(query, ignoreCase = true) }
        sortPikPakItems(filtered, vm.pikpakSortMode)
    }
    val hasMore = vm.pikpakNextPageToken.isNotBlank()

    fun withLink(item: PikPakDriveItem, fetch: suspend () -> String, use: (String) -> Unit) {
        scope.launch {
            busyLinkId = item.id
            try {
                use(fetch())
            } catch (e: Exception) {
                vm.emitToast("❌ ${e.message}")
            } finally {
                if (busyLinkId == item.id) busyLinkId = null
            }
        }
    }

    fun play(item: PikPakDriveItem) {
        vm.openPlayer(item)
    }

    fun copyStreamLink(item: PikPakDriveItem) {
        withLink(item, { vm.fetchPikPakStreamLinkSuspend(item) }) { url ->
            ExternalPlayerHelper.copyToClipboard(context, "PikPak Stream URL", url)
            vm.emitToast(vm.str(R.string.toast_pikpak_stream_copied, item.name))
        }
    }

    fun copyDownloadLink(item: PikPakDriveItem) {
        withLink(item, { vm.fetchPikPakDownloadLinkSuspend(item) }) { url ->
            ExternalPlayerHelper.copyToClipboard(context, "PikPak Download URL", url)
            vm.emitToast(vm.str(R.string.toast_pikpak_stream_copied, item.name))
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item(key = "header") {
            Column(
                modifier = Modifier.padding(top = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) { header() }
        }

        stickyHeader(key = "toolbar") { BrowserToolbar(vm) }

        when {
            vm.isLoadingPikPakDir && allItems.isEmpty() -> item(key = "loading") {
                Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
            vm.pikpakDirError != null -> item(key = "error") {
                Column(horizontalAlignment = Alignment.Start) {
                    Text("⚠️ ${vm.pikpakDirError}", fontSize = 12.sp, color = p.accentRed)
                    TextButton(onClick = { vm.loadPikPakDirectory() }) {
                        Text(stringResource(R.string.pikpak_btn_retry))
                    }
                }
            }
            visibleItems.isEmpty() && !hasMore -> item(key = "empty") {
                Text(
                    stringResource(
                        if (allItems.isEmpty()) R.string.pikpak_folder_empty
                        else R.string.pikpak_filter_no_match
                    ),
                    fontSize = 12.5.sp,
                    color = p.textMuted,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            }
        }

        if (vm.pikpakDirError == null) {
            items(visibleItems, key = { "file_${it.id}" }) { item ->
                DriveItemRow(
                    item = item,
                    // Tanpa semua halaman, ketiadaan subtitle belum bisa dipastikan
                    subtitleState = if (!item.isVideo) null
                    else if (vm.videoHasMatchingSubtitleInDir(item, allItems)) true
                    else if (hasMore) null
                    else false,
                    busy = busyLinkId == item.id || vm.busyPikPakItemId == item.id,
                    onClick = { if (item.isFolder) vm.openPikPakSubfolder(item) else actionItem = item },
                    onPlay = { play(item) }
                )
            }

            if (hasMore) {
                item(key = "more") {
                    val loadError = vm.pikpakLoadMoreError
                    if (loadError == null) {
                        // Footer hanya dikomposisi saat terlihat, jadi halaman berikutnya dimuat saat digulir
                        LaunchedEffect(vm.pikpakNextPageToken, vm.isLoadingPikPakDir) {
                            vm.loadMorePikPakDirectory()
                        }
                        Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                        }
                    } else {
                        Column {
                            Text("⚠️ $loadError", fontSize = 12.sp, color = p.accentRed)
                            TextButton(onClick = { vm.loadMorePikPakDirectory() }) {
                                Text(stringResource(R.string.pikpak_btn_retry))
                            }
                        }
                    }
                }
            }
        }
    }

    actionItem?.let { item ->
        FileActionSheet(
            item = item,
            onDismiss = { actionItem = null },
            onPlay = { play(item) },
            onCopyStream = { copyStreamLink(item) },
            onCopyDownload = { copyDownloadLink(item) },
            onDownload = { vm.downloadPikPakFile(item) },
            onSearchSubtitle = { vm.searchSubtitleForPikPakVideo(item) },
            onSendGemini = { vm.sendPikPakSubtitleToGemini(item) },
            onPreview = { previewItem = item },
            onFindDuplicates = { vm.findPikPakDuplicatesOf(item) }
        )
    }

    previewItem?.let { item ->
        SubtitlePreviewDialog(vm = vm, item = item, onDismiss = { previewItem = null })
    }
}

@Composable
private fun BrowserToolbar(vm: AppViewModel) {
    val p = AppTheme.palette
    var sortMenuOpen by remember { mutableStateOf(false) }
    val crumbScroll = rememberScrollState()
    val stack = vm.pikpakBrowserStack.toList()

    LaunchedEffect(stack.size, crumbScroll.maxValue) { crumbScroll.animateScrollTo(crumbScroll.maxValue) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(p.background)
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                modifier = Modifier.weight(1f).horizontalScroll(crumbScroll),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val names = listOf("My Drive") + stack.map { it.second }
                names.forEachIndexed { depth, name ->
                    if (depth > 0) {
                        Icon(Icons.Default.ChevronRight, contentDescription = null, tint = p.textMuted, modifier = Modifier.size(16.dp))
                    }
                    val isCurrent = depth == stack.size
                    TextButton(
                        onClick = { vm.navigateToPikPakDepth(depth) },
                        enabled = !isCurrent,
                        contentPadding = PaddingValues(horizontal = 6.dp)
                    ) {
                        Text(
                            name,
                            fontSize = 13.sp,
                            fontWeight = if (isCurrent) FontWeight.ExtraBold else FontWeight.Medium,
                            color = if (isCurrent) p.textPrimary else p.accentBlue,
                            maxLines = 1
                        )
                    }
                }
            }
            IconButton(onClick = { vm.openPikPakAiHub() }) {
                Icon(Icons.Default.AutoAwesome, contentDescription = stringResource(R.string.aihub_title), tint = p.accentPurple)
            }
            val isTarget = vm.pikpakCreds.targetFolderId == vm.currentPikPakFolderId
            IconButton(onClick = { vm.setCurrentDirAsPikPakTarget() }, enabled = !isTarget) {
                Icon(
                    Icons.Default.PushPin,
                    contentDescription = stringResource(
                        if (isTarget) R.string.pikpak_btn_target_active else R.string.pikpak_btn_set_target
                    ),
                    tint = if (isTarget) p.accentGreen else p.textMuted
                )
            }
            Box {
                IconButton(onClick = { sortMenuOpen = true }) {
                    Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = stringResource(R.string.pikpak_cd_sort), tint = p.textPrimary)
                }
                DropdownMenu(expanded = sortMenuOpen, onDismissRequest = { sortMenuOpen = false }) {
                    listOf(
                        "name" to R.string.pikpak_sort_name,
                        "size" to R.string.pikpak_sort_size,
                        "date" to R.string.pikpak_sort_date
                    ).forEach { (mode, label) ->
                        DropdownMenuItem(
                            text = { Text(stringResource(label)) },
                            leadingIcon = {
                                if (vm.pikpakSortMode == mode) Icon(Icons.Default.Check, contentDescription = null)
                            },
                            onClick = {
                                vm.pikpakSortMode = mode
                                sortMenuOpen = false
                            }
                        )
                    }
                }
            }
            IconButton(onClick = { vm.loadPikPakDirectory() }) {
                if (vm.isLoadingPikPakDir) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.cd_refresh), tint = p.textPrimary)
                }
            }
        }
        OutlinedTextField(
            value = vm.pikpakNameFilter,
            onValueChange = { vm.pikpakNameFilter = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            placeholder = { Text(stringResource(R.string.pikpak_filter_hint), fontSize = 12.5.sp) },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            trailingIcon = {
                if (vm.pikpakNameFilter.isNotEmpty()) {
                    IconButton(onClick = { vm.pikpakNameFilter = "" }) {
                        Icon(Icons.Default.Close, contentDescription = stringResource(R.string.cd_close))
                    }
                }
            },
            textStyle = LocalTextStyle.current.copy(fontSize = 13.sp)
        )
    }
}

@Composable
private fun DriveItemRow(
    item: PikPakDriveItem,
    subtitleState: Boolean?,
    busy: Boolean,
    onClick: () -> Unit,
    onPlay: () -> Unit
) {
    val p = AppTheme.palette
    Surface(
        color = p.cardSurface,
        shape = RoundedCornerShape(10.dp),
        border = p.cardBorder,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)
    ) {
        Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            val (icon, tint) = when {
                item.isFolder -> Icons.Default.Folder to p.accentBlue
                item.isVideo -> Icons.Default.Movie to p.accentBlue
                item.isSubtitle -> Icons.Default.Subtitles to p.accentPurple
                else -> Icons.AutoMirrored.Filled.InsertDriveFile to p.textMuted
            }
            Box(
                modifier = Modifier.size(width = 64.dp, height = 44.dp).clip(RoundedCornerShape(6.dp)).background(p.chipBg),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = null, tint = tint)
                if (!item.isFolder && item.thumbnailUrl.isNotBlank()) {
                    AsyncImage(
                        model = item.thumbnailUrl,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.matchParentSize()
                    )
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
                val meta = buildList {
                    if (!item.isFolder) add(Formatters.formatBytes(item.size))
                    if (item.durationSec > 0) add(formatDuration(item.durationSec))
                    if (item.modifiedTime.isNotBlank()) add(item.modifiedTime)
                }.joinToString(" · ")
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
            when {
                busy -> CircularProgressIndicator(Modifier.padding(12.dp).size(20.dp), strokeWidth = 2.dp)
                item.isVideo -> IconButton(onClick = onPlay) {
                    Icon(Icons.Default.PlayCircle, contentDescription = stringResource(R.string.pikpak_btn_open_with), tint = p.accentGreen)
                }
                item.isFolder -> Icon(Icons.Default.ChevronRight, contentDescription = null, tint = p.textMuted)
                else -> Icon(Icons.Default.MoreVert, contentDescription = null, tint = p.textMuted)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FileActionSheet(
    item: PikPakDriveItem,
    onDismiss: () -> Unit,
    onPlay: () -> Unit,
    onCopyStream: () -> Unit,
    onCopyDownload: () -> Unit,
    onDownload: () -> Unit,
    onSearchSubtitle: () -> Unit,
    onSendGemini: () -> Unit,
    onPreview: () -> Unit,
    onFindDuplicates: () -> Unit
) {
    val p = AppTheme.palette

    @Composable
    fun Action(icon: ImageVector, label: String, onClick: () -> Unit) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable {
                    onDismiss()
                    onClick()
                }
                .padding(horizontal = 20.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(icon, contentDescription = null, tint = p.accentBlue)
            Spacer(Modifier.width(14.dp))
            Text(label, fontSize = 14.sp, color = p.textPrimary)
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = p.barSurface) {
        Column(modifier = Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            Text(
                item.name,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
                color = p.textPrimary,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 20.dp)
            )
            Text(
                Formatters.formatBytes(item.size),
                fontSize = 11.5.sp,
                color = p.textMuted,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
            )
            if (item.isVideo) {
                Action(Icons.Default.PlayCircle, stringResource(R.string.pikpak_btn_open_with), onPlay)
                Action(Icons.Default.Link, stringResource(R.string.pikpak_action_copy_stream), onCopyStream)
                Action(Icons.Default.Search, stringResource(R.string.pikpak_btn_search_sub), onSearchSubtitle)
                Action(Icons.Default.ContentCopy, stringResource(R.string.aihub_action_find_dup), onFindDuplicates)
            }
            if (item.isSubtitle) {
                Action(Icons.Default.AutoAwesome, stringResource(R.string.pikpak_btn_send_gemini), onSendGemini)
                Action(Icons.Default.Visibility, stringResource(R.string.common_preview), onPreview)
            }
            Action(Icons.Default.Download, stringResource(R.string.pikpak_action_download), onDownload)
            Action(Icons.Default.ContentCopy, stringResource(R.string.pikpak_action_copy_download), onCopyDownload)
        }
    }
}

@Composable
private fun SubtitlePreviewDialog(vm: AppViewModel, item: PikPakDriveItem, onDismiss: () -> Unit) {
    val p = AppTheme.palette
    var loading by remember(item.id) { mutableStateOf(true) }
    var lines by remember(item.id) { mutableStateOf<List<String>>(emptyList()) }

    LaunchedEffect(item.id) {
        lines = try {
            vm.fetchPikPakSubtitleTextSuspend(item).lines()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            listOf("❌ ${e.message}")
        }
        loading = false
    }

    val padW = lines.size.toString().length.coerceAtLeast(3)
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            color = p.barSurface,
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, p.borderColor),
            modifier = Modifier.fillMaxWidth(0.96f).fillMaxHeight(0.88f)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier.fillMaxWidth().background(p.cardSurface).padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(item.name, fontWeight = FontWeight.Bold, color = p.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (!loading) {
                            Text(stringResource(R.string.gemini_lines_count, lines.size), fontSize = 11.sp, color = p.accentBlue)
                        }
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = stringResource(R.string.cd_close), tint = p.textPrimary)
                    }
                }
                if (loading) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                } else {
                    LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxWidth().background(p.consoleSurface),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        items(lines.size) { idx ->
                            Row(modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
                                Text(
                                    "${(idx + 1).toString().padStart(padW, ' ')}. ",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    color = p.textMuted
                                )
                                Text(
                                    lines[idx],
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.5.sp,
                                    color = p.textPrimary,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
