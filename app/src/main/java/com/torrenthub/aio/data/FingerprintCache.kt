package com.torrenthub.aio.data

import android.content.Context
import android.util.Base64
import com.torrenthub.aio.util.VisualFingerprint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/** Cache sidik jari visual di penyimpanan internal, agar pemindaian ulang tidak mengunduh thumbnail lagi. */
class FingerprintCache(context: Context) {
    data class Record(val raw: VisualFingerprint.Raw, val durationSec: Long, val savedAt: Long)

    private val file = File(context.filesDir, "pikpak_visual_fp_v4.json")

    private fun ByteArray.b64() = Base64.encodeToString(this, Base64.NO_WRAP)
    private fun String.unb64() = Base64.decode(this, Base64.NO_WRAP)

    suspend fun load(): MutableMap<String, Record> = withContext(Dispatchers.IO) {
        val out = HashMap<String, Record>()
        try {
            if (file.exists()) {
                val root = JSONObject(file.readText())
                root.keys().forEach { key ->
                    val o = root.getJSONObject(key)
                    val h = o.getJSONArray("h")
                    val raw = VisualFingerprint.Raw(
                        hash = LongArray(h.length()) { h.getLong(it) },
                        color = o.getString("c").unb64(),
                        gray = o.getString("g").unb64(),
                        grayZoom = o.getString("z").unb64(),
                        isBlank = o.getBoolean("b")
                    )
                    out[key] = Record(raw, o.optLong("d"), o.optLong("t"))
                }
            }
        } catch (_: Exception) {
            out.clear() // cache rusak: hitung ulang saja
        }
        out
    }

    suspend fun save(records: Map<String, Record>) = withContext(Dispatchers.IO) {
        val root = JSONObject()
        records.entries.sortedByDescending { it.value.savedAt }.take(MAX_ENTRIES).forEach { (key, r) ->
            root.put(
                key, JSONObject()
                    .put("h", org.json.JSONArray(r.raw.hash.toList()))
                    .put("c", r.raw.color.b64())
                    .put("g", r.raw.gray.b64())
                    .put("z", r.raw.grayZoom.b64())
                    .put("b", r.raw.isBlank)
                    .put("d", r.durationSec)
                    .put("t", r.savedAt)
            )
        }
        val tmp = File(file.path + ".tmp")
        tmp.writeText(root.toString())
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }

    suspend fun clear() = withContext(Dispatchers.IO) { file.delete() }

    private companion object {
        const val MAX_ENTRIES = 5000
    }
}
