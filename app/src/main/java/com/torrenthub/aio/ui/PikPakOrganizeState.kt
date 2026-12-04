package com.torrenthub.aio.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.torrenthub.aio.R
import com.torrenthub.aio.data.AiChatClient
import com.torrenthub.aio.model.PikPakDriveItem
import com.torrenthub.aio.util.Formatters
import com.torrenthub.aio.util.SmartRenamer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

private const val ORG_BATCH_SIZE = 60
private const val ORG_FALLBACK_FOLDER = "Lainnya (Belum Dikelompokkan)"

class PikPakOrganizeState(private val hub: PikPakAiHub) {
    data class OrgFile(val item: PikPakDriveItem, val checked: Boolean = true, val done: Boolean = false)

    data class Group(
        val uid: Int,
        val name: String,
        val reason: String,
        val files: List<OrgFile>,
        val error: String = ""
    )

    /** Kriteria pengelompokan: label UI dan teks yang dikirim ke AI. */
    val modes = listOf(
        R.string.aihub_org_mode_code to "Kode Seri / Studio (mis. SSIS, MIDV, FC2-PPV, dll.)",
        R.string.aihub_org_mode_cast to "Nama Pemeran / Aktris",
        R.string.aihub_org_mode_category to "Kategori / Genre / Jenis File",
        R.string.aihub_org_mode_custom to "Kustom sesuai instruksi pengguna"
    )
    var modeIndex by mutableIntStateOf(0)
    var notes by mutableStateOf("")

    val groups = mutableStateListOf<Group>()
    var originId by mutableStateOf("")
        private set
    var originName by mutableStateOf("")
        private set
    private var nextUid = 1

    val selectedCount: Int get() = groups.sumOf { g -> g.files.count { it.checked && !it.done } }

    fun reset() {
        groups.clear()
        originId = ""
        originName = ""
    }

    private fun update(uid: Int, change: (Group) -> Group) {
        val i = groups.indexOfFirst { it.uid == uid }
        if (i >= 0) groups[i] = change(groups[i])
    }

    fun renameGroup(uid: Int, name: String) = update(uid) { it.copy(name = name) }

    fun toggleFile(uid: Int, fileId: String) = update(uid) { g ->
        g.copy(files = g.files.map { if (it.item.id == fileId) it.copy(checked = !it.checked) else it })
    }

    fun toggleGroup(uid: Int) = update(uid) { g ->
        val all = g.files.filter { !it.done }.all { it.checked }
        g.copy(files = g.files.map { if (it.done) it else it.copy(checked = !all) })
    }

    private fun removeEmpty() {
        groups.removeAll { it.files.isEmpty() }
    }

    fun moveFile(fromUid: Int, fileId: String, toUid: Int) {
        val file = groups.firstOrNull { it.uid == fromUid }?.files?.firstOrNull { it.item.id == fileId } ?: return
        if (fromUid == toUid) return
        update(fromUid) { g -> g.copy(files = g.files.filter { it.item.id != fileId }) }
        update(toUid) { it.copy(files = it.files + file.copy(checked = true)) }
        removeEmpty()
    }

    fun moveFileToNewGroup(fromUid: Int, fileId: String, rawName: String) {
        val name = SmartRenamer.sanitize(rawName)
        if (name.isBlank()) return
        val existing = groups.firstOrNull { sameName(it.name, name) }
        if (existing != null) {
            moveFile(fromUid, fileId, existing.uid)
            return
        }
        val uid = nextUid++
        groups.add(Group(uid, name, "", emptyList()))
        moveFile(fromUid, fileId, uid)
    }

    fun mergeGroups(fromUid: Int, toUid: Int) {
        val source = groups.firstOrNull { it.uid == fromUid } ?: return
        if (fromUid == toUid) return
        update(toUid) { it.copy(files = it.files + source.files) }
        groups.removeAll { it.uid == fromUid }
    }

