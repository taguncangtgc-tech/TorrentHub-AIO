package com.torrenthub.aio.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.torrenthub.aio.R
import com.torrenthub.aio.model.PikPakDriveItem
import com.torrenthub.aio.util.ExternalPlayerHelper
import com.torrenthub.aio.util.Formatters
import kotlinx.coroutines.launch
import java.util.Locale

private const val TOOLBAR_SLOT_INDEX = 1

private fun sortPikPakItems(items: List<PikPakDriveItem>, mode: String): List<PikPakDriveItem> {
    val byName = compareBy<PikPakDriveItem> { it.name.lowercase(Locale.ROOT) }
    val secondary = when (mode) {
        "size" -> compareByDescending<PikPakDriveItem> { it.size }.then(byName)
        "date" -> compareByDescending<PikPakDriveItem> { it.modifiedAt.ifBlank { it.modifiedTime } }.then(byName)
        else -> byName
    }
    return items.sortedWith(compareByDescending<PikPakDriveItem> { it.isFolder }.then(secondary))
}

/**
 * Browser file My Drive PikPak, tampilan Grid atau List. Seluruh layar adalah satu LazyVerticalGrid:
 * [header] ikut tergulung. LazyVerticalGrid belum punya stickyHeader, jadi bilah navigasi
 * digambar di atas grid dan mengikuti item kosong setinggi dirinya sampai mentok di atas.
 */
