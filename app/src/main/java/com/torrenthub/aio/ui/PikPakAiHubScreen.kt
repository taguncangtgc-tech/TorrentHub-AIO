package com.torrenthub.aio.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.torrenthub.aio.R
import com.torrenthub.aio.data.AiChatClient
import com.torrenthub.aio.model.PikPakDriveItem

/** Overlay layar penuh AI Hub untuk folder PikPak yang sedang dibuka. */
@Composable
fun PikPakAiHubScreen(vm: AppViewModel, hub: PikPakAiHub) {
    val p = AppTheme.palette
    BackHandler(enabled = vm.playerSession == null) { hub.visible = false }

    Surface(color = p.background, modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
            Row(
                modifier = Modifier.fillMaxWidth().background(p.barSurface).padding(start = 14.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(vertical = 8.dp)) {
                    Text(stringResource(R.string.aihub_title), fontWeight = FontWeight.ExtraBold, color = p.textPrimary)
                    Text(
                        stringResource(R.string.aihub_folder, hub.folderName),
                        fontSize = 11.sp, color = p.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = { hub.visible = false }) {
                    Icon(Icons.Default.Close, contentDescription = stringResource(R.string.cd_close), tint = p.textPrimary)
                }
            }
            TabRow(selectedTabIndex = hub.tab, containerColor = p.barSurface) {
                listOf(R.string.aihub_tab_renamer, R.string.aihub_tab_organize, R.string.aihub_tab_duplicate)
                    .forEachIndexed { i, label ->
                        Tab(
                            selected = hub.tab == i,
                            onClick = { hub.tab = i },
                            text = { Text(stringResource(label), fontSize = 12.sp, maxLines = 1) }
                        )
                    }
            }
            if (hub.busy || hub.status.isNotBlank()) HubStatusBar(hub)
            Box(modifier = Modifier.weight(1f)) {
                when (hub.tab) {
                    0 -> PikPakRenamerPane(vm, hub)
                    1 -> PikPakOrganizePane(vm, hub)
                    else -> PikPakDuplicatePane(vm, hub)
                }
            }
        }
    }

    hub.confirm?.let { request ->
        AlertDialog(
            onDismissRequest = { hub.confirm = null },
            title = { Text(stringResource(R.string.aihub_confirm_title)) },
            text = { Text(request.message, fontSize = 13.5.sp) },
            confirmButton = {
                TextButton(onClick = {
                    hub.confirm = null
                    request.onYes()
                }) { Text(stringResource(R.string.aihub_confirm_yes)) }
            },
            dismissButton = {
                TextButton(onClick = { hub.confirm = null }) { Text(stringResource(R.string.aihub_confirm_no)) }
            }
        )
    }
}

@Composable
private fun HubStatusBar(hub: PikPakAiHub) {
    val p = AppTheme.palette
    Column(modifier = Modifier.fillMaxWidth().background(p.consoleSurface)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(hub.status, fontSize = 11.5.sp, color = p.textPrimary, maxLines = 4, modifier = Modifier.weight(1f))
            if (hub.busy) {
                TextButton(onClick = { hub.cancel() }, enabled = !hub.cancelRequested) {
                    Text(stringResource(R.string.aihub_btn_stop), color = p.accentRed, fontSize = 12.sp)
                }
            }
        }
        if (hub.busy) {
            val progress = hub.progress
            if (progress == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            else LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
        }
    }
}

/* ---------------- komponen bersama pane ---------------- */

@Composable
fun HubCard(content: @Composable ColumnScope.() -> Unit) {
    val p = AppTheme.palette
    Surface(color = p.cardSurface, shape = RoundedCornerShape(10.dp), border = p.cardBorder, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp), content = content)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HubButtonRow(content: @Composable () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) { content() }
}

@Composable
fun HubButton(label: String, enabled: Boolean = true, primary: Boolean = true, onClick: () -> Unit) {
    if (primary) {
        Button(onClick = onClick, enabled = enabled, contentPadding = PaddingValues(horizontal = 12.dp)) {
            Text(label, fontSize = 12.sp)
        }
    } else {
        OutlinedButton(onClick = onClick, enabled = enabled, contentPadding = PaddingValues(horizontal = 12.dp)) {
            Text(label, fontSize = 12.sp)
        }
    }
}