    fun analyze() {
        val folder = hub.folderId
        val folderName = hub.folderName
        hub.launchJob {
            val cfg = hub.aiConfig()
            hub.report(R.string.aihub_listing)
            val items = hub.listFolder(folder)
            val files = items.filter { !it.isFolder }
            if (files.isEmpty()) {
                hub.report(R.string.aihub_org_no_file)
                return@launchJob
            }
            val existing = LinkedHashMap<String, String>()
            items.filter { it.isFolder && it.name.isNotBlank() }.forEach {
                existing.putIfAbsent(it.name.trim().lowercase(Locale.ROOT), it.name.trim())
            }

            val system = "Kamu adalah asisten organizer file PikPak Cloud Drive.\n" +
                "Kelompokkan daftar file dalam array \"files\" ke dalam folder tujuan berdasarkan: ${modes[modeIndex].second}.\n" +
                (if (notes.isNotBlank()) "Instruksi tambahan: ${notes.trim()}\n" else "") +
                "ATURAN KETAT:\n" +
                "1. Jika sebuah file cocok dengan folder di \"existingFolders\", WAJIB gunakan nama folder yang persis sama agar tidak membuat folder duplikat.\n" +
                "2. Jika \"plannedFolders\" disediakan (dari batch sebelumnya), gunakan nama folder yang konsisten bila cocok.\n" +
                "3. Video dan subtitle (.srt/.ass/.vtt) yang merujuk judul/kode sama WAJIB masuk ke folder yang sama.\n" +
                "4. Nama folder harus rapi, singkat, dan tanpa karakter ilegal (\\ / : * ? \" < > |).\n" +
                "5. SETIAP file dalam input \"files\" WAJIB dimasukkan ke salah satu grup.\n" +
                "6. Kembalikan HANYA JSON objek: {\"groups\":[{\"folderName\":\"Nama Folder\",\"reason\":\"alasan singkat\",\"fileIds\":[\"id1\",\"id2\"]}]}"

            val merged = LinkedHashMap<String, Group>()
            val assigned = HashSet<String>()
            val batches = files.chunked(ORG_BATCH_SIZE)
            var done = 0
            fun publish() {
                groups.clear()
                groups.addAll(merged.values.sortedWith(compareBy<Group> { it.name == ORG_FALLBACK_FOLDER }
                    .thenBy { it.name.lowercase(Locale.ROOT) }))
                originId = folder
                originName = folderName
            }
            batches.forEachIndexed { b, batch ->
                hub.report(R.string.aihub_batch, b + 1, batches.size, done + batch.size, files.size)
                hub.percent(done, files.size)
                val payload = JSONObject().put("existingFolders", JSONArray(existing.values.take(500)))
                payload.put("files", JSONArray().apply {
                    batch.forEach { put(JSONObject().put("id", it.id).put("name", it.name).put("size", Formatters.formatBytes(it.size))) }
                })
                val planned = merged.filterKeys { it !in existing }.values.map { it.name }
                if (planned.isNotEmpty()) payload.put("plannedFolders", JSONArray(planned.take(300)))

                suspend fun ask() = AiChatClient.parseObjectList(
                    AiChatClient.complete(cfg, system, payload.toString(), jsonMode = true, temperature = 0.25),
                    "groups"
                )
                val answer = try {
                    ask()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (AiChatClient.isFatal(e)) throw e
                    delay(2000)
                    ask()
                }

                val byId = batch.associateBy { it.id }
                answer.forEach { g ->
                    var name = SmartRenamer.sanitize(g.optString("folderName").ifBlank { g.optString("folder") }.ifBlank { g.optString("name") })
                    if (name.isBlank()) return@forEach
                    val key = name.lowercase(Locale.ROOT)
                    name = existing[key] ?: name
                    val ids = g.optJSONArray("fileIds") ?: return@forEach
                    val picked = (0 until ids.length()).mapNotNull { byId[ids.optString(it)] }
                        .filter { assigned.add(it.id) }
                        .map { OrgFile(it) }
                    if (picked.isEmpty()) return@forEach
                    val current = merged[key]
                    merged[key] = current?.copy(files = current.files + picked)
                        ?: Group(nextUid++, name, g.optString("reason"), picked)
                }
                // File yang terlewat AI masuk "Lainnya" tanpa centang
                val missed = batch.filter { assigned.add(it.id) }.map { OrgFile(it, checked = false) }
                if (missed.isNotEmpty()) {
                    val key = ORG_FALLBACK_FOLDER.lowercase(Locale.ROOT)
                    val current = merged[key]
                    merged[key] = current?.copy(files = current.files + missed)
                        ?: Group(nextUid++, ORG_FALLBACK_FOLDER, hub.vm.str(R.string.aihub_org_fallback_reason), missed)
                }
                done += batch.size
                publish()
                if (b < batches.lastIndex) delay(250)
            }
            hub.report(R.string.aihub_org_done, groups.size, files.size)
        }
    }

    private fun plan(): List<Group> = groups.filter { g ->
        SmartRenamer.sanitize(g.name).isNotBlank() && g.files.any { it.checked && !it.done }
    }

    fun requestApply() {
        if (hub.busy || originId != hub.folderId) return
        val active = plan()
        if (active.isEmpty()) return
        val total = active.sumOf { g -> g.files.count { it.checked && !it.done } }
        hub.confirm = HubConfirm(hub.vm.str(R.string.aihub_org_confirm, active.size, total)) { apply(originId, active) }
    }

    private fun apply(parentId: String, active: List<Group>) = hub.launchJob(writes = true) {
        var moved = 0
        var failedGroups = 0
        hub.report(R.string.aihub_listing)
        val dirs = HashMap<String, String>()
        hub.listFolder(parentId).filter { it.isFolder }.forEach { dirs.putIfAbsent(it.name.trim().lowercase(Locale.ROOT), it.id) }
        for ((i, group) in active.withIndex()) {
            if (hub.cancelRequested) break
            if (i > 0) delay(PIKPAK_SAFE_DELAY_MS)
            val name = SmartRenamer.sanitize(group.name)
            val ids = group.files.filter { it.checked && !it.done }.map { it.item.id }
            hub.report(R.string.aihub_org_applying, i + 1, active.size, name)
            hub.percent(i + 1, active.size)
            try {
                val key = name.lowercase(Locale.ROOT)
                val target = dirs[key] ?: hub.ensureChildFolder(parentId, name).also { dirs[key] = it }
                hub.moveInBatches(ids, target) { batch ->
                    moved += batch.size
                    update(group.uid) { g ->
                        g.copy(files = g.files.map { if (it.item.id in batch) it.copy(done = true, checked = false) else it }, error = "")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failedGroups++
                update(group.uid) { it.copy(error = e.message.orEmpty()) }
            }
        }
        hub.report(R.string.aihub_org_applied, moved, failedGroups)
        if (moved > 0) hub.refreshBrowser()
    }
}
