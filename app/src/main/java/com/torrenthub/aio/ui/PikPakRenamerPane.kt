package com.torrenthub.aio.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.torrenthub.aio.R
import com.torrenthub.aio.util.SmartRenamer

@Composable
fun PikPakRenamerPane(vm: AppViewModel, hub: PikPakAiHub) {
    val p = AppTheme.palette
    val state = hub.renamer
    val rows = state.rows.toList()
    val idle = !hub.busy
    val sameFolder = state.originId == hub.folderId

    val presets = listOf(
        SmartRenamer.SERIES_PRESET to stringResource(R.string.aihub_preset_series),
        "[KODE] Judul Bersih" to stringResource(R.string.aihub_preset_bracket),
        "KODE - Judul Bersih" to stringResource(R.string.aihub_preset_dash),
        "KODE saja huruf besar (misal SSIS-001.mp4)" to stringResource(R.string.aihub_preset_code),
        "Hapus tag situs spam, domain iklan & karakter acak saja" to stringResource(R.string.aihub_preset_clean),
        "Kustom sesuai instruksi tambahan" to stringResource(R.string.aihub_preset_custom)
    )

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item(key = "ai") { HubAiSettings(hub, showFallback = true) }
        item(key = "options") {
            HubCard {
                HubDropdown(stringResource(R.string.aihub_preset), presets, state.preset, idle, state::selectPreset)
                OutlinedTextField(
                    value = state.notes,
                    onValueChange = { state.notes = it },
                    enabled = idle,
                    label = { Text(stringResource(R.string.aihub_notes), fontSize = 11.sp) },
                    textStyle = LocalTextStyle.current.copy(fontSize = 12.5.sp),
                    modifier = Modifier.fillMaxWidth()
                )
                HubCheck(stringResource(R.string.aihub_ren_skip_clean), state.skipClean, idle) { state.skipClean = !state.skipClean }
                HubButtonRow {
                    HubButton(stringResource(R.string.aihub_ren_btn_scan), idle, primary = false) { state.scan() }
                    HubButton(stringResource(R.string.aihub_ren_btn_analyze), idle && hub.hasApiKey) { state.analyze(false) }
                    HubButton(
                        stringResource(R.string.aihub_ren_btn_retry, state.retryCount),
                        idle && hub.hasApiKey && state.retryCount > 0, primary = false
                    ) { state.analyze(true) }
                    HubButton(
                        stringResource(R.string.aihub_ren_btn_apply, state.applicableCount),
                        idle && sameFolder && state.applicableCount > 0
                    ) { state.requestApply() }
                    HubButton(
                        stringResource(R.string.aihub_ren_btn_undo, state.undoStack.lastOrNull()?.size ?: 0),
                        idle && state.undoStack.isNotEmpty(), primary = false
                    ) { state.requestUndo() }
                }
            }
        }
        if (rows.isNotEmpty()) {
            item(key = "select") {
                Column {
                    if (!sameFolder) {
                        Text(stringResource(R.string.aihub_origin_other, state.originName), fontSize = 12.sp, color = p.accentAmber)
                    }
                    HubButtonRow {
                        TextButton(onClick = { state.setAll(true) }, enabled = idle) { Text(stringResource(R.string.aihub_select_all), fontSize = 12.sp) }
                        TextButton(onClick = { state.setAll(false) }, enabled = idle) { Text(stringResource(R.string.aihub_select_none), fontSize = 12.sp) }
                    }
                    if (rows.any { it.fullId.isNotBlank() }) {
                        HubCheck(stringResource(R.string.aihub_ren_show_translation), state.showFullId) { state.showFullId = !state.showFullId }
                    }
                }
            }
        }
        items(rows, key = { it.id }) { row ->
            val done = row.status == SmartRenamer.RowStatus.DONE
            HubCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = row.checked, onCheckedChange = { state.toggle(row.id) }, enabled = idle && !done && row.changed)
                    if (!row.isSubtitle) {
                        HubThumb(vm, row.item)
                        Spacer(Modifier.width(8.dp))
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        val tags = buildList {
                            if (row.isSubtitle) add(stringResource(R.string.aihub_tag_sub))
                            if (!row.isSubtitle && row.seriesSize >= 2) add(stringResource(R.string.aihub_tag_series, row.seriesSize))
                        }
                        if (tags.isNotEmpty()) Text(tags.joinToString(" · "), fontSize = 10.5.sp, fontWeight = FontWeight.Bold, color = p.accentPurple)
                        Text(
                            if (state.showFullId && row.fullId.isNotBlank()) "🌐 ${row.fullId}" else row.rawName,
                            fontSize = 12.sp, color = p.textSecondary
                        )
                    }
                }
                OutlinedTextField(
                    value = row.newName,
                    onValueChange = { state.editName(row.id, it) },
                    enabled = idle && !done,
                    label = { Text(stringResource(R.string.aihub_ren_new_name), fontSize = 11.sp) },
                    textStyle = LocalTextStyle.current.copy(fontSize = 12.5.sp),
                    modifier = Modifier.fillMaxWidth()
                )
                when (row.status) {
                    SmartRenamer.RowStatus.DONE -> Text(stringResource(R.string.aihub_status_done), fontSize = 11.sp, color = p.accentGreen)
                    SmartRenamer.RowStatus.REVERTED -> Text(stringResource(R.string.aihub_status_reverted), fontSize = 11.sp, color = p.accentAmber)
                    SmartRenamer.RowStatus.ERROR -> Text("⚠️ ${row.error}", fontSize = 11.sp, color = p.accentRed)
                    SmartRenamer.RowStatus.PENDING -> {}
                }
            }
        }
    }
}
