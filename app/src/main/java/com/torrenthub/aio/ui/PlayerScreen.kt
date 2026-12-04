@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.torrenthub.aio.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.graphics.Typeface
import android.media.AudioManager
import android.provider.Settings
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import com.torrenthub.aio.R
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

// Kontrol berada di atas video, jadi sengaja putih di atas gelap pada semua tema.
private val OverlayFg = Color.White
private val OverlayScrim = Color(0x73000000)
private val OverlayPill = Color(0xB3000000)

private val RESIZE_MODES = listOf(
    AspectRatioFrameLayout.RESIZE_MODE_FIT to R.string.player_aspect_fit,
    AspectRatioFrameLayout.RESIZE_MODE_FILL to R.string.player_aspect_fill,
    AspectRatioFrameLayout.RESIZE_MODE_ZOOM to R.string.player_aspect_zoom
)

private enum class PlayerSheet { NONE, QUALITY, SETTINGS, SUBTITLE }

private data class GestureHint(val icon: ImageVector, val text: String)

private tailrec fun Context.findPlayerActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findPlayerActivity()
    else -> null
}

internal fun formatPlayerTime(ms: Long): String {
    val total = ms.coerceAtLeast(0L) / 1000L
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}

@Composable
fun PlayerScreen(vm: AppViewModel, session: PlayerSession) {
    val context = LocalContext.current
    val activity = remember(context) { context.findPlayerActivity() }
    val focusManager = LocalFocusManager.current

    var controlsVisible by remember { mutableStateOf(true) }
    var interaction by remember { mutableIntStateOf(0) }
    var sheet by remember { mutableStateOf(PlayerSheet.NONE) }
    var hint by remember { mutableStateOf<GestureHint?>(null) }
    var scrubbing by remember { mutableStateOf<Float?>(null) }

    PlayerWindowEffects(activity, session)

    LaunchedEffect(Unit) { focusManager.clearFocus() }

    LaunchedEffect(session) {
        while (true) {
            session.syncPosition()
            delay(120L)
        }
    }

    LaunchedEffect(controlsVisible, interaction, session.isPlaying, sheet, scrubbing != null, session.locked) {
        if (controlsVisible && session.isPlaying && sheet == PlayerSheet.NONE && scrubbing == null) {
            delay(if (session.locked) 2500L else 4000L)
            controlsVisible = false
        }
    }

    BackHandler {
        when {
            sheet != PlayerSheet.NONE -> sheet = PlayerSheet.NONE
            session.locked -> {
                controlsVisible = true
                interaction++
                session.showNotice(vm.str(R.string.player_locked_hint))
            }
            else -> vm.closePlayer()
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        VideoSurface(session)
        SubtitleOverlay(session)

        PlayerGestureLayer(
            activity = activity,
            session = session,
            onTap = {
                controlsVisible = !controlsVisible
                interaction++
            },
            onHint = { hint = it }
        )

        if (session.isResolving || session.isBuffering || session.isLoadingSubtitle) {
            CircularProgressIndicator(color = OverlayFg, modifier = Modifier.align(Alignment.Center))
        }

        if (controlsVisible) {
            if (session.locked) {
                Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.displayCutout)) {
                    OverlayIconButton(
                        icon = Icons.Default.Lock,
                        description = stringResource(R.string.player_unlock),
                        modifier = Modifier.align(Alignment.CenterStart).padding(start = 16.dp)
                            .background(OverlayPill, CircleShape)
                    ) {
                        session.locked = false
                        interaction++
                    }
                }
            } else {
                PlayerControls(
                    vm = vm,
                    session = session,
                    scrubbing = scrubbing,
                    onScrub = { scrubbing = it },
                    onInteract = { interaction++ },
                    onOpenSheet = { sheet = it }
                )
            }
        }

        hint?.let { current ->
            Row(
                modifier = Modifier.align(Alignment.Center)
                    .clip(RoundedCornerShape(12.dp))
                    .background(OverlayPill)
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(current.icon, contentDescription = null, tint = OverlayFg)
                Text(current.text, color = OverlayFg, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            }
        }

        session.notice?.let { message ->
            Text(
                text = message,
                color = OverlayFg,
                fontSize = 12.5.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.align(Alignment.TopCenter)
                    .windowInsetsPadding(WindowInsets.displayCutout)
                    .padding(top = 64.dp, start = 24.dp, end = 24.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(OverlayPill)
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            )
        }

        session.errorMessage?.let { message ->
            Column(
                modifier = Modifier.align(Alignment.Center)
                    .padding(24.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(OverlayPill)
                    .padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    stringResource(R.string.player_error, message),
                    color = OverlayFg,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { session.retry() }) {
                        Text(stringResource(R.string.pikpak_btn_retry))
                    }
                    TextButton(onClick = { sheet = PlayerSheet.SETTINGS }) {
                        Text(stringResource(R.string.player_settings))
                    }
                    TextButton(onClick = { vm.closePlayer() }) {
                        Text(stringResource(R.string.player_close))
                    }
                }
            }
        }

        when (sheet) {
            PlayerSheet.QUALITY -> QualitySheet(session) { sheet = PlayerSheet.NONE }
            PlayerSheet.SETTINGS -> SettingsSheet(vm, session) { sheet = PlayerSheet.NONE }
            PlayerSheet.SUBTITLE -> SubtitleSheet(vm, session) { sheet = PlayerSheet.NONE }
            PlayerSheet.NONE -> Unit
        }
    }
}

