package com.torrenthub.aio.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.torrenthub.aio.R
import com.torrenthub.aio.model.PikPakDriveItem
import com.torrenthub.aio.util.Formatters

private val THRESHOLDS = listOf(95, 92, 88, 84).map { it to "$it%" }

@Composable
fun PikPakDuplicatePane(vm: AppViewModel, hub: PikPakAiHub) {
    val state = hub.duplicates
    val groups = state.groups.toList()
    val rows = state.rows.toList()
    val idle = !hub.busy

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item(key = "modes") {
            HubButtonRow {
                listOf(R.string.aihub_dup_mode_visual, R.string.aihub_dup_mode_compare, R.string.aihub_dup_mode_ai)
                    .forEachIndexed { i, label ->
                        FilterChip(
                            selected = state.mode == i,
                            onClick = { state.mode = i },
                            label = { Text(stringResource(label), fontSize = 11.5.sp) }
                        )
                    }
            }
        }
        when (state.mode) {
            0 -> {
                item(key = "visual") { VisualOptions(hub, idle) }
                groupResults(vm, state, groups, idle)
            }
            1 -> {
                item(key = "compare") { CompareOptions(hub, idle) }
                compareResults(vm, state, rows, idle)
            }
            else -> {
                item(key = "ai") { HubAiSettings(hub) }
                item(key = "aiScan") {
                    HubCard {
                        HubCheck(stringResource(R.string.aihub_dup_video_only), state.videoOnly, idle) { state.videoOnly = !state.videoOnly }
                        HubButton(stringResource(R.string.aihub_dup_btn_ai), idle && hub.hasApiKey) { state.scanAi() }
                    }
                }
                groupResults(vm, state, groups, idle)
            }
        }
    }
}

@Composable
private fun VisualOptions(hub: PikPakAiHub, idle: Boolean) {
    val p = AppTheme.palette
    val state = hub.duplicates
    HubCard {
        val focus = state.focusVideo
        if (focus != null) {
            Text(stringResource(R.string.aihub_dup_focus, focus.name), fontSize = 12.sp, color = p.accentPurple)
            TextButton(onClick = { state.focusVideo = null }, enabled = idle) {
                Text(stringResource(R.string.aihub_dup_focus_clear), fontSize = 12.sp)
            }
        } else {
            HubDropdown(
                stringResource(R.string.aihub_dup_scope),
                listOf("" to stringResource(R.string.aihub_dup_scope_current)) + state.subfolders.map { it.id to it.name },
                state.scopeFolderId, idle
            ) { state.scopeFolderId = it }
            TextButton(onClick = { state.loadSubfolders(true) }, enabled = idle) {
                Text(stringResource(R.string.aihub_dup_load_subfolders), fontSize = 12.sp)
            }
        }
        HubCheck(stringResource(R.string.aihub_dup_recursive), state.recursive, idle) { state.recursive = !state.recursive }
        HubCheck(stringResource(R.string.aihub_dup_match_duration), state.matchDuration, idle) { state.matchDuration = !state.matchDuration }
        HubDropdown(stringResource(R.string.aihub_dup_threshold), THRESHOLDS, state.threshold, idle) { state.threshold = it }
        HubButtonRow {
            HubButton(stringResource(R.string.aihub_dup_btn_visual), idle) { state.scanVisual() }
            HubButton(stringResource(R.string.aihub_dup_btn_clear_cache), idle, primary = false) { state.clearCache() }
        }
    }
}

@Composable
private fun FileLine(vm: AppViewModel, item: PikPakDriveItem, checked: Boolean, enabled: Boolean, onToggle: () -> Unit, details: @Composable ColumnScope.() -> Unit) {
    val p = AppTheme.palette
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = checked, onCheckedChange = { onToggle() }, enabled = enabled)
        HubThumb(vm, item)
        Spacer(Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(item.name, fontSize = 12.sp, color = p.textPrimary, maxLines = 3, overflow = TextOverflow.Ellipsis)
            val meta = buildList {
                add(Formatters.formatBytes(item.size))
                if (item.durationSec > 0) add("%d:%02d".format(item.durationSec / 60, item.durationSec % 60))
            }.joinToString(" · ")
            Text(meta, fontSize = 10.5.sp, color = p.textMuted)
            details()
        }
    }
}

