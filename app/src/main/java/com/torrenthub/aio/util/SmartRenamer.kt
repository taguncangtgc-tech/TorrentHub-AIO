package com.torrenthub.aio.util

import com.torrenthub.aio.model.PikPakDriveItem
import org.json.JSONObject
import java.text.Collator
import java.text.Normalizer
import java.util.Locale

/** Logika murni Smart Renamer (port dari modul AI Hub userscript PikPak AIO). */
object SmartRenamer {
    const val BATCH_MAX = 36

    enum class RowStatus { PENDING, DONE, ERROR, REVERTED }

    data class Row(
        val item: PikPakDriveItem,
        val oldName: String,
        val newName: String,
        val parentVideoId: String = "",
        val subSuffix: String = "",
        val seriesKey: String = "",
        val seriesSize: Int = 1,
        val rawName: String = oldName,
        val fullId: String = "",
        val checked: Boolean = false,
        val status: RowStatus = RowStatus.PENDING,
        val error: String = ""
    ) {
        val id: String get() = item.id
        val isSubtitle: Boolean get() = parentVideoId.isNotBlank()
        val changed: Boolean get() = newName.isNotBlank() && newName != oldName
        val applicable: Boolean get() = checked && changed && status != RowStatus.DONE
    }

    data class PairedSub(val file: PikPakDriveItem, val suffix: String)

    data class Collected(val videos: List<PikPakDriveItem>, val subs: Map<String, List<PairedSub>>) {
        val pairedCount: Int get() = subs.values.sumOf { it.size }
    }

    /** Hasil analisis satu video sebelum disusun menjadi baris tabel. */
    data class Entry(
        val video: PikPakDriveItem,
        val newName: String,
        val rawName: String = video.name,
        val fullId: String = "",
        val seriesKey: String = "",
        val seriesSize: Int = 1,
        val status: RowStatus = RowStatus.PENDING,
        val error: String = "",
        val checked: Boolean? = null
    )

    fun nameComparator(): Comparator<String> {
        val collator = Collator.getInstance(Locale("id")).apply { strength = Collator.PRIMARY }
        val chunk = Regex("\\d+|\\D+")
        return Comparator { a, b ->
            val x = chunk.findAll(a).map { it.value }.toList()
            val y = chunk.findAll(b).map { it.value }.toList()
            for (i in 0 until minOf(x.size, y.size)) {
                val p = x[i]
                val q = y[i]
                val c = if (p[0].isDigit() && q[0].isDigit()) {
                    val pn = p.trimStart('0')
                    val qn = q.trimStart('0')
                    if (pn.length != qn.length) pn.length - qn.length else pn.compareTo(qn)
                } else {
                    collator.compare(p, q)
                }
                if (c != 0) return@Comparator c
            }
            x.size - y.size
        }
    }