/** Layar penuh, layar tetap menyala, orientasi, dan jeda saat aplikasi ke latar belakang. */
@Composable
private fun PlayerWindowEffects(activity: Activity?, session: PlayerSession) {
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(activity) {
        val window = activity?.window
        val originalOrientation = activity?.requestedOrientation
        val originalBrightness = window?.attributes?.screenBrightness
        val controller = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        fun hideBars() {
            controller?.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller?.hide(WindowInsetsCompat.Type.systemBars())
        }
        hideBars()
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && activity?.isChangingConfigurations != true) {
                session.player.pause()
            }
            if (event == Lifecycle.Event.ON_RESUME) hideBars()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            session.setBoost(false)
            if (activity?.isChangingConfigurations != true) {
                session.player.pause()
                originalOrientation?.let { activity?.requestedOrientation = it }
            }
            window?.let { w ->
                w.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                originalBrightness?.let { value ->
                    w.attributes = w.attributes.apply { screenBrightness = value }
                }
            }
            controller?.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    val size = session.videoSize
    val landscape = session.forcedLandscape
        ?: if (size.width > 0 && size.height > 0) size.width >= size.height else null
    LaunchedEffect(activity, landscape) {
        if (landscape != null) {
            activity?.requestedOrientation =
                if (landscape) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                else ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        }
    }
}

@Composable
private fun VideoSurface(session: PlayerSession) {
    val style = session.style
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            (LayoutInflater.from(ctx).inflate(R.layout.player_view, null) as PlayerView).apply {
                useController = false
                player = session.player
            }
        },
        update = { view ->
            if (view.player !== session.player) view.player = session.player
            view.resizeMode = RESIZE_MODES[session.resizeModeIndex].first
            // SubtitleView hanya dipakai untuk subtitle tertanam di dalam video
            view.subtitleView?.apply {
                setApplyEmbeddedStyles(false)
                setApplyEmbeddedFontSizes(false)
                setFixedTextSize(TypedValue.COMPLEX_UNIT_SP, style.sizeSp)
                setBottomPaddingFraction(style.bottomFraction)
                setStyle(
                    CaptionStyleCompat(
                        style.colorArgb,
                        if (style.background) 0xB3000000.toInt() else 0,
                        0,
                        CaptionStyleCompat.EDGE_TYPE_OUTLINE,
                        0xFF000000.toInt(),
                        Typeface.DEFAULT_BOLD
                    )
                )
            }
        },
        onRelease = { it.player = null }
    )
}