private fun LazyListScope.groupResults(
    vm: AppViewModel,
    state: PikPakDuplicateState,
    groups: List<PikPakDuplicateState.Group>,
    idle: Boolean
) {
    if (state.summary.isBlank()) return
    item(key = "groupActions") {
        val p = AppTheme.palette
        HubCard {
            Text(state.summary, fontSize = 11.5.sp, color = p.textMuted)
            if (groups.isNotEmpty()) {
                HubButtonRow {
                    TextButton(onClick = { state.selectAllButRecommended() }, enabled = idle) { Text(stringResource(R.string.aihub_dup_sel_recommended), fontSize = 12.sp) }
                    TextButton(onClick = { state.selectAllButLargest() }, enabled = idle) { Text(stringResource(R.string.aihub_dup_sel_largest), fontSize = 12.sp) }
                    TextButton(onClick = { state.clearSelection() }, enabled = idle) { Text(stringResource(R.string.aihub_select_none), fontSize = 12.sp) }
                }
                HubButtonRow {
                    HubButton(stringResource(R.string.aihub_dup_btn_move, state.selectedCount), idle && state.selectedCount > 0, primary = false) { state.requestRemove(false) }
                    HubButton(stringResource(R.string.aihub_dup_btn_trash, state.selectedCount), idle && state.selectedCount > 0) { state.requestRemove(true) }
                }
            }
        }
    }
    groups.forEach { group ->
        item(key = "dup_${group.uid}") {
            val p = AppTheme.palette
            Column(modifier = Modifier.padding(top = 6.dp)) {
                Text(group.title, fontWeight = FontWeight.ExtraBold, fontSize = 13.sp, color = p.textPrimary)
                Text(group.reason, fontSize = 11.sp, color = p.textMuted)
                Text(stringResource(R.string.aihub_dup_savable, Formatters.formatBytes(group.savableBytes)), fontSize = 11.sp, color = p.accentGreen)
            }
        }
        items(group.files, key = { "dupfile_${group.uid}_${it.item.id}" }) { file ->
            val p = AppTheme.palette
            HubCard {
                FileLine(vm, file.item, file.checked, idle && !file.done, { state.toggle(file.item.id) }) {
                    Text(file.folderPath, fontSize = 10.5.sp, color = p.textMuted)
                    val tags = buildList {
                        if (file.isReference) add(stringResource(R.string.aihub_dup_tag_reference))
                        if (file.item.id == group.keepId) add(stringResource(R.string.aihub_dup_tag_keep))
                        file.score?.let { add(stringResource(R.string.aihub_dup_tag_similar, it.combinedPct)) }
                    }
                    if (tags.isNotEmpty()) Text(tags.joinToString(" · "), fontSize = 10.5.sp, fontWeight = FontWeight.Bold, color = p.accentPurple)
                    if (file.done) Text(stringResource(R.string.aihub_status_done), fontSize = 11.sp, color = p.accentGreen)
                    if (file.error.isNotBlank()) Text("⚠️ ${file.error}", fontSize = 11.sp, color = p.accentRed)
                }
            }
        }
    }
}

@Composable
private fun CompareOptions(hub: PikPakAiHub, idle: Boolean) {
    val p = AppTheme.palette
    val state = hub.duplicates
    HubCard {
        Text(stringResource(R.string.aihub_cmp_intro), fontSize = 11.5.sp, color = p.textMuted)
        HubButton(stringResource(R.string.aihub_dup_load_subfolders), idle, primary = false) { state.loadSubfolders(true) }
        if (state.subfolders.isNotEmpty()) {
            HubDropdown(
                stringResource(R.string.aihub_cmp_target),
                state.subfolders.map { it.id to it.name },
                state.targetId, idle
            ) { state.selectTarget(it) }
            Text(stringResource(R.string.aihub_cmp_sources), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = p.textPrimary)
            state.subfolders.filter { it.id != state.targetId }.forEach { folder ->
                HubCheck(folder.name, folder.id in state.sourceIds, idle) { state.toggleSource(folder.id) }
            }
            HorizontalDivider(color = p.borderColor)
            HubCheck(stringResource(R.string.aihub_cmp_target_recursive), state.targetRecursive, idle) { state.targetRecursive = !state.targetRecursive }
            HubCheck(stringResource(R.string.aihub_cmp_source_recursive), state.sourceRecursive, idle) { state.sourceRecursive = !state.sourceRecursive }
            HubCheck(stringResource(R.string.aihub_dup_match_duration), state.compareMatchDuration, idle) { state.compareMatchDuration = !state.compareMatchDuration }
            HubDropdown(stringResource(R.string.aihub_dup_threshold), THRESHOLDS, state.compareThreshold, idle) { state.compareThreshold = it }
            HubButtonRow {
                HubButton(stringResource(R.string.aihub_cmp_btn_scan), idle && state.targetId.isNotBlank() && state.sourceIds.isNotEmpty()) { state.scanCompare() }
                HubButton(stringResource(R.string.aihub_dup_btn_clear_cache), idle, primary = false) { state.clearCache() }
            }
        }
    }
}