    fun sanitize(name: String): String = name
        .replace(Regex("[\\\\/:*?\"<>|\\x00-\\x1F]"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()
        .take(220)

    /** (nama dasar, ekstensi termasuk titik) */
    fun splitExt(name: String): Pair<String, String> {
        val s = name.trim()
        val dot = s.lastIndexOf('.')
        return if (dot > 0 && dot < s.length - 1 && s.length - dot <= 8) s.substring(0, dot) to s.substring(dot)
        else s to ""
    }

    /** Bersihkan nama usulan dan paksa ekstensi asli. */
    fun withExt(proposed: String, ext: String): String {
        val clean = sanitize(proposed)
        if (ext.isBlank() || clean.endsWith(ext, ignoreCase = true)) return clean
        val base = sanitize(splitExt(clean).first)
        return if (base.isBlank()) "" else base + ext
    }

    private val IGNORE_CODE_PREFIXES = setOf(
        "FULLHD", "H264", "H265", "X264", "X265", "1080P", "720P", "2160P", "480P",
        "PART", "DISC", "HEVC", "MPEG", "MP4", "MKV", "AVI", "MOV", "FHD", "UHD",
        "HDR", "SDR", "AAC", "DTS", "WEB", "RIP", "SRT", "ASS", "VTT"
    )

    fun extractStrictCode(fileName: String): String {
        val cleaned = fileName
            .replace(Regex("(?:\\.{2,}|…)+$"), "")
            .replace(Regex("\\.(?:mp4|mkv|avi|mov|wmv|flv|webm|m4v|ts|rmvb|srt|ass|ssa|vtt|sub|idx|zip|rar|7z|iso|nfo|txt|jpg|jpeg|png|webp)$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("^(?:\\s*(?:\\[[^\\]]{1,40}\\]|【[^】]{1,40}】|\\([^)]{1,40}\\)|[a-z0-9.-]+\\.[a-z]{2,6}\\s*[@_ -]+))+", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\b(?:19|20)\\d{2}[-/.]\\d{1,2}[-/.]\\d{1,2}\\b"), " ")
            .trim()
            .uppercase(Locale.ROOT)
        if (cleaned.isEmpty()) return ""
        Regex("\\b(?:FC2[-_\\s]?(?:PPV[-_\\s]?)?|PPV[-_\\s]?)(\\d{5,9})\\b").find(cleaned)
            ?.let { return "FC2-PPV-${it.groupValues[1]}" }
        Regex("\\b(\\d{6})[-_](\\d{2,3})\\b").find(cleaned)
            ?.let { return "${it.groupValues[1]}-${it.groupValues[2]}" }
        listOf(
            Regex("(?:^|[^A-Z0-9])([A-Z]{2,8})[-_\\s]?(\\d{2,6})(?=[^0-9]|$)"),
            Regex("(?:^|[^A-Z0-9])([A-Z]\\d[A-Z]{1,5}|\\d[A-Z]{2,6}|[A-Z]{1,3}\\d{1,2})[-_](\\d{2,6})(?=[^0-9]|$)")
        ).forEach { re ->
            re.findAll(cleaned).firstOrNull { it.groupValues[1] !in IGNORE_CODE_PREFIXES }
                ?.let { return "${it.groupValues[1]}-${it.groupValues[2]}" }
        }
        return ""
    }

    fun collect(items: List<PikPakDriveItem>): Collected {
        val videos = items.filter { it.isVideo }
        val subs = items.filter { it.isSubtitle }
        val paired = videos.associate { it.id to mutableListOf<PairedSub>() }
        val used = HashSet<String>()
        // Nama dasar sama persis dulu, baru yang berakhiran tag bahasa (Video.id.srt)
        for (v in videos) {
            val base = splitExt(v.name).first
            subs.filter { it.id !in used && splitExt(it.name).first.equals(base, ignoreCase = true) }.forEach {
                used.add(it.id)
                paired.getValue(v.id).add(PairedSub(it, ""))
            }
        }
        val langTail = Regex("^[a-z]{2,5}(?:[-_][a-z]{2,4})?$", RegexOption.IGNORE_CASE)
        for (v in videos) {
            val base = splitExt(v.name).first
            for (s in subs) {
                if (s.id in used) continue
                val sBase = splitExt(s.name).first
                if (sBase.length > base.length + 1 && sBase.startsWith("$base.", ignoreCase = true)) {
                    val tail = sBase.substring(base.length + 1)
                    if (langTail.matches(tail)) {
                        used.add(s.id)
                        paired.getValue(v.id).add(PairedSub(s, ".$tail"))
                    }
                }
            }
        }
        return Collected(videos, paired)
    }

    fun scanRows(collected: Collected): List<Row> {
        val cmp = nameComparator()
        return buildRows(
            collected.videos.sortedWith { a, b -> cmp.compare(a.name, b.name) }.map { Entry(it, it.name) },
            collected
        )
    }

    /** Setiap video langsung diikuti subtitle pasangannya, dengan nama yang diselaraskan. */
    fun buildRows(entries: List<Entry>, collected: Collected): List<Row> = buildList {
        for (e in entries) {
            val v = e.video
            val frozen = e.status == RowStatus.ERROR || e.status == RowStatus.DONE
            add(
                Row(
                    item = v,
                    oldName = v.name,
                    newName = e.newName,
                    seriesKey = e.seriesKey,
                    seriesSize = e.seriesSize,
                    rawName = e.rawName,
                    fullId = e.fullId,
                    checked = e.checked ?: (!frozen && e.newName != v.name),
                    status = e.status,
                    error = e.error
                )
            )
            val newBase = splitExt(e.newName).first
            collected.subs[v.id].orEmpty().forEach { (s, suffix) ->
                val synced = if (frozen) s.name else sanitize(newBase + suffix) + splitExt(s.name).second
                add(
                    Row(
                        item = s,
                        oldName = s.name,
                        newName = synced,
                        parentVideoId = v.id,
                        subSuffix = suffix,
                        seriesKey = e.seriesKey,
                        seriesSize = e.seriesSize,
                        checked = !frozen && synced != s.name,
                        status = e.status,
                        error = e.error
                    )
                )
            }
        }
    }

