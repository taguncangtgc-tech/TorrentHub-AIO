@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.torrenthub.aio.ui

import android.app.Application
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.torrenthub.aio.R
import com.torrenthub.aio.data.GeminiEngine
import com.torrenthub.aio.data.PikPakClient
import com.torrenthub.aio.data.SubtitleRepository
import com.torrenthub.aio.model.PikPakDriveItem
import com.torrenthub.aio.model.StreamQuality
import com.torrenthub.aio.model.SubtitleItem
import com.torrenthub.aio.network.HttpClient
import com.torrenthub.aio.util.Formatters
import com.torrenthub.aio.util.SubtitleCharset
import com.torrenthub.aio.util.SubtitleCues
import com.torrenthub.aio.util.SubtitleTools
import com.torrenthub.aio.util.TimedCue
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Subtitle eksternal yang sedang dimuat; [bytes] disimpan agar encoding bisa dipilih ulang. */
class LoadedSubtitle(
    val name: String,
    val bytes: ByteArray,
    val charset: SubtitleCharset,
    val content: String,
    val cues: List<TimedCue>
) {
    val ext: String get() = name.substringAfterLast('.', "srt").lowercase()
}

/** Gaya teks subtitle, disimpan terpisah dari pengaturan utama aplikasi. */
class PlayerSubtitleStyle(context: Context) {
    private val prefs = context.getSharedPreferences("player_prefs", Context.MODE_PRIVATE)

    var sizeSp by mutableFloatStateOf(prefs.getFloat("sub_size", 18f))
        private set
    var colorArgb by mutableIntStateOf(prefs.getInt("sub_color", 0xFFFFFFFF.toInt()))
        private set
    var bottomFraction by mutableFloatStateOf(prefs.getFloat("sub_bottom", 0.08f))
        private set
    var background by mutableStateOf(prefs.getBoolean("sub_background", false))
        private set

    fun updateSize(value: Float) {
        sizeSp = value.coerceIn(MIN_SIZE, MAX_SIZE)
        prefs.edit().putFloat("sub_size", sizeSp).apply()
    }

    fun updateColor(argb: Int) {
        colorArgb = argb
        prefs.edit().putInt("sub_color", argb).apply()
    }

    fun updateBottom(value: Float) {
        bottomFraction = value.coerceIn(0f, MAX_BOTTOM)
        prefs.edit().putFloat("sub_bottom", bottomFraction).apply()
    }

    fun updateBackground(enabled: Boolean) {
        background = enabled
        prefs.edit().putBoolean("sub_background", enabled).apply()
    }

    companion object {
        const val MIN_SIZE = 10f
        const val MAX_SIZE = 36f
        const val MAX_BOTTOM = 0.7f
    }
}

/**
 * Satu sesi pemutaran video PikPak. Disimpan di [AppViewModel] sehingga ExoPlayer tetap hidup
 * walaupun tampilan disusun ulang.
 */