private fun LazyListScope.compareResults(
    vm: AppViewModel,
    state: PikPakDuplicateState,
    rows: List<PikPakDuplicateState.CompareRow>,
    idle: Boolean
) {
    if (rows.isEmpty()) return
    item(key = "compareActions") {
        val p = AppTheme.palette
        val movable = state.movableRows.size
        val clean = state.cleanRows.size
        HubCard {
            Text(stringResource(R.string.aihub_cmp_result_for, state.scannedTargetName), fontSize = 12.5.sp, fontWeight = FontWeight.Bold, color = p.textPrimary)
            Text(state.compareSummary, fontSize = 11.5.sp, color = p.textMuted)
            OutlinedTextField(
                value = state.destName,
                onValueChange = { state.destName = it },
                enabled = idle,
                singleLine = true,
                label = { Text(stringResource(R.string.aihub_cmp_dest), fontSize = 11.sp) },
                textStyle = LocalTextStyle.current.copy(fontSize = 12.5.sp),
                modifier = Modifier.fillMaxWidth()
            )
            HubButton(stringResource(R.string.aihub_cmp_btn_move_new, movable), idle && movable > 0 && state.destName.isNotBlank()) { state.requestMoveNew() }
            HubCheck(stringResource(R.string.aihub_cmp_include_source_dup), state.includeSourceDups, idle) { state.includeSourceDups = !state.includeSourceDups }
            Text(stringResource(R.string.aihub_cmp_clean_label, clean), fontSize = 11.5.sp, color = p.textSecondary)
            HubButtonRow {
                HubButton(stringResource(R.string.aihub_dup_btn_move, clean), idle && clean > 0, primary = false) { state.requestClean(false) }
                HubButton(stringResource(R.string.aihub_dup_btn_trash, clean), idle && clean > 0, primary = false) { state.requestClean(true) }
            }
        }
    }
    items(rows, key = { "cmp_${it.item.id}" }) { row ->
        val p = AppTheme.palette
        HubCard {
            FileLine(vm, row.item, row.checked, idle && !row.done, { state.toggleRow(row.item.id) }) {
                Text(row.folderPath, fontSize = 10.5.sp, color = p.textMuted)
                val (label, color) = when (row.status) {
                    CompareStatus.NEW -> R.string.aihub_cmp_status_new to p.accentGreen
                    CompareStatus.NEAR -> R.string.aihub_cmp_status_near to p.accentAmber
                    CompareStatus.EXISTS -> R.string.aihub_cmp_status_exists to p.accentRed
                    CompareStatus.SOURCE_DUP -> R.string.aihub_cmp_status_source_dup to p.accentPurple
                    CompareStatus.NO_THUMB -> R.string.aihub_cmp_status_no_thumb to p.textMuted
                }
                val score = row.score?.let { " · ${it.combinedPct}%" }.orEmpty()
                Text(stringResource(label) + score, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = color)
                if (row.matchName.isNotBlank()) Text("↔ ${row.matchName}", fontSize = 10.5.sp, color = p.textSecondary)
                if (row.durationMismatch) Text(stringResource(R.string.aihub_cmp_duration_differs), fontSize = 10.5.sp, color = p.accentAmber)
                if (row.done) Text("✓ ${row.doneNote}", fontSize = 11.sp, color = p.accentGreen)
                if (row.error.isNotBlank()) Text("⚠️ ${row.error}", fontSize = 11.sp, color = p.accentRed)
            }
        }
    }
}
