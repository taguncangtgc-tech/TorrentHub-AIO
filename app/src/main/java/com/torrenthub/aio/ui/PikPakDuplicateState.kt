package com.torrenthub.aio.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.torrenthub.aio.R
import com.torrenthub.aio.data.AiChatClient
import com.torrenthub.aio.data.FingerprintCache
import com.torrenthub.aio.data.PikPakClient
import com.torrenthub.aio.model.PikPakDriveItem
import com.torrenthub.aio.network.HttpClient
import com.torrenthub.aio.util.Formatters
import com.torrenthub.aio.util.SmartRenamer
import com.torrenthub.aio.util.VisualFingerprint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs

private const val DURATION_TOLERANCE_SEC = 3L
private const val NEAR_MIN_PCT = 74
private const val MAX_FOLDERS = 600
private const val AI_MAX_FILES = 200

enum class CompareStatus { NEW, NEAR, EXISTS, SOURCE_DUP, NO_THUMB }

class PikPakDuplicateState(private val hub: PikPakAiHub, context: Context) {
    data class DupFile(
        val item: PikPakDriveItem,
        val folderPath: String,
        val score: VisualFingerprint.Score? = null,
        val checked: Boolean = false,
        val done: Boolean = false,
        val error: String = "",
        val isReference: Boolean = false
    )

    data class Group(val uid: Int, val title: String, val reason: String, val keepId: String, val files: List<DupFile>) {
        val savableBytes: Long get() = files.filter { it.item.id != keepId }.sumOf { it.item.size }
    }

    data class CompareRow(
        val item: PikPakDriveItem,
        val folderPath: String,
        val status: CompareStatus,
        val matchName: String = "",
        val score: VisualFingerprint.Score? = null,
        val durationMismatch: Boolean = false,
        val checked: Boolean = false,
        val doneNote: String = "",
        val error: String = ""
    ) {
        val done: Boolean get() = doneNote.isNotEmpty()
    }

    private val cache = FingerprintCache(context.applicationContext)

    /** 0 = visual, 1 = bandingkan folder, 2 = nama (AI). */
    var mode by mutableIntStateOf(0)

    val subfolders = mutableStateListOf<PikPakDriveItem>()
    private var subfoldersOf: String? = null

    // Mode visual
    var scopeFolderId by mutableStateOf("")
    var recursive by mutableStateOf(false)
    var matchDuration by mutableStateOf(true)
    var threshold by mutableIntStateOf(92)
    var focusVideo by mutableStateOf<PikPakDriveItem?>(null)
    var videoOnly by mutableStateOf(true)
    val groups = mutableStateListOf<Group>()
    var groupsOriginId by mutableStateOf("")
        private set
    var summary by mutableStateOf("")
        private set
    private var nextUid = 1

    // Mode bandingkan
    var targetId by mutableStateOf("")
        private set
    val sourceIds = mutableStateListOf<String>()
    var targetRecursive by mutableStateOf(true)
    var sourceRecursive by mutableStateOf(true)
    var compareMatchDuration by mutableStateOf(true)
    var compareThreshold by mutableIntStateOf(84)
    var destName by mutableStateOf("")
    var includeSourceDups by mutableStateOf(false)
    val rows = mutableStateListOf<CompareRow>()
    private var compareOriginId = ""
    var scannedTargetId by mutableStateOf("")
        private set
    var scannedTargetName by mutableStateOf("")
        private set
    var compareSummary by mutableStateOf("")
        private set

    val selectedCount: Int get() = groups.sumOf { g -> g.files.count { it.checked && !it.done } }
    val movableRows: List<CompareRow> get() = rows.filter { !it.done && it.checked && it.status != CompareStatus.EXISTS }

    /** Yang dicentang; tanpa centang, semua yang "Sudah Ada". */
    val cleanRows: List<CompareRow>
        get() {
            val exists = rows.filter { !it.done && it.status == CompareStatus.EXISTS }
            val base = exists.filter { it.checked }.ifEmpty { exists }
            val extra = if (includeSourceDups) rows.filter { !it.done && !it.checked && it.status == CompareStatus.SOURCE_DUP } else emptyList()
            return base + extra
        }

    fun reset() {
        groups.clear()
        rows.clear()
        summary = ""
        compareSummary = ""
        scannedTargetId = ""
        focusVideo = null
        subfoldersOf = null
        clearSelections()
    }

