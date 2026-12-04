package com.torrenthub.aio.ui

import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.torrenthub.aio.R
import com.torrenthub.aio.data.AiChatClient
import com.torrenthub.aio.data.PikPakClient
import com.torrenthub.aio.model.PikPakDriveItem
import com.torrenthub.aio.util.SmartRenamer
import com.torrenthub.aio.util.SmartRenamer.Row
import com.torrenthub.aio.util.SmartRenamer.RowStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

class PikPakRenamerState(private val hub: PikPakAiHub, private val prefs: SharedPreferences) {
    data class Rename(val id: String, val from: String, val to: String)

    val rows = mutableStateListOf<Row>()
    var originId by mutableStateOf("")
        private set
    var originName by mutableStateOf("")
        private set
    private var folderItems: List<PikPakDriveItem> = emptyList()
    /** Preset, bahasa, dan instruksi analisis terakhir; hasil dari pengaturan lain tidak dipakai ulang. */
    private var analyzedWith = ""
    val undoStack = mutableStateListOf<List<Rename>>()

    var preset by mutableStateOf(prefs.getString("preset", null) ?: SmartRenamer.SERIES_PRESET)
        private set
    var notes by mutableStateOf("")
    var skipClean by mutableStateOf(true)
    var showFullId by mutableStateOf(false)

    val applicableCount: Int get() = rows.count { it.applicable }
    val retryCount: Int
        get() = rows.count { !it.isSubtitle && (it.status == RowStatus.ERROR || (it.status == RowStatus.PENDING && !it.changed)) }

    fun selectPreset(value: String) {
        preset = value
        prefs.edit().putString("preset", value).apply()
    }

    fun reset() {
        rows.clear()
        undoStack.clear()
        folderItems = emptyList()
        analyzedWith = ""
        originId = ""
        originName = ""
    }

    private fun publish(newRows: List<Row>) {
        rows.clear()
        rows.addAll(newRows)
    }

    private fun update(id: String, change: (Row) -> Row) {
        val index = rows.indexOfFirst { it.id == id }
        if (index >= 0) rows[index] = change(rows[index])
    }

    fun toggle(id: String) = update(id) { it.copy(checked = !it.checked) }

    fun setAll(checked: Boolean) = publish(rows.map { it.copy(checked = checked && it.changed && it.status != RowStatus.DONE) })

    /** Edit manual; nama subtitle pasangan ikut diselaraskan. */
    fun editName(id: String, value: String) {
        update(id) { it.copy(newName = value, checked = value.isNotBlank() && value != it.oldName, status = RowStatus.PENDING, error = "") }
        val video = rows.firstOrNull { it.id == id && !it.isSubtitle } ?: return
        val base = SmartRenamer.splitExt(value).first
        publish(rows.map {
            if (it.parentVideoId != video.id || it.status == RowStatus.DONE) it
            else {
                val synced = SmartRenamer.sanitize(base + it.subSuffix) + SmartRenamer.splitExt(it.oldName).second
                it.copy(newName = synced, checked = synced != it.oldName)
            }
        })
    }

    fun scan() {
        val folder = hub.folderId
        val name = hub.folderName
        hub.launchJob {
            hub.report(R.string.aihub_listing)
            val items = hub.listFolder(folder)
            val collected = SmartRenamer.collect(items)
            folderItems = items
            originId = folder
            originName = name
            publish(SmartRenamer.scanRows(collected))
            if (collected.videos.isEmpty()) hub.report(R.string.aihub_ren_no_video)
            else hub.report(R.string.aihub_ren_scanned, collected.videos.size, collected.pairedCount)
        }
    }

    private class BatchResult(val answers: List<JSONObject>?, val error: Exception?)