@Composable
fun PikPakFileBrowser(
    vm: AppViewModel,
    modifier: Modifier = Modifier,
    header: @Composable () -> Unit
) {
    val p = AppTheme.palette
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val gridState = rememberLazyGridState()
    var toolbarHeightPx by remember { mutableIntStateOf(0) }

    var busyLinkId by remember { mutableStateOf<String?>(null) }
    var actionItem by remember { mutableStateOf<PikPakDriveItem?>(null) }
    var previewItem by remember { mutableStateOf<PikPakDriveItem?>(null) }
    var renameItem by remember { mutableStateOf<PikPakDriveItem?>(null) }
    var deleteItem by remember { mutableStateOf<PikPakDriveItem?>(null) }

    val allItems = vm.pikpakDirItems.toList()
    val visibleItems = remember(allItems, vm.pikpakSortMode, vm.pikpakNameFilter) {
        val query = vm.pikpakNameFilter.trim()
        val filtered = if (query.isEmpty()) allItems
        else allItems.filter { it.name.contains(query, ignoreCase = true) }
        sortPikPakItems(filtered, vm.pikpakSortMode)
    }
    val hasMore = vm.pikpakNextPageToken.isNotBlank()
    val grid = vm.pikpakGridView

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

    Box(modifier = modifier.fillMaxSize().clipToBounds()) {
        LazyVerticalGrid(
            columns = if (grid) GridCells.Adaptive(minSize = 160.dp) else GridCells.Fixed(1),
            state = gridState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item(key = "header", span = { GridItemSpan(maxLineSpan) }) {
                Column(
                    modifier = Modifier.padding(top = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) { header() }
            }

            // Harus tetap item kedua: posisi bilah navigasi mengikuti TOOLBAR_SLOT_INDEX
            item(key = "toolbar_slot", span = { GridItemSpan(maxLineSpan) }) {
                Spacer(Modifier.height(with(LocalDensity.current) { toolbarHeightPx.toDp() }))
            }

            when {
                vm.isLoadingPikPakDir && allItems.isEmpty() -> item(key = "loading", span = { GridItemSpan(maxLineSpan) }) {
                    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }
                vm.pikpakDirError != null -> item(key = "error", span = { GridItemSpan(maxLineSpan) }) {
                    Column(horizontalAlignment = Alignment.Start) {
                        Text("⚠️ ${vm.pikpakDirError}", fontSize = 12.sp, color = p.accentRed)
                        TextButton(onClick = { vm.loadPikPakDirectory() }) {
                            Text(stringResource(R.string.pikpak_btn_retry))
                        }
                    }
                }
                visibleItems.isEmpty() && !hasMore -> item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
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
                    // Tanpa semua halaman, ketiadaan subtitle belum bisa dipastikan
                    val subtitleState = if (!item.isVideo) null
                    else if (vm.videoHasMatchingSubtitleInDir(item, allItems)) true
                    else if (hasMore) null
                    else false
                    val busy = busyLinkId == item.id || vm.busyPikPakItemId == item.id
                    if (grid) {
                        PikPakGridCard(
                            vm = vm,
                            item = item,
                            subtitleState = subtitleState,
                            busy = busy,
                            onClick = {
                                when {
                                    item.isFolder -> vm.openPikPakSubfolder(item)
                                    item.isVideo -> play(item)
                                    else -> actionItem = item
                                }
                            },
                            onMore = { actionItem = item }
                        )
                    } else {
                        PikPakListRow(
                            vm = vm,
                            item = item,
                            subtitleState = subtitleState,
                            busy = busy,
                            onClick = { if (item.isFolder) vm.openPikPakSubfolder(item) else actionItem = item },
                            onPlay = { play(item) },
                            onMore = { actionItem = item }
                        )
                    }
                }

                if (hasMore) {
                    item(key = "more", span = { GridItemSpan(maxLineSpan) }) {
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

        Box(
            modifier = Modifier
                .offset {
                    val info = gridState.layoutInfo
                    val slot = info.visibleItemsInfo.firstOrNull { it.index == TOOLBAR_SLOT_INDEX }
                    val y = slot?.offset?.y?.coerceAtLeast(0)
                        ?: if (gridState.firstVisibleItemIndex >= TOOLBAR_SLOT_INDEX) 0 else info.viewportSize.height
                    IntOffset(0, y)
                }
                .onSizeChanged { toolbarHeightPx = it.height }
                // Usapan yang dimulai di bilah ini tetap menggulung grid
                .scrollable(gridState, Orientation.Vertical, reverseDirection = true)
                .background(p.background)
                .padding(horizontal = 12.dp)
        ) {
            BrowserToolbar(vm)
        }
    }

    actionItem?.let { item ->
        FileActionSheet(
            item = item,
            isTargetFolder = item.isFolder && vm.pikpakCreds.targetFolderId == item.id,
            onDismiss = { actionItem = null },
            onOpen = { vm.openPikPakSubfolder(item) },
            onPlay = { play(item) },
            onAiHub = {
                if (item.isFolder) vm.openPikPakAiHubFor(item)
                else if (vm.pikpakAiHub.busy) vm.pikpakAiHub.visible = true
                else vm.openPikPakAiHub()
            },
            onCopyStream = { copyStreamLink(item) },
            onCopyDownload = { copyDownloadLink(item) },
            onDownload = { vm.downloadPikPakFile(item) },
            onSearchSubtitle = { vm.searchSubtitleForPikPakVideo(item) },
            onSendGemini = { vm.sendPikPakSubtitleToGemini(item) },
            onPreview = { previewItem = item },
            onFindDuplicates = { vm.findPikPakDuplicatesOf(item) },
            onPin = { vm.setPikPakFolderAsTarget(item) },
            onRename = { renameItem = item },
            onDelete = { deleteItem = item }
        )
    }

    previewItem?.let { item ->
        SubtitlePreviewDialog(vm = vm, item = item, onDismiss = { previewItem = null })
    }

    renameItem?.let { item ->
        RenameDialog(
            item = item,
            onDismiss = { renameItem = null },
            onConfirm = { name ->
                renameItem = null
                vm.renamePikPakItem(item, name)
            }
        )
    }

    deleteItem?.let { item ->
        AlertDialog(
            onDismissRequest = { deleteItem = null },
            containerColor = p.barSurface,
            title = { Text(stringResource(R.string.pikpak_delete_title), color = p.textPrimary) },
            text = { Text(stringResource(R.string.pikpak_delete_message, item.name), color = p.textSecondary) },
            confirmButton = {
                TextButton(onClick = {
                    deleteItem = null
                    vm.trashPikPakItem(item)
                }) { Text(stringResource(R.string.common_delete), color = p.accentRed) }
            },
            dismissButton = {
                TextButton(onClick = { deleteItem = null }) { Text(stringResource(R.string.common_cancel)) }
            }
        )
    }
}

@Composable
private fun RenameDialog(item: PikPakDriveItem, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    val p = AppTheme.palette
    var name by remember(item.id) { mutableStateOf(item.name) }
    val valid = name.isNotBlank() && '/' !in name && name.trim() != item.name
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = p.barSurface,
        title = { Text(stringResource(R.string.pikpak_action_rename), color = p.textPrimary) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                modifier = Modifier.fillMaxWidth(),
                maxLines = 4,
                label = { Text(stringResource(R.string.pikpak_rename_label)) }
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(name) }, enabled = valid) { Text(stringResource(R.string.common_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
        }
    )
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
            IconButton(onClick = { vm.openPikPakAiHub() }, modifier = Modifier.size(40.dp)) {
                Icon(Icons.Default.AutoAwesome, contentDescription = stringResource(R.string.aihub_title), tint = p.accentPurple)
            }
            val isTarget = vm.pikpakCreds.targetFolderId == vm.currentPikPakFolderId
            IconButton(onClick = { vm.setCurrentDirAsPikPakTarget() }, enabled = !isTarget, modifier = Modifier.size(40.dp)) {
                Icon(
                    Icons.Default.PushPin,
                    contentDescription = stringResource(
                        if (isTarget) R.string.pikpak_btn_target_active else R.string.pikpak_btn_set_target
                    ),
                    tint = if (isTarget) p.accentGreen else p.textMuted
                )
            }
            IconButton(onClick = { vm.pikpakGridView = !vm.pikpakGridView }, modifier = Modifier.size(40.dp)) {
                Icon(
                    if (vm.pikpakGridView) Icons.AutoMirrored.Filled.ViewList else Icons.Default.GridView,
                    contentDescription = stringResource(
                        if (vm.pikpakGridView) R.string.pikpak_cd_view_list else R.string.pikpak_cd_view_grid
                    ),
                    tint = p.textPrimary
                )
            }
            Box {
                IconButton(onClick = { sortMenuOpen = true }, modifier = Modifier.size(40.dp)) {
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
            IconButton(onClick = { vm.loadPikPakDirectory() }, modifier = Modifier.size(40.dp)) {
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FileActionSheet(
    item: PikPakDriveItem,
    isTargetFolder: Boolean,
    onDismiss: () -> Unit,
    onOpen: () -> Unit,
    onPlay: () -> Unit,
    onAiHub: () -> Unit,
    onCopyStream: () -> Unit,
    onCopyDownload: () -> Unit,
    onDownload: () -> Unit,
    onSearchSubtitle: () -> Unit,
    onSendGemini: () -> Unit,
    onPreview: () -> Unit,
    onFindDuplicates: () -> Unit,
    onPin: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit
) {
    val p = AppTheme.palette

    @Composable
    fun Action(icon: ImageVector, label: String, tint: Color = p.accentBlue, onClick: () -> Unit) {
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
            Icon(icon, contentDescription = null, tint = tint)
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
                if (item.isFolder) item.modifiedTime else Formatters.formatBytes(item.size),
                fontSize = 11.5.sp,
                color = p.textMuted,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
            )
            if (item.isFolder) {
                Action(Icons.Default.FolderOpen, stringResource(R.string.pikpak_action_open_folder), onClick = onOpen)
            }
            if (item.isVideo) {
                Action(Icons.Default.PlayCircle, stringResource(R.string.pikpak_btn_open_with), onClick = onPlay)
            }
            Action(Icons.Default.AutoAwesome, stringResource(R.string.aihub_title), p.accentPurple, onAiHub)
            if (item.isVideo) {
                Action(Icons.Default.Search, stringResource(R.string.pikpak_action_search_sub), onClick = onSearchSubtitle)
                Action(Icons.Default.FileCopy, stringResource(R.string.aihub_action_find_dup), onClick = onFindDuplicates)
                Action(Icons.Default.Link, stringResource(R.string.pikpak_action_copy_stream), onClick = onCopyStream)
            }
            if (item.isSubtitle) {
                Action(Icons.Default.Translate, stringResource(R.string.pikpak_btn_send_gemini), onClick = onSendGemini)
                Action(Icons.Default.Visibility, stringResource(R.string.common_preview), onClick = onPreview)
            }
            if (!item.isFolder) {
                Action(Icons.Default.ContentCopy, stringResource(R.string.pikpak_action_copy_download), onClick = onCopyDownload)
                Action(Icons.Default.Download, stringResource(R.string.pikpak_action_download), onClick = onDownload)
            }
            if (item.isFolder && !isTargetFolder) {
                Action(Icons.Default.PushPin, stringResource(R.string.pikpak_action_pin), onClick = onPin)
            }
            Action(Icons.Default.Edit, stringResource(R.string.pikpak_action_rename), onClick = onRename)
            Action(Icons.Default.Delete, stringResource(R.string.pikpak_action_delete), p.accentRed, onDelete)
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