    private fun uniqueName(base: String, ext: String, used: MutableSet<String>): String {
        var candidate = base + ext
        var n = 2
        while (!used.add(candidate.lowercase(Locale.ROOT))) {
            candidate = "$base ($n)$ext"
            n++
        }
        return candidate
    }

    /** Cegah nama kembar antar baris rencana maupun terhadap file lain di folder. */
    fun enforceUnique(rows: List<Row>, folderItems: List<PikPakDriveItem>): List<Row> {
        val planned = rows.mapTo(HashSet()) { it.id }
        val used = HashSet<String>()
        folderItems.filter { it.id !in planned }.forEach { used.add(it.name.lowercase(Locale.ROOT)) }
        val out = rows.associateByTo(LinkedHashMap()) { it.id }
        rows.forEach {
            if (it.status == RowStatus.ERROR) {
                used.add(it.oldName.lowercase(Locale.ROOT))
                out[it.id] = it.copy(newName = it.oldName, checked = false)
            } else if (it.status == RowStatus.DONE) {
                used.add(it.newName.lowercase(Locale.ROOT))
                out[it.id] = it.copy(checked = false)
            }
        }
        rows.filter { !it.isSubtitle && it.status != RowStatus.ERROR && it.status != RowStatus.DONE }.forEach { v ->
            val ext = splitExt(v.oldName).second
            val base = sanitize(splitExt(v.newName.ifBlank { v.oldName }).first).ifBlank { splitExt(v.oldName).first }
            val name = uniqueName(base, ext, used)
            out[v.id] = v.copy(newName = name, checked = name != v.oldName)
            val finalBase = splitExt(name).first
            rows.filter { it.parentVideoId == v.id && it.status != RowStatus.ERROR && it.status != RowStatus.DONE }.forEach { s ->
                val sName = uniqueName(sanitize(finalBase + s.subSuffix), splitExt(s.oldName).second, used)
                out[s.id] = s.copy(newName = sName, checked = sName != s.oldName)
            }
        }
        return out.values.toList()
    }

    private val CJK_CLASS = "\\u3040-\\u30FF\\u3400-\\u4DBF\\u4E00-\\u9FFF\\uAC00-\\uD7AF"
    private val CJK_RE = Regex("[$CJK_CLASS]")
    private val SPAM_RE = Regex(
        "(?:https?://|www\\.|\\.[a-z]{2,5}\\b|【|】|\\[[^\\]]{2,}\\]|\\b(?:1080p|720p|2160p|480p|4k|fhd|uhd|x264|x265|h264|h265|hevc|uncensored|subbed|indosub|engsub)\\b|@|_|(?:^|[^a-z])(?:fc2|ppv)[-_]?\\d{4,})",
        RegexOption.IGNORE_CASE
    )
    private val ID_WORDS_RE = Regex(
        "\\b(yang|dan|di|ke|dari|untuk|dengan|pada|dalam|saat|malam|hari|cinta|istri|suami|kakak|adik|ibu|ayah|gadis|wanita|pria|teman|guru|siswa|bos|kantor|rumah|kamar|hotel|rahasia|terlarang|manis|hangat|indah|pertama|terakhir|bersama|sendiri|tanpa|oleh|karena|ketika|setelah|sebelum|bagian|awal|akhir|kencan|liburan|pesta|tetangga|dokter|perawat|pelayan|bosan|rindu|cantik|muda|tua|baru|lama|penuh|diam|pelan|keras)\\b",
        RegexOption.IGNORE_CASE
    )
    private val ID_PART_SUFFIX_RE = Regex("\\s-\\s\\((?:1\\s-\\sBagian\\sAwal|2\\s-\\sBagian\\sAkhir|Bagian\\s\\d{1,3})\\)$", RegexOption.IGNORE_CASE)

    fun isAlreadyCleanIndonesian(fileName: String): Boolean {
        val base = splitExt(fileName).first.trim()
        if (base.length < 4 || CJK_RE.containsMatchIn(base) || SPAM_RE.containsMatchIn(base)) return false
        if (extractStrictCode(fileName).isNotEmpty()) return false
        if (ID_PART_SUFFIX_RE.containsMatchIn(base)) return true
        val words = base.split(Regex("\\s+")).filter { it.isNotBlank() }
        return words.size in 2..14 && ID_WORDS_RE.containsMatchIn(base)
    }