class PlayerSession(
    private val vm: AppViewModel,
    private val app: Application,
    val fileId: String,
    val title: String
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val player: ExoPlayer = ExoPlayer.Builder(app)
        .setMediaSourceFactory(
            DefaultMediaSourceFactory(
                DefaultDataSource.Factory(app, OkHttpDataSource.Factory(HttpClient.longTimeoutHttp))
            )
        )
        .setSeekBackIncrementMs(SEEK_STEP_MS)
        .setSeekForwardIncrementMs(SEEK_STEP_MS)
        .build()

    val style = PlayerSubtitleStyle(app)

    var isResolving by mutableStateOf(true)
        private set
    var isBuffering by mutableStateOf(false)
        private set
    var isPlaying by mutableStateOf(false)
        private set
    var errorMessage by mutableStateOf<String?>(null)
        private set
    var notice by mutableStateOf<String?>(null)
        private set

    val qualities = mutableStateListOf<StreamQuality>()
    var currentQuality by mutableStateOf<StreamQuality?>(null)
        private set

    var positionMs by mutableLongStateOf(0L)
        private set
    var durationMs by mutableLongStateOf(0L)
        private set
    var speed by mutableFloatStateOf(1f)
        private set
    var tracks by mutableStateOf(Tracks.EMPTY)
        private set
    var videoSize by mutableStateOf(VideoSize.UNKNOWN)
        private set

    /** null = orientasi mengikuti bentuk video. */
    var forcedLandscape by mutableStateOf<Boolean?>(null)
    var resizeModeIndex by mutableIntStateOf(0)
    var locked by mutableStateOf(false)

    var subtitle by mutableStateOf<LoadedSubtitle?>(null)
        private set
    var translatedContent by mutableStateOf<String?>(null)
        private set
    private var translatedCues by mutableStateOf<List<TimedCue>>(emptyList())
    var showTranslation by mutableStateOf(true)
    var subtitleOffsetMs by mutableLongStateOf(0L)
        private set
    var isLoadingSubtitle by mutableStateOf(false)
        private set
    var isTranslating by mutableStateOf(false)
        private set
    var translationStatus by mutableStateOf<String?>(null)
        private set

    val driveSubtitles = mutableStateListOf<PikPakDriveItem>()
    var isScanningDrive by mutableStateOf(false)
        private set
    var driveScanError by mutableStateOf<String?>(null)
        private set

    var onlineQuery by mutableStateOf(
        Formatters.extractVideoCode(title).ifBlank { title.substringBeforeLast('.') }
    )
    val onlineResults = mutableStateListOf<SubtitleItem>()
    var isSearchingOnline by mutableStateOf(false)
        private set
    var onlineStatus by mutableStateOf<String?>(null)
        private set

    private var parentId = ""
    private var linkRefreshed = false
    private val failedQualities = mutableSetOf<String>()
    private var resolveJob: Job? = null
    private var noticeJob: Job? = null
    private var subtitleJob: Job? = null
    private var translateJob: Job? = null
    private var searchJob: Job? = null
    private var released = false

    private val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            isBuffering = playbackState == Player.STATE_BUFFERING
            if (playbackState == Player.STATE_READY) {
                linkRefreshed = false
                durationMs = player.duration.coerceAtLeast(0L)
            }
        }

        override fun onIsPlayingChanged(playing: Boolean) {
            isPlaying = playing
        }

        override fun onTracksChanged(newTracks: Tracks) {
            tracks = newTracks
        }

        override fun onVideoSizeChanged(size: VideoSize) {
            videoSize = size
        }

        override fun onPlayerError(error: PlaybackException) {
            handlePlaybackError(error)
        }
    }

    init {
        player.addListener(listener)
        player.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build(),
            true
        )
        player.setHandleAudioBecomingNoisy(true)
        resolve(startPositionMs = 0L, preferredLabel = null, scanSubtitles = true)
    }

    fun showNotice(message: String) {
        noticeJob?.cancel()
        notice = message
        noticeJob = scope.launch {
            delay(3500L)
            notice = null
        }
    }

    fun syncPosition() {
        positionMs = player.currentPosition.coerceAtLeast(0L)
        durationMs = player.duration.takeIf { it != C.TIME_UNSET }?.coerceAtLeast(0L) ?: durationMs
    }

    /* ---------------- Stream & kualitas ---------------- */

    private fun resolve(startPositionMs: Long, preferredLabel: String?, scanSubtitles: Boolean) {
        resolveJob?.cancel()
        resolveJob = scope.launch {
            isResolving = true
            errorMessage = null
            try {
                val links = PikPakClient.fetchFileLinks(fileId, vm.pikpakCreds)
                links.updatedCreds?.let { vm.applyPikPakSession(it) }
                if (links.qualities.isEmpty()) throw Exception("Stream URL unavailable")
                parentId = links.parentId
                qualities.clear()
                qualities.addAll(links.qualities)
                val target = links.qualities.firstOrNull { it.label == preferredLabel }
                    ?: links.qualities.first()
                play(target, startPositionMs, playWhenReady = true)
                isResolving = false
                if (scanSubtitles) scanDriveSubtitles(autoLoad = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                isResolving = false
                errorMessage = e.message ?: "Error"
            }
        }
    }

    private fun play(quality: StreamQuality, startPositionMs: Long, playWhenReady: Boolean) {
        currentQuality = quality
        val item = MediaItem.Builder().setUri(quality.url).apply {
            if (quality.url.substringBefore('?').endsWith(".m3u8", ignoreCase = true)) {
                setMimeType(MimeTypes.APPLICATION_M3U8)
            }
        }.build()
        // Override track lama merujuk grup milik media sebelumnya
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverrides()
            .build()
        player.setMediaItem(item, startPositionMs)
        player.playWhenReady = playWhenReady
        player.prepare()
    }

    /** Ganti kualitas tanpa kehilangan posisi dan status putar/jeda. */
    fun selectQuality(quality: StreamQuality) {
        if (quality.label == currentQuality?.label) return
        failedQualities.clear()
        errorMessage = null
        play(quality, player.currentPosition.coerceAtLeast(0L), player.playWhenReady)
    }

    fun retry() {
        failedQualities.clear()
        linkRefreshed = false
        resolve(player.currentPosition.coerceAtLeast(0L), currentQuality?.label, scanSubtitles = false)
    }

    private fun handlePlaybackError(error: PlaybackException) {
        val position = player.currentPosition.coerceAtLeast(0L)
        val current = currentQuality
        // Link PikPak punya masa berlaku: ambil ulang sekali sebelum menyerah
        if (error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS && !linkRefreshed) {
            linkRefreshed = true
            resolve(position, current?.label, scanSubtitles = false)
            return
        }
        current?.let { failedQualities.add(it.label) }
        val fallback = qualities.firstOrNull { it.label !in failedQualities }
        if (fallback != null) {
            showNotice(vm.str(R.string.player_quality_fallback, current?.label.orEmpty(), fallback.label))
            play(fallback, position, playWhenReady = true)
        } else {
            errorMessage = "${error.errorCodeName}: ${error.cause?.message ?: error.message.orEmpty()}"
        }
    }

    /* ---------------- Kecepatan & track ---------------- */

    fun updateSpeed(value: Float) {
        speed = value
        player.setPlaybackSpeed(value)
    }

    /** Percepatan sementara saat layar ditahan; [speed] pilihan pengguna tidak berubah. */
    fun setBoost(active: Boolean) {
        player.setPlaybackSpeed(if (active) BOOST_SPEED else speed)
    }

    fun seekTo(targetMs: Long) {
        val max = if (durationMs > 0L) durationMs else Long.MAX_VALUE
        player.seekTo(targetMs.coerceIn(0L, max))
        syncPosition()
    }

    fun togglePlay() {
        if (player.isPlaying) {
            player.pause()
        } else {
            if (player.playbackState == Player.STATE_ENDED) player.seekTo(0L)
            player.play()
        }
    }

    fun selectAudioTrack(group: Tracks.Group, trackIndex: Int) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, trackIndex))
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
            .build()
    }

    private fun setEmbeddedTextEnabled(enabled: Boolean) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !enabled)
            .build()
    }

    fun selectEmbeddedSubtitle(group: Tracks.Group, trackIndex: Int) {
        clearExternalSubtitle()
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, trackIndex))
            .build()
    }

    /* ---------------- Subtitle ---------------- */

    private fun clearExternalSubtitle() {
        subtitleJob?.cancel()
        isLoadingSubtitle = false
        resetTranslation()
        subtitle = null
    }

    fun turnSubtitlesOff() {
        clearExternalSubtitle()
        setEmbeddedTextEnabled(false)
    }

    private fun resetTranslation() {
        translateJob?.cancel()
        isTranslating = false
        translationStatus = null
        translatedContent = null
        translatedCues = emptyList()
        showTranslation = true
    }

    private fun buildSubtitle(name: String, bytes: ByteArray, charset: SubtitleCharset): LoadedSubtitle? {
        val (content, used) = if (charset == SubtitleCharset.AUTO) {
            SubtitleTools.detectAndDecode(bytes)
        } else {
            SubtitleTools.decodeWithCharset(bytes, charset).removePrefix("﻿") to charset
        }
        val cues = SubtitleCues.parse(content)
        return if (cues.isEmpty()) null else LoadedSubtitle(name, bytes, used, content, cues)
    }

    private fun applySubtitle(next: LoadedSubtitle) {
        resetTranslation()
        subtitle = next
        subtitleOffsetMs = 0L
        setEmbeddedTextEnabled(false)
        showNotice(vm.str(R.string.player_sub_loaded, next.name, next.cues.size, next.charset.label))
    }

    private fun loadSubtitle(name: String, fetch: suspend () -> ByteArray) {
        subtitleJob?.cancel()
        subtitleJob = scope.launch {
            isLoadingSubtitle = true
            try {
                val bytes = fetch()
                val next = withContext(Dispatchers.Default) { buildSubtitle(name, bytes, SubtitleCharset.AUTO) }
                if (next == null) showNotice(vm.str(R.string.player_sub_unreadable, name))
                else applySubtitle(next)
                isLoadingSubtitle = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                isLoadingSubtitle = false
                showNotice(vm.str(R.string.toast_fetch_sub_failed, e.message ?: "Error"))
            }
        }
    }

    fun loadLocalSubtitle(name: String, bytes: ByteArray) = loadSubtitle(name) { bytes }

    fun loadDriveSubtitle(item: PikPakDriveItem) = loadSubtitle(item.name) {
        val links = PikPakClient.fetchFileLinks(item.id, vm.pikpakCreds)
        links.updatedCreds?.let { vm.applyPikPakSession(it) }
        if (links.downloadUrl.isBlank()) throw Exception("Empty download URL")
        SubtitleRepository.fetchSubtitleBytes(links.downloadUrl)
    }

    fun loadOnlineSubtitle(item: SubtitleItem) {
        val name = if (item.name.endsWith(".${item.ext}", ignoreCase = true)) item.name else "${item.name}.${item.ext}"
        loadSubtitle(name) { SubtitleRepository.fetchSubtitleBytes(item.url, vm.subtitleTargetLang.code) }
    }

    fun changeCharset(charset: SubtitleCharset) {
        val current = subtitle ?: return
        val next = buildSubtitle(current.name, current.bytes, charset)
        if (next == null) {
            showNotice(vm.str(R.string.player_sub_unreadable, current.name))
            return
        }
        resetTranslation()
        subtitle = next
    }

    fun shiftSubtitle(deltaMs: Long) {
        subtitleOffsetMs += deltaMs
    }

    fun resetSubtitleOffset() {
        subtitleOffsetMs = 0L
    }

    fun currentSubtitleText(): String {
        val loaded = subtitle ?: return ""
        val cues = if (showTranslation && translatedCues.isNotEmpty()) translatedCues else loaded.cues
        return SubtitleCues.textAt(cues, positionMs - subtitleOffsetMs)
    }

    /** Folder tempat video berada dibaca untuk mencari file subtitle pendamping. */
    fun scanDriveSubtitles(autoLoad: Boolean = false) {
        if (isScanningDrive) return
        scope.launch {
            isScanningDrive = true
            driveScanError = null
            try {
                val found = mutableListOf<PikPakDriveItem>()
                var token = ""
                var pages = 0
                do {
                    val page = PikPakClient.listDirectoryPage(parentId, token, vm.pikpakCreds, vm::applyPikPakSession)
                    found.addAll(page.items.filter { it.isSubtitle })
                    token = page.nextPageToken
                    pages++
                } while (token.isNotBlank() && pages < MAX_SCAN_PAGES)

                val video = PikPakDriveItem(id = fileId, name = title, kind = "drive#file")
                val (matching, others) = found.partition { vm.videoHasMatchingSubtitleInDir(video, listOf(it)) }
                driveSubtitles.clear()
                driveSubtitles.addAll(matching + others)
                if (autoLoad && subtitle == null && !isLoadingSubtitle) {
                    matching.firstOrNull()?.let { loadDriveSubtitle(it) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                driveScanError = e.message ?: "Error"
            } finally {
                isScanningDrive = false
            }
        }
    }

    fun searchOnline() {
        val query = onlineQuery.trim()
        if (query.isEmpty()) {
            showNotice(vm.str(R.string.toast_enter_sub_query))
            return
        }
        searchJob?.cancel()
        searchJob = scope.launch {
            isSearchingOnline = true
            onlineResults.clear()
            onlineStatus = null
            try {
                val found = SubtitleRepository
                    .searchSubtitles(query, vm.subtitleProvider, vm.subtitleTargetLang.code)
                    .filter { it.ext.lowercase() in SubtitleRepository.SUPPORTED_TEXT_EXTS }
                onlineResults.addAll(found)
                if (found.isEmpty()) onlineStatus = vm.str(R.string.sub_status_not_found, query)
                isSearchingOnline = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onlineStatus = vm.str(R.string.sub_status_error, e.message ?: "Error")
                isSearchingOnline = false
            }
        }
    }

    /* ---------------- Terjemahan ---------------- */

    fun translateSubtitle() {
        val loaded = subtitle ?: return
        if (isTranslating) return
        translateJob = scope.launch {
            val parsed = GeminiEngine.parseSubtitle(loaded.content, loaded.ext)
            val targetCode = vm.subtitleTargetLang.code
            val taskMode = if (vm.geminiAutoDetect) {
                GeminiEngine.detectLanguageMode(parsed.texts, targetCode)
            } else {
                vm.geminiTaskMode
            }
            val config = vm.buildTranslateConfig(taskMode)
            if (config == null) {
                showNotice(
                    vm.str(
                        R.string.toast_enter_provider_api_key,
                        vm.translationProviderDisplayName(vm.translationProvider)
                    )
                )
                return@launch
            }
            // Kunci progres sama dengan tab Gemini sehingga hasil sebagian bisa dilanjutkan
            val saved = vm.settings.loadJobProgress(loaded.name, parsed.texts.size, taskMode, targetCode)
            val options = GeminiEngine.BuildOptions(cleanAds = vm.geminiCleanAds, bilingual = vm.geminiBilingual)
            fun publish(lines: List<String>) {
                if (lines.none { it.isNotBlank() }) return
                val built = GeminiEngine.buildSubtitle(parsed, lines, options)
                translatedContent = built
                translatedCues = SubtitleCues.parse(built)
            }
            isTranslating = true
            showTranslation = true
            translationStatus = vm.str(R.string.player_translating)
            saved?.let { publish(it) }
            try {
                val result = GeminiEngine.processSubtitleJob(
                    sub = parsed,
                    existingProgress = saved?.toMutableList(),
                    cfg = config,
                    isCancelled = { !isActive },
                    onProgress = progress@{ _, status, lines, _ ->
                        // Mesin masih bisa melapor sesaat setelah dibatalkan
                        if (!isActive) return@progress
                        translationStatus = status
                        vm.settings.saveJobProgress(loaded.name, parsed.texts.size, taskMode, targetCode, lines.toMutableList())
                        publish(lines)
                    }
                )
                publish(result)
                if (result.any { it.isNotBlank() }) {
                    vm.settings.clearJobProgress(loaded.name, parsed.texts.size, taskMode, targetCode)
                }
                translationStatus = vm.str(R.string.player_translate_done)
                isTranslating = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!isActive) return@launch
                translationStatus = vm.str(R.string.player_translate_failed, e.message ?: "Error")
                isTranslating = false
            }
        }
    }

    fun stopTranslation() {
        translateJob?.cancel()
        isTranslating = false
        translationStatus = vm.str(R.string.player_translate_stopped)
    }

    /* ---------------- Pemutar eksternal ---------------- */

    /** Tulis subtitle yang sedang tampil (termasuk geseran waktu) agar bisa dibaca pemutar lain. */
    suspend fun exportSubtitleFile(): File? {
        val loaded = subtitle ?: return null
        val translated = translatedContent.takeIf { showTranslation }
        val content = translated ?: loaded.content
        val offsetSec = subtitleOffsetMs / 1000.0
        val fileName = if (translated != null) {
            GeminiEngine.formatOutputFileName(loaded.name, ".lang", vm.subtitleTargetLang.code)
        } else {
            loaded.name
        }
        return withContext(Dispatchers.IO) {
            val dir = File(app.cacheDir, "player_subs")
            dir.deleteRecursively()
            dir.mkdirs()
            val safeName = fileName.replace(Regex("[<>:\"/\\\\|?*\\x00-\\x1F]"), "_").takeLast(120)
            File(dir, safeName).apply {
                writeBytes(SubtitleTools.normalizeToUtf8Bytes(SubtitleTools.shiftTimestamps(content, offsetSec)))
            }
        }
    }

    fun release() {
        if (released) return
        released = true
        scope.cancel()
        player.removeListener(listener)
        player.release()
    }

    companion object {
        const val SEEK_STEP_MS = 10_000L
        const val BOOST_SPEED = 2f
        private const val MAX_SCAN_PAGES = 5
    }
}
