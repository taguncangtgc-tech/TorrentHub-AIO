package com.torrenthub.aio.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.automirrored.filled.MergeType
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.torrenthub.aio.R
import com.torrenthub.aio.util.Formatters

@Composable
fun PikPakOrganizePane(vm: AppViewModel, hub: PikPakAiHub) {
    val p = AppTheme.palette
    val state = hub.organize
    val groups = state.groups.toList()
    val idle = !hub.busy
    val sameFolder = state.originId == hub.folderId
    /** (uid grup asal, id file) yang akan dipindah ke grup baru. */
    var newGroupFor by remember { mutableStateOf<Pair<Int, String>?>(null) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        item(key = "ai") { HubAiSettings(hub) }
        item(key = "options") {
            HubCard {
                HubDropdown(
                    stringResource(R.string.aihub_org_mode),
                    state.modes.mapIndexed { i, mode -> i to stringResource(mode.first) },
                    state.modeIndex, idle
                ) { state.modeIndex = it }
                OutlinedTextField(
                    value = state.notes,
                    onValueChange = { state.notes = it },
                    enabled = idle,
                    label = { Text(stringResource(R.string.aihub_notes), fontSize = 11.sp) },
                    textStyle = LocalTextStyle.current.copy(fontSize = 12.5.sp),
                    modifier = Modifier.fillMaxWidth()
                )
                HubButtonRow {
                    HubButton(stringResource(R.string.aihub_org_btn_analyze), idle && hub.hasApiKey) { state.analyze() }
                    HubButton(
                        stringResource(R.string.aihub_org_btn_apply, state.selectedCount),
                        idle && sameFolder && state.selectedCount > 0
                    ) { state.requestApply() }
                }
                if (groups.isNotEmpty() && !sameFolder) {
                    Text(stringResource(R.string.aihub_origin_other, state.originName), fontSize = 12.sp, color = p.accentAmber)
                }
            }
        }
        groups.forEach { group ->
            item(key = "group_${group.uid}") {
                val pending = group.files.filter { !it.done }
                HubCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = pending.isNotEmpty() && pending.all { it.checked },
                            onCheckedChange = { state.toggleGroup(group.uid) },
                            enabled = idle && pending.isNotEmpty()
                        )
                        OutlinedTextField(
                            value = group.name,
                            onValueChange = { state.renameGroup(group.uid, it) },
                            enabled = idle && pending.isNotEmpty(),
                            singleLine = true,
                            label = { Text(stringResource(R.string.aihub_org_folder_name, group.files.size), fontSize = 11.sp) },
                            textStyle = LocalTextStyle.current.copy(fontSize = 13.sp, fontWeight = FontWeight.Bold),
                            modifier = Modifier.weight(1f)
                        )
                        var mergeOpen by remember { mutableStateOf(false) }
                        Box {
                            IconButton(onClick = { mergeOpen = true }, enabled = idle && groups.size > 1) {
                                Icon(Icons.AutoMirrored.Filled.MergeType, contentDescription = stringResource(R.string.aihub_org_merge), tint = p.accentBlue)
                            }
                            DropdownMenu(expanded = mergeOpen, onDismissRequest = { mergeOpen = false }) {
                                groups.filter { it.uid != group.uid }.forEach { other ->
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.aihub_org_merge_into, other.name), fontSize = 13.sp) },
                                        onClick = {
                                            mergeOpen = false
                                            state.mergeGroups(group.uid, other.uid)
                                        }
                                    )
                                }
                            }
                        }
                    }
                    if (group.reason.isNotBlank()) Text(group.reason, fontSize = 11.sp, color = p.textMuted)
                    if (group.error.isNotBlank()) Text("⚠️ ${group.error}", fontSize = 11.sp, color = p.accentRed)
                }
            }
            items(group.files, key = { "file_${group.uid}_${it.item.id}" }) { file ->
                var moveOpen by remember { mutableStateOf(false) }
                Row(modifier = Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = file.checked,
                        onCheckedChange = { state.toggleFile(group.uid, file.item.id) },
                        enabled = idle && !file.done
                    )
                    HubThumb(vm, file.item)
                    Spacer(Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(file.item.name, fontSize = 12.sp, color = p.textPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            if (file.done) stringResource(R.string.aihub_status_done) else Formatters.formatBytes(file.item.size),
                            fontSize = 10.5.sp, color = if (file.done) p.accentGreen else p.textMuted
                        )
                    }
                    Box {
                        IconButton(onClick = { moveOpen = true }, enabled = idle && !file.done) {
                            Icon(Icons.AutoMirrored.Filled.DriveFileMove, contentDescription = stringResource(R.string.aihub_org_move_file), tint = p.textMuted)
                        }
                        DropdownMenu(expanded = moveOpen, onDismissRequest = { moveOpen = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.aihub_org_new_group), fontSize = 13.sp, fontWeight = FontWeight.Bold) },
                                onClick = {
                                    moveOpen = false
                                    newGroupFor = group.uid to file.item.id
                                }
                            )
                            groups.filter { it.uid != group.uid }.forEach { other ->
                                DropdownMenuItem(
                                    text = { Text(other.name, fontSize = 13.sp) },
                                    onClick = {
                                        moveOpen = false
                                        state.moveFile(group.uid, file.item.id, other.uid)
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    newGroupFor?.let { (uid, fileId) ->
        var name by remember(uid, fileId) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { newGroupFor = null },
            title = { Text(stringResource(R.string.aihub_org_new_group)) },
            text = { OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true) },
            confirmButton = {
                TextButton(
                    enabled = name.isNotBlank(),
                    onClick = {
                        state.moveFileToNewGroup(uid, fileId, name)
                        newGroupFor = null
                    }
                ) { Text(stringResource(R.string.aihub_confirm_yes)) }
            },
            dismissButton = { TextButton(onClick = { newGroupFor = null }) { Text(stringResource(R.string.aihub_confirm_no)) } }
        )
    }
}
