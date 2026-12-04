@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.torrenthub.aio.ui

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Tracks
import com.torrenthub.aio.R
import com.torrenthub.aio.model.SubtitleProvider
import com.torrenthub.aio.model.TranslationProvider
import com.torrenthub.aio.util.ExternalPlayerHelper
import com.torrenthub.aio.util.Formatters
import com.torrenthub.aio.util.SubtitleCharset
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f, 3f)
private val SUBTITLE_COLORS = listOf(0xFFFFFFFF, 0xFFFFEB3B, 0xFF4DD0E1, 0xFF81C784, 0xFFFF8A80)
private const val MAX_LOCAL_SUBTITLE_BYTES = 10 * 1024 * 1024
private const val OFFSET_STEP_MS = 500L

/** Bottom sheet di dalam jendela yang sama, supaya mode layar penuh tidak terganggu. */
@Composable
private fun PlayerBottomSheet(
    title: String,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    val p = AppTheme.palette
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val maxSheetHeight = maxHeight * 0.85f
        Box(
            Modifier.fillMaxSize()
                .background(Color(0x66000000))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss
                )
        )
        Surface(
            color = p.cardSurface,
            contentColor = p.textPrimary,
            shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp),
            modifier = Modifier.align(Alignment.BottomCenter)
                .widthIn(max = 640.dp)
                .fillMaxWidth()
                .heightIn(max = maxSheetHeight)
                .imePadding()
                // Ketukan pada area kosong sheet tidak boleh tembus ke video
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
        ) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, fontSize = 15.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.weight(1f))
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = stringResource(R.string.player_close))
                    }
                }
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    content = content
                )
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        fontSize = 12.sp,
        fontWeight = FontWeight.Bold,
        color = AppTheme.palette.accentBlue,
        modifier = Modifier.padding(top = 6.dp)
    )
}

@Composable
private fun Hint(text: String) {
    Text(text, fontSize = 11.5.sp, color = AppTheme.palette.textMuted)
}

@Composable
private fun ChoiceRow(
    label: String,
    selected: Boolean,
    detail: String = "",
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val p = AppTheme.palette
    Row(
        modifier = Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(p.subCardSurface)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                label,
                fontSize = 13.sp,
                color = if (enabled) p.textPrimary else p.textMuted,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (detail.isNotBlank()) Text(detail, fontSize = 11.sp, color = p.textMuted)
        }
        if (selected) Icon(Icons.Default.Check, contentDescription = null, tint = p.accentBlue)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> ChipRow(items: List<T>, selected: T?, label: (T) -> String, onSelect: (T) -> Unit) {
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        items.forEach { item ->
            FilterChip(
                selected = item == selected,
                onClick = { onSelect(item) },
                label = { Text(label(item), fontSize = 11.5.sp) }
            )
        }
    }
}

@Composable
internal fun QualitySheet(session: PlayerSession, onDismiss: () -> Unit) {
    PlayerBottomSheet(stringResource(R.string.player_quality), onDismiss) {
        if (session.qualities.isEmpty()) Hint(stringResource(R.string.player_no_quality))
        session.qualities.forEach { quality ->
            ChoiceRow(
                label = if (quality.isOriginal) stringResource(R.string.player_quality_original) else quality.label,
                selected = quality.label == session.currentQuality?.label,
                detail = if (quality.height > 0) "${quality.height}p" else ""
            ) {
                session.selectQuality(quality)
                onDismiss()
            }
        }
    }
}

private data class TrackOption(
    val group: Tracks.Group,
    val index: Int,
    val format: Format,
    val selected: Boolean,
    val supported: Boolean
)

private fun trackOptions(tracks: Tracks, type: Int): List<TrackOption> =
    tracks.groups.filter { it.type == type }.flatMap { group ->
        (0 until group.length).map { i ->
            TrackOption(group, i, group.getTrackFormat(i), group.isTrackSelected(i), group.isTrackSupported(i))
        }
    }

private fun trackName(format: Format, fallback: String): String {
    val language = format.language
        ?.takeIf { it != "und" }
        ?.let { Locale.forLanguageTag(it).displayLanguage }
        .orEmpty()
    return listOf(format.label.orEmpty(), language)
        .filter { it.isNotBlank() }
        .distinct()
        .joinToString(" · ")
        .ifBlank { fallback }
}