@Composable
private fun SubtitleOverlay(session: PlayerSession) {
    val text by remember(session) { derivedStateOf { session.currentSubtitleText() } }
    if (text.isEmpty()) return
    val style = session.style
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val base = TextStyle(
            fontSize = style.sizeSp.sp,
            lineHeight = (style.sizeSp * 1.3f).sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center
        )
        Box(
            modifier = Modifier.align(Alignment.BottomCenter)
                .padding(start = 24.dp, end = 24.dp, bottom = maxHeight * style.bottomFraction)
                .then(
                    if (style.background) Modifier.background(OverlayPill, RoundedCornerShape(4.dp))
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                    else Modifier
                ),
            contentAlignment = Alignment.Center
        ) {
            if (!style.background) {
                // Garis tepi hitam digambar di bawah teks agar terbaca di adegan terang
                Text(
                    text,
                    color = Color.Black,
                    style = base.copy(drawStyle = Stroke(width = style.sizeSp * 0.45f, join = StrokeJoin.Round))
                )
            }
            Text(text, color = Color(style.colorArgb), style = base)
        }
    }
}

private enum class GestureStart { TAP, DRAG, CANCEL }

@Composable
private fun PlayerGestureLayer(
    activity: Activity?,
    session: PlayerSession,
    onTap: () -> Unit,
    onHint: (GestureHint?) -> Unit
) {
    val context = LocalContext.current
    val audio = remember(context) {
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    }
    val currentOnTap by rememberUpdatedState(onTap)
    val currentOnHint by rememberUpdatedState(onHint)
    var hintGeneration by remember { mutableIntStateOf(0) }

    // Petunjuk dari ketuk ganda hilang sendiri
    LaunchedEffect(hintGeneration) {
        if (hintGeneration > 0) {
            delay(700L)
            currentOnHint(null)
        }
    }

    val boostLabel = stringResource(R.string.player_boost)

    fun currentBrightness(): Float {
        val fromWindow = activity?.window?.attributes?.screenBrightness ?: -1f
        if (fromWindow >= 0f) return fromWindow
        return runCatching {
            Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS) / 255f
        }.getOrDefault(0.5f).coerceIn(0f, 1f)
    }

    Box(
        modifier = Modifier.fillMaxSize().pointerInput(session, session.locked) {
            awaitEachGesture {
                val down = awaitFirstDown()
                if (session.locked) {
                    var change: PointerInputChange?
                    do {
                        change = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                    } while (change != null && change.pressed)
                    currentOnTap()
                    return@awaitEachGesture
                }

                var dragDelta = androidx.compose.ui.geometry.Offset.Zero
                val start = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                    var result: GestureStart? = null
                    while (result == null) {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                        result = when {
                            change == null || change.isConsumed -> GestureStart.CANCEL
                            change.changedToUp() -> GestureStart.TAP
                            (change.position - down.position).getDistance() > viewConfiguration.touchSlop -> {
                                dragDelta = change.position - down.position
                                change.consume()
                                GestureStart.DRAG
                            }
                            else -> null
                        }
                    }
                    result
                }

                when (start) {
                    null -> {
                        session.setBoost(true)
                        currentOnHint(GestureHint(Icons.Default.FastForward, boostLabel))
                        try {
                            do {
                                val event = awaitPointerEvent()
                                event.changes.forEach { it.consume() }
                            } while (event.changes.any { it.pressed })
                        } finally {
                            session.setBoost(false)
                            currentOnHint(null)
                        }
                    }

                    GestureStart.TAP -> {
                        val second = withTimeoutOrNull(viewConfiguration.doubleTapTimeoutMillis) {
                            awaitFirstDown()
                        }
                        if (second == null) {
                            currentOnTap()
                        } else {
                            do {
                                val event = awaitPointerEvent()
                                event.changes.forEach { it.consume() }
                            } while (event.changes.any { it.pressed })
                            val forward = second.position.x > size.width / 2
                            val step = if (forward) PlayerSession.SEEK_STEP_MS else -PlayerSession.SEEK_STEP_MS
                            session.seekTo(session.player.currentPosition + step)
                            currentOnHint(
                                GestureHint(
                                    if (forward) Icons.Default.Forward10 else Icons.Default.Replay10,
                                    formatPlayerTime(session.positionMs)
                                )
                            )
                            hintGeneration++
                        }
                    }

                    GestureStart.DRAG -> {
                        // Tepi atas/bawah dibiarkan untuk gestur sistem
                        val edge = size.height * 0.08f
                        if (down.position.y < edge || down.position.y > size.height - edge) {
                            return@awaitEachGesture
                        }
                        val horizontal = abs(dragDelta.x) > abs(dragDelta.y)
                        val leftSide = down.position.x < size.width / 2
                        val startPosition = session.player.currentPosition.coerceAtLeast(0L)
                        val startBrightness = currentBrightness()
                        val maxVolume = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                        val startVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / maxVolume
                        var target = startPosition
                        var completed = false
                        try {
                            while (true) {
                                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                                    ?: break
                                if (!change.pressed) {
                                    completed = true
                                    break
                                }
                                change.consume()
                                val delta = change.position - down.position
                                if (horizontal) {
                                    val duration = session.durationMs
                                    if (duration <= 0L) continue
                                    // Satu lebar layar = 2 menit (atau seluruh durasi bila lebih pendek)
                                    val span = minOf(duration, 120_000L)
                                    target = (startPosition + (delta.x / size.width * span).toLong())
                                        .coerceIn(0L, duration)
                                    val diff = target - startPosition
                                    val sign = if (diff >= 0) "+" else "-"
                                    currentOnHint(
                                        GestureHint(
                                            if (diff >= 0) Icons.Default.FastForward else Icons.Default.FastRewind,
                                            "${formatPlayerTime(target)}  ($sign${formatPlayerTime(abs(diff))})"
                                        )
                                    )
                                } else {
                                    val change01 = -delta.y / (size.height * 0.75f)
                                    if (leftSide) {
                                        val value = (startBrightness + change01).coerceIn(0.01f, 1f)
                                        activity?.window?.let { w ->
                                            w.attributes = w.attributes.apply { screenBrightness = value }
                                        }
                                        currentOnHint(
                                            GestureHint(Icons.Default.BrightnessMedium, "${(value * 100).roundToInt()}%")
                                        )
                                    } else {
                                        val value = (startVolume + change01).coerceIn(0f, 1f)
                                        runCatching {
                                            audio.setStreamVolume(
                                                AudioManager.STREAM_MUSIC,
                                                (value * maxVolume).roundToInt(),
                                                0
                                            )
                                        }
                                        currentOnHint(
                                            GestureHint(Icons.AutoMirrored.Filled.VolumeUp, "${(value * 100).roundToInt()}%")
                                        )
                                    }
                                }
                            }
                        } finally {
                            if (horizontal && completed) session.seekTo(target)
                            currentOnHint(null)
                        }
                    }

                    GestureStart.CANCEL -> Unit
                }
            }
        }
    )
}