@Composable
fun HubCheck(label: String, checked: Boolean, enabled: Boolean = true, onToggle: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onToggle).padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
        Spacer(Modifier.width(8.dp))
        Text(label, fontSize = 12.5.sp, color = AppTheme.palette.textPrimary)
    }
}

@Composable
fun <T> HubDropdown(label: String, options: List<Pair<T, String>>, selected: T, enabled: Boolean = true, onSelect: (T) -> Unit) {
    val p = AppTheme.palette
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
            Text(
                "$label: ${options.firstOrNull { it.first == selected }?.second ?: "—"}",
                fontSize = 12.sp, color = p.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Icon(Icons.Default.ArrowDropDown, contentDescription = null)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { (value, text) ->
                DropdownMenuItem(
                    text = { Text(text, fontSize = 13.sp) },
                    onClick = {
                        open = false
                        onSelect(value)
                    }
                )
            }
        }
    }
}

@Composable
private fun ModelField(hub: PikPakAiHub, label: String, value: String, placeholder: String, onChange: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedTextField(
            value = value,
            onValueChange = onChange,
            enabled = !hub.busy,
            singleLine = true,
            label = { Text(label, fontSize = 11.sp) },
            placeholder = { Text(placeholder, fontSize = 12.sp) },
            textStyle = LocalTextStyle.current.copy(fontSize = 12.5.sp),
            trailingIcon = {
                IconButton(onClick = { open = true }, enabled = !hub.busy && hub.availableModels.isNotEmpty()) {
                    Icon(Icons.Default.ArrowDropDown, contentDescription = null)
                }
            },
            modifier = Modifier.fillMaxWidth()
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            hub.availableModels.forEach { name ->
                DropdownMenuItem(
                    text = { Text(name, fontSize = 12.5.sp) },
                    onClick = {
                        open = false
                        onChange(name)
                    }
                )
            }
        }
    }
}

@Composable
fun HubAiSettings(hub: PikPakAiHub, showFallback: Boolean = false) {
    val p = AppTheme.palette
    HubCard {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(AiChatClient.Provider.GEMINI to "Gemini / OpenRouter", AiChatClient.Provider.OPENAI to "OpenAI-compatible")
                .forEach { (provider, label) ->
                    FilterChip(
                        selected = hub.provider == provider,
                        enabled = !hub.busy,
                        onClick = { hub.selectProvider(provider) },
                        label = { Text(label, fontSize = 11.5.sp) }
                    )
                }
        }
        ModelField(hub, stringResource(R.string.aihub_model), hub.model, hub.defaultModel, hub::updateModel)
        if (showFallback) {
            ModelField(
                hub, stringResource(R.string.aihub_model_fallback), hub.fallbackModel,
                stringResource(R.string.aihub_model_none), hub::updateFallbackModel
            )
        }
        HubDropdown(
            stringResource(R.string.aihub_target_lang),
            listOf(
                TARGET_LANGUAGE_AUTO to stringResource(R.string.aihub_target_lang_auto),
                "en" to stringResource(R.string.lang_en),
                "id" to stringResource(R.string.lang_id)
            ),
            hub.targetLanguage, !hub.busy, hub::selectTargetLanguage
        )
        TextButton(onClick = { hub.loadModels() }, enabled = !hub.busy && hub.hasApiKey) {
            Text(stringResource(R.string.aihub_btn_load_models), fontSize = 12.sp)
        }
        if (!hub.hasApiKey) Text(stringResource(R.string.aihub_err_no_key), fontSize = 11.5.sp, color = p.accentAmber)
    }
}

@Composable
fun HubThumb(vm: AppViewModel, item: PikPakDriveItem) {
    val p = AppTheme.palette
    Box(
        modifier = Modifier
            .size(width = 64.dp, height = 44.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(p.chipBg)
            .clickable(enabled = item.isVideo) { vm.openPlayer(item) },
        contentAlignment = Alignment.Center
    ) {
        Icon(Icons.Default.Movie, contentDescription = null, tint = p.textMuted)
        if (item.thumbnailUrl.isNotBlank()) {
            AsyncImage(model = item.thumbnailUrl, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
        }
        if (item.isVideo) {
            Icon(Icons.Default.PlayCircle, contentDescription = stringResource(R.string.pikpak_btn_open_with), tint = p.accentGreen)
        }
    }
}