@Composable
internal fun SettingsSheet(vm: AppViewModel, session: PlayerSession, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    PlayerBottomSheet(stringResource(R.string.player_settings), onDismiss) {
        SectionTitle(stringResource(R.string.player_speed))
        ChipRow(SPEEDS, session.speed, { "${it}x" }) { session.updateSpeed(it) }

        SectionTitle(stringResource(R.string.player_audio_track))
        val audioTracks = trackOptions(session.tracks, C.TRACK_TYPE_AUDIO)
        if (audioTracks.isEmpty()) Hint(stringResource(R.string.player_no_audio_track))
        audioTracks.forEachIndexed { n, option ->
            val codec = option.format.sampleMimeType?.substringAfter('/').orEmpty()
            val channels = option.format.channelCount.takeIf { it > 0 }?.let { "${it}ch" }.orEmpty()
            val unsupported = if (option.supported) "" else stringResource(R.string.player_track_unsupported)
            ChoiceRow(
                label = trackName(option.format, stringResource(R.string.player_track_n, n + 1)),
                selected = option.selected,
                detail = listOf(codec, channels, unsupported).filter { it.isNotBlank() }.joinToString(" · "),
                enabled = option.supported
            ) { session.selectAudioTrack(option.group, option.index) }
        }

        SectionTitle(stringResource(R.string.player_external))
        Hint(stringResource(R.string.player_external_desc))
        Button(
            enabled = session.currentQuality != null,
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                val url = session.currentQuality?.url ?: return@Button
                scope.launch {
                    val file = runCatching { session.exportSubtitleFile() }.getOrNull()
                    session.player.pause()
                    ExternalPlayerHelper.openVideoWithSubtitle(
                        context, url, session.title, file, session.player.currentPosition, vm
                    )
                }
            }
        ) { Text(stringResource(R.string.player_open_external)) }
    }
}