    private fun clearSelections() {
        subfolders.clear()
        scopeFolderId = ""
        targetId = ""
        sourceIds.clear()
        destName = ""
    }

    fun onFolderChanged(folderId: String) {
        if (subfoldersOf != null && subfoldersOf != folderId) {
            subfoldersOf = null
            clearSelections()
        }
    }

    fun loadSubfolders(force: Boolean = false) {
        val folder = hub.folderId
        if (!force && subfoldersOf == folder) return
        hub.launchJob {
            hub.report(R.string.aihub_listing)
            val list = hub.listFolder(folder).filter { it.isFolder }
            clearSelections()
            subfolders.addAll(list)
            subfoldersOf = folder
            hub.report(R.string.aihub_dup_subfolders_loaded, list.size)
        }
    }

    fun selectTarget(id: String) {
        targetId = id
        sourceIds.remove(id)
        updateDefaultDest()
    }

    fun toggleSource(id: String) {
        if (!sourceIds.remove(id)) sourceIds.add(id)
        updateDefaultDest()
    }

    private fun updateDefaultDest() {
        val names = subfolders.filter { it.id in sourceIds }.joinToString(", ") { it.name }
        destName = if (names.isBlank()) "" else SmartRenamer.sanitize("Baru - $names").take(80).trim()
    }

    fun clearCache() = hub.launchJob(writes = true) {
        cache.clear()
        hub.report(R.string.aihub_dup_cache_cleared)
    }

    /* ---------------- pemindaian ---------------- */

    private class Found(var item: PikPakDriveItem, val path: String)
    private class Listing(val files: List<Found>, val folders: Int, val failed: Int)
    private class Hashed(val file: Found, val key: String, val print: VisualFingerprint.Print)
    private class Prints(val hashed: List<Hashed>, val failed: List<Found>, val blank: List<Found>, val cached: Int)