@Composable
private fun OverlayIconButton(
    icon: ImageVector,
    description: String,
    modifier: Modifier = Modifier,
    iconSize: Int = 24,
    onClick: () -> Unit
) {
    IconButton(onClick = onClick, modifier = modifier.size((iconSize + 24).dp)) {
        Icon(icon, contentDescription = description, tint = OverlayFg, modifier = Modifier.size(iconSize.dp))
    }
}

@Composable
private fun PlayerControls(
    vm: AppViewModel,
    session: PlayerSession,
    scrubbing: Float?,
    onScrub: (Float?) -> Unit,
    onInteract: () -> Unit,
    onOpenSheet: (PlayerSheet) -> Unit
) {
    val landscape = session.forcedLandscape
        ?: (session.videoSize.width >= session.videoSize.height)

    Box(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.align(Alignment.TopCenter)
                .fillMaxWidth()
                .background(OverlayScrim)
                .windowInsetsPadding(WindowInsets.displayCutout)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OverlayIconButton(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.player_close)) {
                vm.closePlayer()
            }
            Text(
                session.title,
                color = OverlayFg,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = { onOpenSheet(PlayerSheet.QUALITY) }) {
                Text(
                    session.currentQuality?.label ?: stringResource(R.string.player_quality),
                    color = OverlayFg,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
            }
            OverlayIconButton(Icons.Default.Subtitles, stringResource(R.string.player_subtitles)) {
                onOpenSheet(PlayerSheet.SUBTITLE)
            }
            OverlayIconButton(Icons.Default.Settings, stringResource(R.string.player_settings)) {
                onOpenSheet(PlayerSheet.SETTINGS)
            }
        }

        if (!session.isResolving && !session.isBuffering && session.errorMessage == null) {
            Row(
                modifier = Modifier.align(Alignment.Center),
                horizontalArrangement = Arrangement.spacedBy(28.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OverlayIconButton(
                    Icons.Default.Replay10,
                    stringResource(R.string.player_rewind),
                    Modifier.background(OverlayScrim, CircleShape),
                    iconSize = 30
                ) {
                    session.seekTo(session.player.currentPosition - PlayerSession.SEEK_STEP_MS)
                    onInteract()
                }
                OverlayIconButton(
                    if (session.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                    stringResource(R.string.player_play_pause),
                    Modifier.background(OverlayScrim, CircleShape),
                    iconSize = 44
                ) {
                    session.togglePlay()
                    onInteract()
                }
                OverlayIconButton(
                    Icons.Default.Forward10,
                    stringResource(R.string.player_forward),
                    Modifier.background(OverlayScrim, CircleShape),
                    iconSize = 30
                ) {
                    session.seekTo(session.player.currentPosition + PlayerSession.SEEK_STEP_MS)
                    onInteract()
                }
            }
        }

        Column(
            modifier = Modifier.align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(OverlayScrim)
                .windowInsetsPadding(WindowInsets.displayCutout)
                .padding(horizontal = 12.dp)
        ) {
            val duration = session.durationMs
            val fraction = scrubbing
                ?: if (duration > 0L) (session.positionMs.toFloat() / duration).coerceIn(0f, 1f) else 0f
            // Ketukan pada slider memanggil "selesai" sebelum rekomposisi, jadi nilainya disimpan di sini
            val pendingSeek = remember { floatArrayOf(-1f) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    formatPlayerTime(scrubbing?.let { (it * duration).toLong() } ?: session.positionMs),
                    color = OverlayFg,
                    fontSize = 11.5.sp
                )
                Slider(
                    value = fraction,
                    enabled = duration > 0L,
                    onValueChange = {
                        pendingSeek[0] = it
                        onScrub(it)
                    },
                    onValueChangeFinished = {
                        if (pendingSeek[0] >= 0f) session.seekTo((pendingSeek[0] * duration).toLong())
                        pendingSeek[0] = -1f
                        onScrub(null)
                        onInteract()
                    },
                    modifier = Modifier.weight(1f).padding(horizontal = 10.dp)
                )
                Text(formatPlayerTime(duration), color = OverlayFg, fontSize = 11.5.sp)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                OverlayIconButton(Icons.Default.LockOpen, stringResource(R.string.player_lock)) {
                    session.locked = true
                    onInteract()
                }
                OverlayIconButton(Icons.Default.ScreenRotation, stringResource(R.string.player_rotate)) {
                    session.forcedLandscape = !landscape
                    onInteract()
                }
                TextButton(onClick = {
                    session.resizeModeIndex = (session.resizeModeIndex + 1) % RESIZE_MODES.size
                    onInteract()
                }) {
                    Icon(Icons.Default.AspectRatio, contentDescription = null, tint = OverlayFg)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        stringResource(RESIZE_MODES[session.resizeModeIndex].second),
                        color = OverlayFg,
                        fontSize = 12.sp
                    )
                }
                TextButton(onClick = { onOpenSheet(PlayerSheet.SETTINGS) }) {
                    Icon(Icons.Default.Speed, contentDescription = null, tint = OverlayFg)
                    Spacer(Modifier.width(6.dp))
                    Text("${session.speed}x", color = OverlayFg, fontSize = 12.sp)
                }
            }
        }
    }
}