    fun seriesKeyOf(text: String): String = Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFKC)
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
        .trim()

    fun cleanSeriesTitle(raw: String): String = sanitize(raw)
        .replace(Regex("\\.(mp4|mkv|avi|mov|wmv|flv|webm|m4v|ts|rmvb)$", RegexOption.IGNORE_CASE), "")
        .trim()
        .replace(Regex("\\s*[-–—]\\s*\\(\\s*(?:\\d+\\s*[-–—]\\s*)?Bagian[^)]*\\)\\s*$", RegexOption.IGNORE_CASE), "")
        .replace(Regex("\\s{2,}"), " ")
        .replace(Regex("[-–—\\s]+$"), "")
        .trim()

    fun isSeriesMember(entry: Entry): Boolean =
        entry.seriesSize >= 2 || Regex("\\s-\\s\\((?:1\\s-\\sBagian|2\\s-\\sBagian|Bagian\\s)", RegexOption.IGNORE_CASE).containsMatchIn(entry.newName)

    private fun cleanFullId(value: String): String {
        val s = value.replace(Regex("\\s+"), " ").trim()
        return if (s.matches(Regex("(?:null|undefined|n/a|-)?", RegexOption.IGNORE_CASE))) "" else s
    }

    private fun fullIdOf(ai: JSONObject): String =
        cleanFullId(if (ai.isNull("full_id")) ai.optString("fullId") else ai.optString("full_id"))

    private fun JSONObject.text(key: String): String = if (isNull(key)) "" else optString(key).trim()

    private fun partOrderHint(label: String, origName: String, fallback: Int): Int {
        if (Regex("awal|前編|前篇|first", RegexOption.IGNORE_CASE).containsMatchIn(label)) return 1
        if (Regex("akhir|後編|後篇|last|final", RegexOption.IGNORE_CASE).containsMatchIn(label)) return 9999
        Regex("(\\d{1,3})").find(label)?.let { return it.value.toInt() }
        if (Regex("前編|前篇").containsMatchIn(origName)) return 1
        if (Regex("中編|中篇").containsMatchIn(origName)) return 2
        if (Regex("後編|後篇").containsMatchIn(origName)) return 9999
        Regex("(?:part|pt|ep|cd|disc|vol|bagian|第)\\s*[-_.]?\\s*0*(\\d{1,3})\\b", RegexOption.IGNORE_CASE).find(origName)
            ?.let { return it.groupValues[1].toInt() }
        return 1000 + fallback
    }

    private class Profile(val code: String, val norm: String, val prefixKey: String, val tokens: Set<String>)

    private val STOP_TOKENS = setOf(
        "the", "and", "for", "with", "from", "this", "that", "have", "into", "your", "about",
        "video", "movie", "film", "clip", "full", "new", "raw", "unc", "sub", "eng", "ind", "jpn", "chn",
        "hd", "fhd", "uhd", "4k", "1080p", "720p", "2160p", "480p", "x264", "x265", "h264", "h265", "hevc",
        "mp4", "mkv", "avi", "mov", "wmv", "flv", "webm", "part", "disc", "vol", "ep", "cd",
        "yang", "dan", "dari", "untuk", "dengan", "pada", "atau", "ini", "itu", "bagian", "awal", "akhir"
    )

    private fun profileOf(fileName: String): Profile {
        val stripped = splitExt(fileName).first
            .replace(Regex("(?:https?://)?(?:www\\.)?[a-z0-9-]+\\.[a-z]{2,6}\\s*[@_ -]*", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("【[^】]{1,40}】|\\[[^\\]]{1,40}\\]"), " ")
            .replace(Regex("\\b(?:4k|2160p|1080p|720p|480p|fhd|uhd|hd|x264|x265|h264|h265|hevc|aac|uncensored|subbed|indosub|engsub)\\b", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("(?:\\s*[-–—_.]?\\s*(?:\\(\\s*(?:\\d+\\s*[-–—]\\s*)?Bagian[^)]*\\)|(?:part|pt|ep|cd|disc|vol|bagian)\\s*[-_.]?\\s*\\d+|前編|後編|中編|前篇|後篇|中篇|上編|下編|上巻|下巻|上|中|下))\\s*$", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        val norm = seriesKeyOf(stripped)
        val cjk = stripped.replace(Regex("[^$CJK_CLASS]+"), "")
        val prefix = when {
            norm.length >= 6 -> norm.take(14)
            cjk.length >= 4 -> "cjk:${cjk.take(6)}"
            else -> ""
        }
        val tokens = HashSet<String>()
        norm.split(' ').filterTo(tokens) { it.length >= 3 && it !in STOP_TOKENS && !it.all(Char::isDigit) }
        // Bigram CJK agar judul tanpa spasi tetap bisa dibandingkan
        for (j in 0 until minOf(cjk.length, 36) - 1) tokens.add("c:" + cjk.substring(j, j + 2))
        return Profile(extractStrictCode(fileName), norm, prefix, tokens)
    }

    /** Kemas video ke batch (maks [BATCH_MAX]) tanpa memecah kelompok yang tampak satu seri. */
    fun preGroup(videos: List<PikPakDriveItem>, maxBatch: Int = BATCH_MAX): List<List<PikPakDriveItem>> {
        val n = videos.size
        val profiles = videos.map { profileOf(it.name) }
        val parent = IntArray(n) { it }
        val size = IntArray(n) { 1 }
        fun find(x0: Int): Int {
            var x = x0
            while (parent[x] != x) {
                parent[x] = parent[parent[x]]
                x = parent[x]
            }
            return x
        }
        fun union(a: Int, b: Int, capped: Boolean) {
            var ra = find(a)
            var rb = find(b)
            if (ra == rb || (capped && size[ra] + size[rb] > maxBatch)) return
            if (size[ra] < size[rb]) ra = rb.also { rb = ra }
            parent[rb] = ra
            size[ra] += size[rb]
        }
        val byCode = HashMap<String, Int>()
        val byPrefix = HashMap<String, Int>()
        profiles.forEachIndexed { i, p -> if (p.code.isNotEmpty()) byCode.putIfAbsent(p.code, i)?.let { union(it, i, false) } }
        profiles.forEachIndexed { i, p -> if (p.prefixKey.isNotEmpty()) byPrefix.putIfAbsent(p.prefixKey, i)?.let { union(it, i, true) } }

        val buckets = HashMap<String, MutableList<Int>>()
        profiles.forEachIndexed { i, p -> p.tokens.forEach { buckets.getOrPut(it) { mutableListOf() }.add(i) } }
        // Token yang muncul di >25% file diabaikan agar file tak terkait tidak menyatu
        val maxDf = maxOf(4, n / 4)
        val shared = HashMap<Long, Int>()
        buckets.values.filter { it.size in 2..maxDf }.forEach { list ->
            for (a in list.indices) for (b in a + 1 until list.size) {
                shared.merge(list[a].toLong() * n + list[b], 1, Int::plus)
            }
        }
        shared.mapNotNull { (key, count) ->
            if (count < 2) return@mapNotNull null
            val i = (key / n).toInt()
            val j = (key % n).toInt()
            val s1 = profiles[i].tokens.size
            val s2 = profiles[j].tokens.size
            val jaccard = count.toDouble() / (s1 + s2 - count)
            val overlap = count.toDouble() / minOf(s1, s2)
            if (jaccard >= 0.34 || (count >= 3 && overlap >= 0.48)) Triple(i, j, jaccard * 0.6 + overlap * 0.4) else null
        }.sortedByDescending { it.third }.forEach { union(it.first, it.second, true) }

        val cmp = nameComparator()
        val clusters = (0 until n).groupBy { find(it) }.values
            .map { members -> members.sortedWith { a, b -> cmp.compare(videos[a].name, videos[b].name) } }
            .sortedWith { a, b ->
                cmp.compare(profiles[a[0]].norm.ifBlank { videos[a[0]].name }, profiles[b[0]].norm.ifBlank { videos[b[0]].name })
            }
        val batches = mutableListOf<List<PikPakDriveItem>>()
        var current = mutableListOf<PikPakDriveItem>()
        fun flush() {
            if (current.isNotEmpty()) batches.add(current)
            current = mutableListOf()
        }
        for (cl in clusters) {
            val items = cl.map { videos[it] }
            if (items.size > maxBatch) {
                flush()
                batches.addAll(items.chunked(maxBatch))
            } else {
                if (current.size + items.size > maxBatch) flush()
                current.addAll(items)
            }
        }
        flush()
        return batches
    }

    const val SERIES_PRESET = "series-id-az"

    fun buildPrompt(preset: String, notes: String, seriesHints: List<String>): String {
        val noteLine = if (notes.isNotBlank()) "Instruksi tambahan pengguna: $notes\n" else ""
        if (preset == SERIES_PRESET) {
            val hints = if (seriesHints.isEmpty()) "" else
                "\nREFERENSI JUDUL SERI DARI BATCH SEBELUMNYA (jika ada lanjutan seri yang sama di batch ini, WAJIB gunakan awalan title persis sama):\n" +
                    seriesHints.take(35).joinToString("\n") { "- $it" } + "\n"
            return "Kamu adalah pakar perapi & pengelompok nama file video cloud storage.\n" +
                "Tugasmu: analisis seluruh daftar nama file video pada batch ini SECARA BERSAMAAN (lintas-file) untuk membandingkan kemiripan judul/konteks antar-file.\n" +
                noteLine + hints +
                "\nATURAN KETAT WAJIB DIIKUTI:\n" +
                "1. DETEKSI KEMIRIPAN & SERI LINTAS FILE: Jika ada 2 atau lebih file dengan inti judul, topik, tokoh, kode, atau konteks yang mirip / merupakan kelanjutan satu sama lain, WAJIB kelompokkan mereka dalam `seriesKey` yang SAMA.\n" +
                "2. JUDUL RINGKAS & BERSIH (BAHASA INDONESIA): Terjemahkan judul inti ke Bahasa Indonesia dan ringkas menjadi frasa padat dan natural. Buang nama domain/situs, resolusi, watermark, promo Telegram/QQ, tag spam (【...】/[...]), dan kode acak yang tidak relevan.\n" +
                "3. AWALAN JUDUL WAJIB 100% IDENTIK (UNTUK SORTIR A-Z): Untuk semua file dalam `seriesKey` yang sama, nilai `title` HARUS SAMA PERSIS karakter demi karakter.\n" +
                "4. PENANDA BAGIAN (`partLabel` & `partOrder`):\n" +
                "   - Video berdiri sendiri: `partLabel` = \"\" dan `partOrder` = 0.\n" +
                "   - 2 bagian atau istilah awal/akhir (前編/後編, Part 1/2, A/B, CD1/CD2): `partLabel` = \"1 - Bagian Awal\" (`partOrder`: 1) dan \"2 - Bagian Akhir\" (`partOrder`: 2).\n" +
                "   - 3 bagian atau lebih: \"Bagian 1\", \"Bagian 2\", dst. Jika >= 10 bagian gunakan 2 digit (\"Bagian 01\").\n" +
                "5. ANTI NAMA KEMBAR: Setiap file dalam satu seri WAJIB memiliki `partOrder` dan `partLabel` berbeda.\n" +
                "6. LARANGAN: Jangan masukkan ekstensi file di `title` atau `partLabel`, dan jangan gunakan karakter ilegal: \\ / : * ? \" < > |\n" +
                "7. TERJEMAHAN PENUH (`full_id`): Untuk setiap file, sertakan terjemahan LENGKAP dan natural Bahasa Indonesia dari seluruh judul asli (tanpa ekstensi dan watermark iklan).\n" +
                "8. FORMAT OUTPUT: Kembalikan HANYA JSON array berisi tepat 1 objek untuk setiap `i` input:\n" +
                "[{\"i\":1,\"seriesKey\":\"kencan-malam-di-tokyo\",\"title\":\"Kencan Malam di Tokyo\",\"partLabel\":\"1 - Bagian Awal\",\"partOrder\":1,\"full_id\":\"Kencan Malam di Pusat Kota Tokyo (Bagian Awal)\"}]"
        }
        return "Kamu adalah pakar perapi nama file video cloud storage.\n" +
            "Analisis daftar video pada batch ini sekaligus agar penamaan konsisten lintas file.\n" +
            "Bersihkan tag situs spam (contoh: [situs.com], hhd800.com@, 【...】, domain iklan, promo Telegram/QQ, karakter acak).\n" +
            "Format target: $preset\n" + noteLine +
            "ATURAN KETAT:\n" +
            "1. WAJIB pertahankan ekstensi video asli persis sama (.mp4, .mkv, dll).\n" +
            "2. Jangan gunakan karakter ilegal nama file: \\ / : * ? \" < > |\n" +
            "3. Jangan pernah menghasilkan dua nama file yang sama persis.\n" +
            "4. TERJEMAHAN PENUH (`full_id`): sertakan terjemahan LENGKAP dan natural Bahasa Indonesia dari judul asli (tanpa ekstensi atau domain iklan).\n" +
            "5. Kembalikan HANYA JSON array berisi objek: [{\"i\":1,\"newName\":\"...\",\"full_id\":\"...\"}] sesuai semua indeks `i` input."
    }

    private fun failedEntry(v: PikPakDriveItem, error: String) =
        Entry(v, v.name, status = RowStatus.ERROR, error = error)

    /** Susun hasil AI. [answers] berindeks posisi di [targets]; yang tidak ada dianggap gagal. */
    fun resolve(
        preset: String,
        targets: List<PikPakDriveItem>,
        answers: Map<Int, JSONObject>,
        errors: Map<Int, String>,
        missingError: String
    ): List<Entry> {
        if (preset != SERIES_PRESET) {
            return targets.mapIndexed { idx, v ->
                val ai = answers[idx] ?: return@mapIndexed failedEntry(v, errors[idx] ?: missingError)
                val proposed = withExt(ai.text("newName").ifBlank { v.name }, splitExt(v.name).second)
                Entry(v, proposed.ifBlank { v.name }, fullId = fullIdOf(ai))
            }
        }

        class Draft(val video: PikPakDriveItem, val idx: Int, val title: String, val label: String, val order: Int, val fullId: String)

        val out = mutableListOf<Entry>()
        val bySeries = LinkedHashMap<String, MutableList<Draft>>()
        targets.forEachIndexed { idx, v ->
            val ai = answers[idx]
            if (ai == null) {
                out.add(failedEntry(v, errors[idx] ?: missingError))
                return@forEachIndexed
            }
            val base = splitExt(v.name).first
            val title = cleanSeriesTitle(ai.text("title").ifBlank { ai.text("newName") }.ifBlank { base })
                .ifBlank { sanitize(base).ifBlank { base } }
            val label = ai.text("partLabel")
            val order = ai.optInt("partOrder", 0).takeIf { it > 0 } ?: partOrderHint(label, v.name, idx)
            val series = seriesKeyOf(ai.text("seriesKey").ifBlank { title }).ifBlank { "item-$idx" }
            bySeries.getOrPut(series) { mutableListOf() }.add(Draft(v, idx, title, label, order, fullIdOf(ai)))
        }
        // Gabungkan lintas-batch bila judul ternormalisasinya identik
        val merged = LinkedHashMap<String, MutableList<Draft>>()
        bySeries.forEach { (key, list) -> merged.getOrPut(seriesKeyOf(list[0].title).ifBlank { key }) { mutableListOf() }.addAll(list) }

        merged.forEach { (key, list) ->
            val canonical = list.groupingBy { it.title }.eachCount().entries
                .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key.length })
                .first().key
            if (list.size == 1) {
                val d = list[0]
                var base = canonical
                if (d.label.isNotBlank()) {
                    var part = d.label.removePrefix("(").removeSuffix(")").trim()
                    part = when {
                        Regex("awal|前編|前篇", RegexOption.IGNORE_CASE).containsMatchIn(part) -> "1 - Bagian Awal"
                        Regex("akhir|後編|後篇", RegexOption.IGNORE_CASE).containsMatchIn(part) -> "2 - Bagian Akhir"
                        part.startsWith("Bagian", ignoreCase = true) -> part
                        else -> "Bagian ${Regex("\\d{1,3}").find(part)?.value?.toInt() ?: part}"
                    }
                    base = "$canonical - (${sanitize(part)})"
                }
                out.add(Entry(d.video, sanitize(base) + splitExt(d.video.name).second, fullId = d.fullId, seriesKey = key))
            } else {
                val sorted = list.sortedWith(compareBy<Draft> { it.order }.thenBy { it.idx })
                val pad = if (sorted.size >= 10) 2 else 1
                sorted.forEachIndexed { pos, d ->
                    val part = when {
                        sorted.size == 2 && pos == 0 -> "1 - Bagian Awal"
                        sorted.size == 2 -> "2 - Bagian Akhir"
                        else -> "Bagian ${(pos + 1).toString().padStart(pad, '0')}"
                    }
                    out.add(
                        Entry(
                            d.video,
                            sanitize("$canonical - ($part)") + splitExt(d.video.name).second,
                            fullId = d.fullId,
                            seriesKey = key,
                            seriesSize = sorted.size
                        )
                    )
                }
            }
        }
        return out
    }
}
