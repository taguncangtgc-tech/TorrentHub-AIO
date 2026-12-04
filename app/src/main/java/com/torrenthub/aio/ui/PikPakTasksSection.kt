package com.torrenthub.aio.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.torrenthub.aio.R
import com.torrenthub.aio.model.PikPakTaskInfo
import com.torrenthub.aio.util.Formatters
import kotlinx.coroutines.delay

private const val TASK_POLL_INTERVAL_MS = 5_000L

private val PikPakTaskInfo.isActive: Boolean
    get() = phase == "RUNNING" || phase == "PENDING"

/** Sub-tab Tugas Cloud: kirim magnet ke offline download PikPak dan pantau statusnya. */
@Composable
fun PikPakTasksSection(vm: AppViewModel, isScreenActive: Boolean) {
    val lifecycleOwner = LocalLifecycleOwner.current

    // Pantau otomatis hanya selama layar terlihat dan masih ada tugas berjalan
    LaunchedEffect(isScreenActive, lifecycleOwner) {
        if (!isScreenActive) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            vm.refreshPikPakTasks(silent = true)
            while (true) {
                delay(TASK_POLL_INTERVAL_MS)
                if (vm.pikpakTasks.any { it.isActive }) vm.refreshPikPakTasks(silent = true)
            }
        }
    }

    MagnetInputCard(vm)
    TaskListCard(vm)
}

@Composable
private fun MagnetInputCard(vm: AppViewModel) {
    val p = AppTheme.palette
    var input by rememberSaveable { mutableStateOf("") }
    val links = remember(input) { Formatters.extractDownloadLinks(input) }

    Surface(color = p.cardSurface, shape = RoundedCornerShape(12.dp), border = p.cardBorder) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.pikpak_magnet_title), fontWeight = FontWeight.Bold, fontSize = 14.sp, color = p.textPrimary)
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                modifier = Modifier.fillMaxWidth(),
                minLines = 2,
                maxLines = 5,
                placeholder = { Text(stringResource(R.string.pikpak_magnet_hint), fontSize = 12.sp) },
                textStyle = LocalTextStyle.current.copy(fontSize = 12.sp)
            )
            Text(
                stringResource(R.string.pikpak_magnet_target, vm.pikpakCreds.targetFolderName),
                fontSize = 11.sp,
                color = p.textMuted
            )
            Button(
                onClick = { vm.sendMagnetsToPikPak(links) { input = "" } },
                enabled = links.isNotEmpty(),
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF059669), contentColor = Color.White)
            ) {
                Text(stringResource(R.string.pikpak_magnet_send, links.size), fontWeight = FontWeight.Bold, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun TaskListCard(vm: AppViewModel) {
    val p = AppTheme.palette
    Surface(color = p.cardSurface, shape = RoundedCornerShape(12.dp), border = p.cardBorder) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(stringResource(R.string.pikpak_tasks_title), fontWeight = FontWeight.Bold, fontSize = 14.sp, color = p.textPrimary)
                IconButton(onClick = { vm.refreshPikPakTasks() }) {
                    if (vm.isLoadingPikPakTasks) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.cd_refresh), tint = p.textPrimary)
                    }
                }
            }

            vm.pikpakTasksError?.let {
                Text(stringResource(R.string.pikpak_tasks_error, it), fontSize = 12.sp, color = p.accentRed)
            }

            if (vm.pikpakTasks.isEmpty()) {
                Text(stringResource(R.string.pikpak_tasks_empty), fontSize = 12.sp, color = p.textMuted)
            } else {
                vm.pikpakTasks.forEach { task -> TaskRow(vm, task) }
            }
        }
    }
}

@Composable
private fun TaskRow(vm: AppViewModel, task: PikPakTaskInfo) {
    val p = AppTheme.palette
    val statusColor = when (task.phase) {
        "COMPLETE" -> p.accentGreen
        "ERROR" -> p.accentRed
        else -> p.accentBlue
    }
    val statusLabel = when (task.phase) {
        "COMPLETE" -> stringResource(R.string.pikpak_phase_complete)
        "ERROR" -> stringResource(R.string.pikpak_phase_error)
        "PENDING" -> stringResource(R.string.pikpak_phase_pending)
        "RUNNING" -> stringResource(R.string.pikpak_phase_running)
        else -> task.phase
    }
    Surface(
        color = p.subCardSurface,
        shape = RoundedCornerShape(8.dp),
        border = if (p.isLight || p.isAmoled) BorderStroke(1.dp, p.borderColor) else null
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                task.name,
                fontWeight = FontWeight.SemiBold,
                fontSize = 12.5.sp,
                color = p.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("$statusLabel · ${task.progress}%", fontSize = 11.sp, color = statusColor, fontWeight = FontWeight.Bold)
                Text(Formatters.formatBytes(task.fileSize), fontSize = 11.sp, color = p.textMuted)
            }
            LinearProgressIndicator(
                progress = { (task.progress / 100f).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(4.dp),
                color = statusColor,
                trackColor = p.chipBg
            )
            if (task.phase == "ERROR" && task.message.isNotBlank()) {
                Text(task.message, fontSize = 11.sp, color = p.accentRed)
            }
            if (task.phase == "COMPLETE" && task.fileId.isNotBlank()) {
                TextButton(
                    onClick = { vm.openPikPakTaskResult(task) },
                    enabled = vm.busyPikPakTaskId == null,
                    modifier = Modifier.align(Alignment.End)
                ) {
                    if (vm.busyPikPakTaskId == task.id) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Text(stringResource(R.string.pikpak_task_open), fontSize = 12.sp, color = p.accentBlue, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