    /** Daftar file folder; rekursif melewati folder _Duplikat. Kegagalan subfolder dihitung, folder awal wajib berhasil. */
    private suspend fun listFiles(rootId: String, rootName: String, deep: Boolean, autoDeep: Boolean = false): Listing {
        val files = mutableListOf<Found>()
        val queue = ArrayDeque<Pair<String, String>>()
        val seen = HashSet<String>()
        var goDeep = deep
        var folders = 0
        var failed = 0
        queue.add(rootId to rootName)
        while (queue.isNotEmpty() && folders < MAX_FOLDERS) {
            val (id, path) = queue.removeFirst()
            if (!seen.add(id)) continue
            hub.report(R.string.aihub_dup_listing, path, files.size)
            val items = try {
                hub.listFolder(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (id == rootId) throw e
                failed++
                continue
            }
            folders++
            val dirs = items.filter { it.isFolder && !sameName(it.name, DUP_FOLDER_NAME) }
            if (id == rootId && !goDeep && autoDeep && dirs.isNotEmpty() && items.count { it.isVideo } < 2) goDeep = true
            items.filter { !it.isFolder }.forEach { files.add(Found(it, path)) }
            if (goDeep) {
                dirs.forEach { queue.add(it.id to "$path / ${it.name}") }
                if (queue.isNotEmpty()) delay(120)
            }
        }
        return Listing(files, folders, failed + queue.size)
    }

    private val metaLock = Mutex()

    /** Request metadata bergantian agar refresh token tidak bertabrakan. */
    private suspend fun fetchMeta(id: String): PikPakDriveItem? = metaLock.withLock {
        try {
            PikPakClient.getDriveItem(id, hub.vm.pikpakCreds, hub.vm::applyPikPakSession)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun computePrints(videos: List<Found>, records: MutableMap<String, FingerprintCache.Record>): Prints {
        val hashed = mutableListOf<Hashed>()
        val failed = mutableListOf<Found>()
        val blank = mutableListOf<Found>()
        var cached = 0
        var processed = 0
        val gate = Semaphore(5)
        try {
            coroutineScope {
                videos.map { video ->
                    async {
                        gate.withPermit {
                            val key = "${video.item.id}:${video.item.size}"
                            var record = records[key]
                            if (record != null) {
                                cached++
                                if (video.item.durationSec <= 0) video.item = video.item.copy(durationSec = record.durationSec)
                            } else {
                                try {
                                    if (video.item.thumbnailUrl.isBlank()) {
                                        fetchMeta(video.item.id)?.let { meta ->
                                            video.item = video.item.copy(
                                                thumbnailUrl = meta.thumbnailUrl,
                                                durationSec = video.item.durationSec.takeIf { it > 0 } ?: meta.durationSec
                                            )
                                        }
                                    }
                                    if (video.item.thumbnailUrl.isNotBlank()) {
                                        val bytes = HttpClient.getBytes(video.item.thumbnailUrl)
                                        val raw = withContext(Dispatchers.Default) { VisualFingerprint.compute(bytes) }
                                        if (raw != null) {
                                            record = FingerprintCache.Record(raw, video.item.durationSec, System.currentTimeMillis())
                                            records[key] = record
                                        }
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    // dihitung sebagai gagal di bawah
                                }
                            }
                            val rec = record
                            val print = rec?.let { VisualFingerprint.parse(it.raw) }
                            when {
                                print != null -> hashed.add(Hashed(video, key, print))
                                rec != null -> blank.add(video)
                                else -> failed.add(video)
                            }
                            processed++
                            hub.report(R.string.aihub_dup_hashing, processed, videos.size, cached)
                            hub.percent(processed, videos.size)
                        }
                    }
                }.awaitAll()
            }
        } finally {
            // Simpan juga bila dibatalkan, supaya yang sudah diunduh tidak diulang
            withContext(NonCancellable) { runCatching { cache.save(records) } }
        }
        // Urutan stabil mengikuti daftar asal, bukan urutan selesai unduh
        val order = videos.withIndex().associate { (i, v) -> v.item.id to i }
        hashed.sortBy { order[it.file.item.id] }
        return Prints(hashed, failed, blank, cached)
    }

    private suspend fun fillDurations(entries: Collection<Hashed>, records: MutableMap<String, FingerprintCache.Record>) {
        val need = entries.filter { it.file.item.durationSec <= 0 }.distinctBy { it.file.item.id }
        need.forEachIndexed { i, entry ->
            hub.report(R.string.aihub_dup_durations, i + 1, need.size)
            val duration = fetchMeta(entry.file.item.id)?.durationSec ?: 0L
            if (duration > 0) {
                entry.file.item = entry.file.item.copy(durationSec = duration)
                records[entry.key]?.let { records[entry.key] = it.copy(durationSec = duration) }
            }
        }
        if (need.isNotEmpty()) cache.save(records)
    }

    private fun durationDiffers(a: PikPakDriveItem, b: PikPakDriveItem): Boolean =
        a.durationSec > 0 && b.durationSec > 0 && abs(a.durationSec - b.durationSec) > DURATION_TOLERANCE_SEC

    private data class Match(val i: Int, val j: Int, val score: VisualFingerprint.Score)

    private suspend fun allPairs(list: List<Hashed>, minPct: Int): List<Match> = withContext(Dispatchers.Default) {
        val out = mutableListOf<Match>()
        for (i in list.indices) {
            ensureActive()
            for (j in i + 1 until list.size) {
                VisualFingerprint.match(list[i].print, list[j].print, minPct)?.let { out.add(Match(i, j, it)) }
            }
        }
        out
    }

    /** Kelompok union-find dari pasangan yang cocok. */
    private fun clusters(size: Int, pairs: List<Match>): List<List<Int>> {
        val parent = IntArray(size) { it }
        fun find(x0: Int): Int {
            var x = x0
            while (parent[x] != x) {
                parent[x] = parent[parent[x]]
                x = parent[x]
            }
            return x
        }
        pairs.forEach {
            val a = find(it.i)
            val b = find(it.j)
            if (a != b) parent[b] = a
        }
        return (0 until size).groupBy { find(it) }.values.filter { it.size > 1 }
    }

    private fun reasonOf(s: VisualFingerprint.Score) =
        hub.vm.str(R.string.aihub_dup_score, s.combinedPct, s.colorPct, s.visualPct, s.dhashPct)

    fun scanVisual() {
        val folder = hub.folderId
        val folderName = hub.folderName
        val focus = focusVideo
        val scope = scopeFolderId.takeIf { focus == null }.orEmpty()
        hub.launchJob {
            val scopeName = subfolders.firstOrNull { it.id == scope }?.name
            val listing = if (scope.isNotBlank()) listFiles(scope, scopeName ?: "?", recursive, autoDeep = true)
            else listFiles(folder, folderName, recursive)
            val videos = listing.files.filter { it.item.isVideo }.distinctBy { it.item.id }
            if (videos.size < 2) {
                hub.report(R.string.aihub_dup_need_two, videos.size)
                return@launchJob
            }
            val records = cache.load()
            val prints = computePrints(videos, records)
            val list = prints.hashed
            hub.report(R.string.aihub_dup_comparing, list.size)
            hub.progress = null
            val minPct = threshold
            var rejected = 0

            val ref = focus?.let { f ->
                list.indexOfFirst { it.file.item.id == f.id }.also {
                    if (it < 0) throw IllegalStateException(hub.vm.str(R.string.aihub_dup_ref_unreadable, f.name))
                }
            }
            val candidates = if (ref == null) allPairs(list, minPct) else withContext(Dispatchers.Default) {
                list.indices.filter { it != ref }.mapNotNull { i ->
                    ensureActive()
                    VisualFingerprint.match(list[ref].print, list[i].print, minPct)?.let { Match(ref, i, it) }
                }
            }
            if (matchDuration) fillDurations(candidates.flatMap { listOf(list[it.i], list[it.j]) }, records)
            val accepted = candidates.filter {
                val ok = !matchDuration || !durationDiffers(list[it.i].file.item, list[it.j].file.item)
                if (!ok) rejected++
                ok
            }

            val result = clusters(list.size, accepted).map { members ->
                val ordered = members.sortedWith(
                    compareByDescending<Int> { list[it].file.item.size }.thenBy { list[it].file.item.name.lowercase(Locale.ROOT) }
                )
                val keep = ordered.first()
                val inside = accepted.filter { it.i in members }
                val best = inside.maxBy { it.score.combined }.score
                val files = ordered.map { idx ->
                    // Skor terhadap file yang dipertahankan, atau pasangan terbaiknya
                    val own = if (idx == keep) null else
                        (inside.firstOrNull { (it.i == idx && it.j == keep) || (it.j == idx && it.i == keep) }
                            ?: inside.filter { it.i == idx || it.j == idx }.maxByOrNull { it.score.combined })?.score
                    DupFile(
                        list[idx].file.item, list[idx].file.path, own,
                        checked = idx != keep, isReference = idx == ref
                    )
                }
                val top = list[keep].file.item
                val code = SmartRenamer.extractStrictCode(top.name)
                Group(nextUid++, code.ifBlank { SmartRenamer.splitExt(top.name).first.take(56) }, reasonOf(best), top.id, files)
            }.sortedByDescending { it.savableBytes }

            groups.clear()
            groups.addAll(result)
            groupsOriginId = folder
            summary = hub.vm.str(
                R.string.aihub_dup_summary,
                videos.size, prints.cached, listing.folders, prints.failed.size, prints.blank.size, rejected, listing.failed
            )
            hub.report(R.string.aihub_dup_found, result.size)
        }
    }

    fun scanAi() {
        val folder = hub.folderId
        val folderName = hub.folderName
        hub.launchJob {
            val cfg = hub.aiConfig()
            hub.report(R.string.aihub_listing)
            val all = hub.listFolder(folder).filter { !it.isFolder && (!videoOnly || it.isVideo) }
            if (all.size < 2) {
                hub.report(R.string.aihub_dup_need_two, all.size)
                return@launchJob
            }
            val targets = all.take(AI_MAX_FILES)
            val payload = JSONArray()
            targets.forEach {
                payload.put(JSONObject().put("id", it.id).put("name", it.name).put("sizeBytes", it.size).put("sizeText", Formatters.formatBytes(it.size)))
            }
            val language = hub.outputLanguage.promptName
            val system = "You are a smart duplicate video detector.\n" +
                "Analyze the file list and find files that are really the SAME video/title despite different release tags, resolution (4K/1080p/720p), subtitle tags (-C/-UC) or naming formats.\n" +
                "Do NOT group files with different codes or different episodes (Part 1 and Part 2 are not duplicates).\n" +
                "For every duplicate group choose recommendedKeepId (best quality / has subtitles / better size).\n" +
                "Write groupName (when it is a title rather than a code) and reason in $language.\n" +
                "Return ONLY a JSON object: {\"duplicates\":[{\"groupName\":\"code or title\",\"reason\":\"why these are duplicates\",\"recommendedKeepId\":\"best_id\",\"fileIds\":[\"id1\",\"id2\"]}]}"
            hub.report(R.string.aihub_dup_ai_asking, targets.size)
            val answer = AiChatClient.parseObjectList(
                AiChatClient.complete(cfg, system, payload.toString(), jsonMode = true, temperature = 0.15),
                "duplicates"
            )
            val byId = targets.associateBy { it.id }
            val used = HashSet<String>()
            val result = answer.mapNotNull { g ->
                val ids = g.optJSONArray("fileIds") ?: return@mapNotNull null
                val members = (0 until ids.length()).map { ids.optString(it) }.distinct()
                    .filter { it !in used }.mapNotNull { byId[it] }
                if (members.size < 2) return@mapNotNull null
                members.forEach { used.add(it.id) }
                val keep = members.firstOrNull { it.id == g.optString("recommendedKeepId") } ?: members.maxBy { it.size }
                Group(
                    nextUid++,
                    g.optString("groupName").ifBlank { keep.name },
                    g.optString("reason"),
                    keep.id,
                    members.map { DupFile(it, folderName) }
                )
            }
            groups.clear()
            groups.addAll(result)
            groupsOriginId = folder
            summary = hub.vm.str(R.string.aihub_dup_ai_summary, targets.size, all.size)
            hub.report(R.string.aihub_dup_found, result.size)
        }
    }

    /* ---------------- aksi hasil duplikat ---------------- */

    private fun updateFile(id: String, change: (DupFile) -> DupFile) {
        groups.forEachIndexed { i, g ->
            if (g.files.any { it.item.id == id }) groups[i] = g.copy(files = g.files.map { if (it.item.id == id) change(it) else it })
        }
    }

    fun toggle(id: String) = updateFile(id) { it.copy(checked = !it.checked) }

    private fun select(keep: (Group) -> String?) {
        val next = groups.map { g ->
            val k = keep(g)
            g.copy(files = g.files.map { it.copy(checked = k != null && !it.done && it.item.id != k) })
        }
        groups.clear()
        groups.addAll(next)
    }

    fun selectAllButRecommended() = select { it.keepId }
    fun selectAllButLargest() = select { g -> g.files.maxBy { it.item.size }.item.id }
    fun clearSelection() = select { null }

    fun requestRemove(trash: Boolean) {
        if (hub.busy) return
        val selected = groups.flatMap { g -> g.files.filter { it.checked && !it.done } }
        if (selected.isEmpty()) return
        val emptied = groups.filter { g -> g.files.any { it.checked && !it.done } && g.files.all { it.checked || it.done } }
        var message = hub.vm.str(if (trash) R.string.aihub_dup_confirm_trash else R.string.aihub_dup_confirm_move, selected.size)
        if (emptied.isNotEmpty()) {
            message = hub.vm.str(R.string.aihub_dup_warn_emptied, emptied.size, emptied.take(5).joinToString("\n") { "• ${it.title}" }) +
                "\n\n" + message
        }
        val origin = groupsOriginId
        hub.confirm = HubConfirm(message) { remove(origin, selected, trash) }
    }

    private fun remove(originId: String, selected: List<DupFile>, trash: Boolean) = hub.launchJob(writes = true) {
        var ok = 0
        var failed = 0
        val folderId = if (trash) "" else hub.ensureChildFolder(originId, DUP_FOLDER_NAME)
        for ((i, file) in selected.withIndex()) {
            if (hub.cancelRequested) break
            if (i > 0) delay(PIKPAK_SAFE_DELAY_MS)
            hub.report(R.string.aihub_dup_removing, i + 1, selected.size, file.item.name)
            hub.percent(i + 1, selected.size)
            try {
                if (trash) PikPakClient.trashFiles(listOf(file.item.id), hub.vm.pikpakCreds, hub.vm::applyPikPakSession)
                else PikPakClient.moveFiles(listOf(file.item.id), folderId, hub.vm.pikpakCreds, hub.vm::applyPikPakSession)
                updateFile(file.item.id) { it.copy(done = true, checked = false, error = "") }
                ok++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed++
                updateFile(file.item.id) { it.copy(error = e.message.orEmpty()) }
            }
        }
        hub.report(R.string.aihub_dup_removed, ok, failed)
        if (ok > 0) hub.refreshBrowser()
    }

    /* ---------------- bandingkan folder ---------------- */

    fun scanCompare() {
        val origin = hub.folderId
        val target = subfolders.firstOrNull { it.id == targetId } ?: return
        val sources = subfolders.filter { it.id in sourceIds && it.id != target.id }
        if (sources.isEmpty()) return
        hub.launchJob {
            val targetListing = listFiles(target.id, target.name, targetRecursive)
            val targetVideos = targetListing.files.filter { it.item.isVideo }.distinctBy { it.item.id }
            val targetIds = targetVideos.mapTo(HashSet()) { it.item.id }
            var failedFolders = targetListing.failed
            val sourceVideos = mutableListOf<Found>()
            for (source in sources) {
                val listing = listFiles(source.id, source.name, sourceRecursive)
                failedFolders += listing.failed
                // File yang juga bagian Folder Utama tidak boleh ikut dibersihkan
                sourceVideos.addAll(listing.files.filter { it.item.isVideo && it.item.id !in targetIds })
            }
            val uniqueSources = sourceVideos.distinctBy { it.item.id }
            if (uniqueSources.isEmpty()) {
                hub.report(R.string.aihub_cmp_no_source)
                return@launchJob
            }
            val records = cache.load()
            val prints = computePrints(targetVideos + uniqueSources, records)
            val targetHashed = prints.hashed.filter { it.file.item.id in targetIds }
            val sourceHashed = prints.hashed.filter { it.file.item.id !in targetIds }

            hub.report(R.string.aihub_dup_comparing, sourceHashed.size)
            hub.progress = null
            val candidates = withContext(Dispatchers.Default) {
                sourceHashed.associate { s ->
                    ensureActive()
                    s.file.item.id to targetHashed.mapNotNull { t ->
                        VisualFingerprint.match(s.print, t.print, NEAR_MIN_PCT)?.let { t to it }
                    }.sortedWith(
                        compareByDescending<Pair<Hashed, VisualFingerprint.Score>> { it.second.combined }
                            .thenByDescending { it.second.ncc }
                            .thenByDescending { it.first.file.item.size }
                    )
                }
            }
            val useDuration = compareMatchDuration
            if (useDuration) {
                fillDurations(
                    sourceHashed.flatMap { s ->
                        val c = candidates[s.file.item.id].orEmpty()
                        if (c.isEmpty()) emptyList() else c.map { it.first } + s
                    },
                    records
                )
            }

            val minPct = compareThreshold
            val noThumb = prints.failed.mapTo(HashSet()) { it.item.id }
            val hashedById = sourceHashed.associateBy { it.file.item.id }
            val result = LinkedHashMap<String, CompareRow>()
            for (video in uniqueSources) {
                val id = video.item.id
                if (id in noThumb) {
                    result[id] = CompareRow(video.item, video.path, CompareStatus.NO_THUMB)
                    continue
                }
                val all = candidates[id].orEmpty()
                val valid = all.firstOrNull { !useDuration || !durationDiffers(video.item, it.first.file.item) }
                val shown = valid ?: all.firstOrNull()
                val status = when {
                    valid == null -> CompareStatus.NEW
                    valid.second.combinedPct >= minPct -> CompareStatus.EXISTS
                    else -> CompareStatus.NEAR
                }
                result[id] = CompareRow(
                    video.item, video.path, status,
                    matchName = shown?.first?.file?.let { "${it.path} / ${it.item.name}" }.orEmpty(),
                    score = shown?.second,
                    durationMismatch = valid == null && shown != null,
                    checked = status == CompareStatus.NEW
                )
            }

            // Video baru yang kembar antar-sumber: hanya yang terbesar tetap dicentang
            val fresh = result.values.filter { it.status == CompareStatus.NEW }.mapNotNull { hashedById[it.item.id] }
            val pairs = allPairs(fresh, minPct)
            if (useDuration) fillDurations(pairs.flatMap { listOf(fresh[it.i], fresh[it.j]) }, records)
            val validPairs = pairs.filter { !useDuration || !durationDiffers(fresh[it.i].file.item, fresh[it.j].file.item) }
            clusters(fresh.size, validPairs).forEach { members ->
                val keep = members.maxBy { fresh[it].file.item.size }
                members.filter { it != keep }.forEach { idx ->
                    val id = fresh[idx].file.item.id
                    result[id] = result.getValue(id).copy(
                        status = CompareStatus.SOURCE_DUP,
                        checked = false,
                        matchName = fresh[keep].file.let { "${it.path} / ${it.item.name}" },
                        score = null,
                        durationMismatch = false
                    )
                }
            }

            rows.clear()
            rows.addAll(result.values.sortedWith(compareBy<CompareRow> { it.status.ordinal }.thenBy { it.item.name.lowercase(Locale.ROOT) }))
            compareOriginId = origin
            scannedTargetId = target.id
            scannedTargetName = target.name
            compareSummary = hub.vm.str(
                R.string.aihub_cmp_summary,
                uniqueSources.size, targetVideos.size, prints.failed.size, prints.blank.size, failedFolders
            )
            hub.report(
                R.string.aihub_cmp_done,
                rows.count { it.status == CompareStatus.NEW },
                rows.count { it.status == CompareStatus.NEAR },
                rows.count { it.status == CompareStatus.EXISTS }
            )
        }
    }

    private fun updateRow(ids: Set<String>, change: (CompareRow) -> CompareRow) {
        rows.indices.forEach { if (rows[it].item.id in ids) rows[it] = change(rows[it]) }
    }

    fun toggleRow(id: String) = updateRow(setOf(id)) { it.copy(checked = !it.checked) }

    fun requestMoveNew() {
        if (hub.busy) return
        val selected = movableRows
        val name = SmartRenamer.sanitize(destName)
        if (selected.isEmpty() || scannedTargetId.isBlank() || name.isBlank()) return
        val target = scannedTargetId
        val path = "$scannedTargetName / $name"
        hub.confirm = HubConfirm(hub.vm.str(R.string.aihub_cmp_confirm_move, selected.size, path)) {
            moveRows(selected.map { it.item.id }, path) { hub.ensureChildFolder(target, name) }
        }
    }

    fun requestClean(trash: Boolean) {
        if (hub.busy) return
        val selected = cleanRows.map { it.item.id }
        if (selected.isEmpty()) return
        val origin = compareOriginId
        val message = hub.vm.str(if (trash) R.string.aihub_dup_confirm_trash else R.string.aihub_dup_confirm_move, selected.size)
        hub.confirm = HubConfirm(message) {
            if (trash) trashRows(selected)
            else moveRows(selected, DUP_FOLDER_NAME) { hub.ensureChildFolder(origin, DUP_FOLDER_NAME) }
        }
    }

    private fun moveRows(ids: List<String>, label: String, destination: suspend () -> String) = hub.launchJob(writes = true) {
        var ok = 0
        var error = ""
        try {
            val folder = destination()
            hub.moveInBatches(ids, folder) { batch ->
                ok += batch.size
                val note = hub.vm.str(R.string.aihub_cmp_moved_to, label)
                updateRow(batch) { it.copy(doneNote = note, checked = false, error = "") }
                hub.report(R.string.aihub_cmp_progress, ok, ids.size)
                hub.percent(ok, ids.size)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message.orEmpty()
            updateRow(ids.toSet()) { if (it.done) it else it.copy(error = error) }
        }
        if (ok > 0) hub.refreshBrowser()
        if (error.isNotEmpty()) throw IllegalStateException(error)
        hub.report(R.string.aihub_dup_removed, ok, 0)
    }

    private fun trashRows(ids: List<String>) = hub.launchJob(writes = true) {
        var ok = 0
        var failed = 0
        val note = hub.vm.str(R.string.aihub_cmp_trashed)
        for ((i, chunk) in ids.chunked(50).withIndex()) {
            if (hub.cancelRequested) break
            if (i > 0) delay(PIKPAK_SAFE_DELAY_MS)
            try {
                PikPakClient.trashFiles(chunk, hub.vm.pikpakCreds, hub.vm::applyPikPakSession)
                ok += chunk.size
                updateRow(chunk.toSet()) { it.copy(doneNote = note, checked = false, error = "") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed += chunk.size
                updateRow(chunk.toSet()) { it.copy(error = e.message.orEmpty()) }
            }
            hub.report(R.string.aihub_cmp_progress, ok, ids.size)
            hub.percent(ok + failed, ids.size)
        }
        hub.report(R.string.aihub_dup_removed, ok, failed)
        if (ok > 0) hub.refreshBrowser()
    }
}