@Composable
internal fun SubtitleSheet(vm: AppViewModel, session: PlayerSession, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val loaded = session.subtitle
    val style = session.style

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val resolver = context.contentResolver
                    val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
                        ?: uri.lastPathSegment ?: "subtitle.srt"
                    require(name.substringAfterLast('.', "").lowercase() in setOf("srt", "vtt", "ass", "ssa")) {
                        vm.str(R.string.toast_unsupported_ext, name.substringAfterLast('.', "?"))
                    }
                    val bytes = resolver.openInputStream(uri)?.use { input ->
                        val out = java.io.ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            require(out.size() <= MAX_LOCAL_SUBTITLE_BYTES) { vm.str(R.string.player_sub_too_big) }
                        }
                        out.toByteArray()
                    } ?: ByteArray(0)
                    name to bytes
                }
            }
            result.onSuccess { (name, bytes) -> session.loadLocalSubtitle(name, bytes) }
                .onFailure { session.showNotice(vm.str(R.string.toast_fetch_sub_failed, it.message ?: "Error")) }
        }
    }

    PlayerBottomSheet(stringResource(R.string.player_subtitles), onDismiss) {
        val embedded = trackOptions(session.tracks, C.TRACK_TYPE_TEXT)
        ChoiceRow(
            label = stringResource(R.string.player_sub_off),
            selected = loaded == null && embedded.none { it.selected }
        ) { session.turnSubtitlesOff() }

        if (loaded != null) {
            ChoiceRow(
                label = loaded.name,
                selected = true,
                detail = stringResource(R.string.player_sub_info, loaded.cues.size, loaded.charset.label)
            ) {}
        }

        if (embedded.isNotEmpty()) {
            SectionTitle(stringResource(R.string.player_sub_embedded))
            embedded.forEachIndexed { n, option ->
                ChoiceRow(
                    label = trackName(option.format, stringResource(R.string.player_track_n, n + 1)),
                    selected = loaded == null && option.selected,
                    enabled = option.supported
                ) { session.selectEmbeddedSubtitle(option.group, option.index) }
            }
        }

        SectionTitle(stringResource(R.string.player_sub_pikpak))
        when {
            session.isScanningDrive -> LinearProgressIndicator(Modifier.fillMaxWidth())
            session.driveScanError != null -> Hint("⚠️ ${session.driveScanError}")
            session.driveSubtitles.isEmpty() -> Hint(stringResource(R.string.player_sub_pikpak_empty))
        }
        session.driveSubtitles.take(30).forEach { item ->
            ChoiceRow(
                label = item.name,
                selected = loaded?.name == item.name,
                detail = Formatters.formatBytes(item.size)
            ) { session.loadDriveSubtitle(item) }
        }
        TextButton(onClick = { session.scanDriveSubtitles() }, enabled = !session.isScanningDrive) {
            Text(stringResource(R.string.player_sub_rescan))
        }

        SectionTitle(stringResource(R.string.player_sub_local))
        OutlinedButton(onClick = { filePicker.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.player_sub_pick_file))
        }

        SectionTitle(stringResource(R.string.player_sub_online))
        ChipRow(SubtitleProvider.entries.toList(), vm.subtitleProvider, { vm.subtitleProviderLabel(it) }) {
            vm.updatePlayerSubtitleProvider(it)
        }
        OutlinedTextField(
            value = session.onlineQuery,
            onValueChange = { session.onlineQuery = it },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { session.searchOnline() }),
            trailingIcon = {
                IconButton(onClick = { session.searchOnline() }) {
                    Icon(Icons.Default.Search, contentDescription = stringResource(R.string.player_sub_search))
                }
            }
        )
        if (session.isSearchingOnline) LinearProgressIndicator(Modifier.fillMaxWidth())
        session.onlineStatus?.let { Hint(it) }
        session.onlineResults.take(30).forEach { item ->
            ChoiceRow(
                label = item.name,
                selected = false,
                detail = listOf(item.sourceName, item.language, item.ext.uppercase())
                    .filter { it.isNotBlank() }.joinToString(" · ")
            ) { session.loadOnlineSubtitle(item) }
        }

        if (loaded != null) {
            SectionTitle(stringResource(R.string.player_sub_offset))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(onClick = { session.shiftSubtitle(-OFFSET_STEP_MS) }) { Text("-0.5s") }
                Text(
                    String.format(Locale.US, "%+.1fs", session.subtitleOffsetMs / 1000.0),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold
                )
                OutlinedButton(onClick = { session.shiftSubtitle(OFFSET_STEP_MS) }) { Text("+0.5s") }
                TextButton(onClick = { session.resetSubtitleOffset() }) {
                    Text(stringResource(R.string.player_reset))
                }
            }

            SectionTitle(stringResource(R.string.player_sub_encoding))
            ChipRow(
                SubtitleCharset.entries.filter { it != SubtitleCharset.AUTO && it != SubtitleCharset.UTF8_BOM },
                loaded.charset,
                { it.label }
            ) { session.changeCharset(it) }

            SectionTitle(stringResource(R.string.player_translate_title))
            ChipRow(
                TranslationProvider.entries.toList(),
                vm.translationProvider,
                { vm.translationProviderDisplayName(it) }
            ) { if (!session.isTranslating) vm.updateTranslationProvider(it) }
            Hint(stringResource(R.string.player_translate_desc, vm.localizedLangLabel(vm.subtitleTargetLang)))
            if (session.isTranslating) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                OutlinedButton(onClick = { session.stopTranslation() }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.player_translate_stop))
                }
            } else {
                Button(onClick = { session.translateSubtitle() }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.player_translate_start))
                }
            }
            session.translationStatus?.let { Hint(it) }
            if (session.translatedContent != null) {
                SwitchRow(stringResource(R.string.player_translate_show), session.showTranslation) {
                    session.showTranslation = it
                }
            }
        }

        SectionTitle(stringResource(R.string.player_sub_style))
        Hint(stringResource(R.string.player_sub_size, style.sizeSp.toInt()))
        Slider(
            value = style.sizeSp,
            onValueChange = { style.updateSize(it) },
            valueRange = PlayerSubtitleStyle.MIN_SIZE..PlayerSubtitleStyle.MAX_SIZE
        )
        Hint(stringResource(R.string.player_sub_position, (style.bottomFraction * 100).toInt()))
        Slider(
            value = style.bottomFraction,
            onValueChange = { style.updateBottom(it) },
            valueRange = 0f..PlayerSubtitleStyle.MAX_BOTTOM
        )
        Hint(stringResource(R.string.player_sub_color))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SUBTITLE_COLORS.forEach { value ->
                val argb = value.toInt()
                Box(
                    modifier = Modifier.size(36.dp)
                        .clip(CircleShape)
                        .background(Color(argb))
                        .clickable { style.updateColor(argb) },
                    contentAlignment = Alignment.Center
                ) {
                    if (style.colorArgb == argb) {
                        Icon(Icons.Default.Check, contentDescription = null, tint = Color.Black)
                    }
                }
            }
        }
        SwitchRow(stringResource(R.string.player_sub_background), style.background) { style.updateBackground(it) }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