    private suspend fun runBatch(
        cfg: AiChatClient.Config,
        prompt: String,
        payload: String,
        skipRetryOnRefusal: Boolean
    ): BatchResult {
        var last: Exception? = null
        for (attempt in 1..2) {
            try {
                val raw = AiChatClient.complete(cfg, prompt, payload, jsonMode = false, temperature = 0.2)
                val list = AiChatClient.parseObjectList(raw, "items", "files")
                if (list.isEmpty()) throw AiChatClient.AiException(hub.vm.str(R.string.aihub_err_empty_ai))
                return BatchResult(list, null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (AiChatClient.isFatal(e)) throw e
                last = e
                if (skipRetryOnRefusal && AiChatClient.isRefusal(e.message)) break
                if (attempt == 1) delay(2000)
            }
        }
        return BatchResult(null, last)
    }

    fun analyze(retryOnly: Boolean) {
        val folder = hub.folderId
        val name = hub.folderName
        hub.launchJob {
            val primary = hub.aiConfig()
            val fallback = hub.fallbackModel.trim().takeIf { it.isNotEmpty() && it != primary.model }?.let { hub.aiConfig(it) }
            val activePreset = preset
            val series = activePreset == SmartRenamer.SERIES_PRESET
            val lang = hub.outputLanguage
            val userNotes = notes.trim()
            val settingsKey = "$activePreset|${lang.code}|$userNotes"
            val sameSettings = analyzedWith.isEmpty() || settingsKey == analyzedWith
            val sameFolder = folder == originId

            val items = if (retryOnly && sameFolder && folderItems.isNotEmpty()) folderItems else {
                hub.report(R.string.aihub_listing)
                hub.listFolder(folder)
            }
            val collected = SmartRenamer.collect(items)
            if (collected.videos.isEmpty()) {
                hub.report(R.string.aihub_ren_no_video)
                return@launchJob
            }
            val previous = if (sameFolder) rows.filter { !it.isSubtitle }.associateBy { it.id } else emptyMap()

            val preserved = mutableListOf<SmartRenamer.Entry>()
            val targets = mutableListOf<PikPakDriveItem>()
            for (v in collected.videos) {
                val prev = previous[v.id]
                val done = prev?.status == RowStatus.DONE
                val ready = prev != null && prev.status == RowStatus.PENDING && prev.changed && prev.oldName == v.name
                when {
                    prev != null && ((done && (retryOnly || skipClean)) || (ready && (retryOnly || (skipClean && sameSettings)))) -> preserved.add(
                        SmartRenamer.Entry(
                            v, prev.newName, prev.rawName, prev.fullId, prev.seriesKey, prev.seriesSize,
                            prev.status, prev.error, prev.checked
                        )
                    )
                    // Instruksi kustom bisa meminta apa saja, jadi tidak ada nama yang dianggap sudah rapi
                    !retryOnly && skipClean && activePreset != SmartRenamer.CUSTOM_PRESET &&
                        SmartRenamer.isAlreadyClean(v.name, lang) -> preserved.add(
                        SmartRenamer.Entry(
                            v, v.name, prev?.rawName ?: v.name, prev?.fullId.orEmpty(),
                            SmartRenamer.seriesKeyOf(SmartRenamer.cleanSeriesTitle(v.name)), checked = false
                        )
                    )
                    else -> targets.add(v)
                }
            }
            if (targets.isEmpty()) {
                hub.report(if (retryOnly) R.string.aihub_ren_nothing_retry else R.string.aihub_ren_all_clean)
                return@launchJob
            }

            val hints = LinkedHashMap<String, String>()
            if (series) preserved.filter { SmartRenamer.isSeriesMember(it) }.forEach {
                val title = SmartRenamer.cleanSeriesTitle(it.newName)
                if (title.isNotBlank()) hints.putIfAbsent(SmartRenamer.seriesKeyOf(title), title)
            }

            val batches = SmartRenamer.preGroup(targets)
            val indexById = targets.withIndex().associate { (i, v) -> v.id to i }
            val answers = HashMap<Int, JSONObject>()
            val errors = HashMap<Int, String>()
            var failedBatches = 0
            var consecutive = 0
            var fallbackUsed = 0
            var done = 0

            batches.forEachIndexed { b, batch ->
                hub.report(R.string.aihub_batch, b + 1, batches.size, done + batch.size, targets.size)
                hub.percent(done, targets.size)
                val payload = JSONArray()
                batch.forEach { payload.put(JSONObject().put("i", indexById.getValue(it.id) + 1).put("name", it.name)) }
                val prompt = SmartRenamer.buildPrompt(activePreset, userNotes, hints.values.toList(), lang)

                var result = runBatch(primary, prompt, payload.toString(), fallback != null)
                if (result.answers == null && fallback != null) {
                    hub.report(R.string.aihub_ren_fallback, b + 1, fallback.model)
                    result = runBatch(fallback, prompt, payload.toString(), false)
                    if (result.answers != null) fallbackUsed++
                }
                val list = result.answers
                if (list != null) {
                    consecutive = 0
                    val titles = HashMap<String, Int>()
                    list.forEach { obj ->
                        val i = obj.optInt("i", obj.optInt("index", obj.optInt("id", 0)))
                        // Jawaban untuk indeks di luar batch ini diabaikan
                        if (batch.none { indexById[it.id] == i - 1 }) return@forEach
                        answers[i - 1] = obj
                        if (series) {
                            val title = SmartRenamer.cleanSeriesTitle(obj.optString("title"))
                            val key = SmartRenamer.seriesKeyOf(obj.optString("seriesKey").ifBlank { title })
                            if (title.isNotBlank() && key.isNotBlank()) {
                                val count = titles.merge(key, 1, Int::plus) ?: 1
                                if (count >= 2 || obj.optString("partLabel").isNotBlank()) hints.putIfAbsent(key, title)
                            }
                        }
                    }
                } else {
                    failedBatches++
                    consecutive++
                    val message = result.error?.message ?: "?"
                    batch.forEach { errors[indexById.getValue(it.id)] = message }
                    if (batches.size == 1 || (consecutive >= 2 && answers.isEmpty())) {
                        throw IllegalStateException(message)
                    }
                }
                done += batch.size
                if (b < batches.lastIndex) delay(300)
            }
            if (answers.isEmpty() && preserved.isEmpty()) {
                throw IllegalStateException(errors.values.firstOrNull() ?: hub.vm.str(R.string.aihub_err_empty_ai))
            }

            val cmp = SmartRenamer.nameComparator()
            val entries = (preserved + SmartRenamer.resolve(
                activePreset, targets, answers, errors, hub.vm.str(R.string.aihub_err_no_answer), lang
            )).sortedWith { a, b -> cmp.compare(a.newName, b.newName) }
            folderItems = items
            originId = folder
            originName = name
            analyzedWith = settingsKey
            publish(SmartRenamer.enforceUnique(SmartRenamer.buildRows(entries, collected), items))
            if (failedBatches > 0) {
                hub.report(R.string.aihub_ren_partial, batches.size - failedBatches, batches.size, errors.values.first())
            } else {
                hub.report(R.string.aihub_ren_done, targets.size, batches.size, fallbackUsed, preserved.size)
            }
        }
    }

    fun requestApply() {
        if (hub.busy || originId != hub.folderId) return
        // Rapikan nama hasil edit manual: paksa ekstensi asli dan cegah kembar
        val selectedIds = rows.filter { it.applicable }.mapTo(HashSet()) { it.id }
        val used = folderItems.filter { it.id !in selectedIds }.mapTo(HashSet()) { it.name.lowercase(Locale.ROOT) }
        publish(rows.map { row ->
            if (row.id !in selectedIds) return@map row
            val ext = SmartRenamer.splitExt(row.oldName).second
            val clean = SmartRenamer.withExt(row.newName, ext)
            val base = clean.dropLast(ext.length)
            if (base.isBlank()) return@map row.copy(newName = row.oldName, checked = false)
            var candidate = clean
            var n = 2
            while (!used.add(candidate.lowercase(Locale.ROOT))) candidate = "$base (${n++})$ext"
            row.copy(newName = candidate, checked = candidate != row.oldName)
        })
        val selected = rows.filter { it.applicable }
        if (selected.isEmpty()) return
        val subs = selected.count { it.isSubtitle }
        hub.confirm = HubConfirm(hub.vm.str(R.string.aihub_ren_confirm, selected.size - subs, subs)) { apply(selected) }
    }

    private fun apply(selected: List<Row>) = hub.launchJob(writes = true) {
        val history = mutableListOf<Rename>()
        var failed = 0
        try {
            for ((i, row) in selected.withIndex()) {
                if (hub.cancelRequested) break
                if (i > 0) delay(PIKPAK_SAFE_DELAY_MS)
                hub.report(R.string.aihub_ren_applying, i + 1, selected.size, row.newName)
                hub.percent(i + 1, selected.size)
                try {
                    PikPakClient.renameFile(row.id, row.newName, hub.vm.pikpakCreds, hub.vm::applyPikPakSession)
                    history.add(Rename(row.id, row.oldName, row.newName))
                    setName(row.id, row.newName)
                    update(row.id) { it.copy(oldName = row.newName, checked = false, status = RowStatus.DONE, error = "") }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed++
                    update(row.id) { it.copy(status = RowStatus.ERROR, error = e.message.orEmpty()) }
                }
            }
        } finally {
            if (history.isNotEmpty()) undoStack.add(history)
        }
        hub.report(R.string.aihub_ren_applied, history.size, failed)
        if (history.isNotEmpty()) hub.refreshBrowser()
    }

    private fun setName(id: String, name: String) {
        folderItems = folderItems.map { if (it.id == id) it.copy(name = name) else it }
        update(id) { it.copy(item = it.item.copy(name = name)) }
    }

    fun requestUndo() {
        val last = undoStack.lastOrNull() ?: return
        if (hub.busy) return
        hub.confirm = HubConfirm(hub.vm.str(R.string.aihub_ren_undo_confirm, last.size)) { undo(last) }
    }

    private fun undo(batch: List<Rename>) = hub.launchJob(writes = true) {
        val pending = batch.asReversed().toMutableList()
        val failed = mutableListOf<Rename>()
        var ok = 0
        val total = pending.size
        try {
            while (pending.isNotEmpty() && !hub.cancelRequested) {
                val step = pending.first()
                if (pending.size < total) delay(PIKPAK_SAFE_DELAY_MS)
                hub.report(R.string.aihub_ren_applying, total - pending.size + 1, total, step.from)
                hub.percent(total - pending.size + 1, total)
                try {
                    PikPakClient.renameFile(step.id, step.from, hub.vm.pikpakCreds, hub.vm::applyPikPakSession)
                    setName(step.id, step.from)
                    update(step.id) { it.copy(oldName = step.from, newName = step.to, checked = true, status = RowStatus.REVERTED, error = "") }
                    ok++
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed.add(step)
                    update(step.id) { it.copy(status = RowStatus.ERROR, error = e.message.orEmpty()) }
                }
                pending.removeAt(0)
            }
        } finally {
            // Yang gagal atau belum sempat dikembalikan tetap bisa di-undo lagi
            undoStack.remove(batch)
            val remaining = (failed + pending).asReversed()
            if (remaining.isNotEmpty()) undoStack.add(remaining.toList())
        }
        hub.report(R.string.aihub_ren_undone, ok, failed.size)
        if (ok > 0) hub.refreshBrowser()
    }
}
