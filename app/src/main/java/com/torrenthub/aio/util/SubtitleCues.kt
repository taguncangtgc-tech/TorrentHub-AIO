package com.torrenthub.aio.util

data class TimedCue(val startMs: Long, val endMs: Long, val text: String)

/** Parser SRT/VTT/ASS ke daftar cue berwaktu untuk ditampilkan oleh pemutar internal. */
object SubtitleCues {

    private val CUE_TIME_RE = Regex(
        "((?:\\d+:)?\\d{1,2}:\\d{1,2}[.,]\\d{1,3})\\s*-->\\s*((?:\\d+:)?\\d{1,2}:\\d{1,2}[.,]\\d{1,3})"
    )
    private val ASS_DIALOGUE_RE = Regex(
        "^Dialogue:\\s*[^,]*,(\\d+:\\d{1,2}:\\d{1,2}\\.\\d{1,3}),(\\d+:\\d{1,2}:\\d{1,2}\\.\\d{1,3}),(?:[^,]*,){6}(.*)$"
    )
    private val ASS_DRAWING_RE = Regex("\\{[^}]*\\\\p[1-9][^}]*\\}")
    private val ASS_TAG_RE = Regex("\\{[^}]*\\}")
    private val HTML_TAG_RE = Regex("</?[a-zA-Z][^>]*>|<\\d[\\d:.]*>")

    private fun timeToMs(raw: String): Long {
        val parts = raw.replace(',', '.').split(':')
        val secParts = parts.last().split('.')
        val sec = secParts[0].toLong()
        val ms = secParts.getOrElse(1) { "0" }.padEnd(3, '0').take(3).toLong()
        val min = parts[parts.size - 2].toLong()
        val hour = if (parts.size >= 3) parts[parts.size - 3].toLong() else 0L
        return ((hour * 3600 + min * 60 + sec) * 1000) + ms
    }

    private fun cleanText(raw: String): String = raw
        .replace(ASS_TAG_RE, "")
        .replace("\\N", "\n")
        .replace("\\n", "\n")
        .replace("\\h", " ")
        .replace(HTML_TAG_RE, "")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
        .trim()

    fun parse(content: String): List<TimedCue> {
        val lines = content.removePrefix("﻿").split(Regex("\\r?\\n|\\r"))
        val out = mutableListOf<TimedCue>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val ass = ASS_DIALOGUE_RE.find(line)
            if (ass != null) {
                val body = ass.groupValues[3]
                if (!ASS_DRAWING_RE.containsMatchIn(body)) {
                    val text = cleanText(body)
                    if (text.isNotEmpty()) {
                        out.add(TimedCue(timeToMs(ass.groupValues[1]), timeToMs(ass.groupValues[2]), text))
                    }
                }
                i++
                continue
            }
            val time = CUE_TIME_RE.find(line)
            if (time == null) {
                i++
                continue
            }
            i++
            val body = mutableListOf<String>()
            while (i < lines.size && lines[i].isNotBlank() && !CUE_TIME_RE.containsMatchIn(lines[i])) {
                body.add(lines[i].trim())
                i++
            }
            val text = cleanText(body.joinToString("\n"))
            if (text.isNotEmpty()) {
                out.add(TimedCue(timeToMs(time.groupValues[1]), timeToMs(time.groupValues[2]), text))
            }
        }
        return out.sortedBy { it.startMs }
    }

    /** Teks seluruh cue yang aktif pada [positionMs]; [cues] harus terurut berdasarkan startMs. */
    fun textAt(cues: List<TimedCue>, positionMs: Long): String {
        var low = 0
        var high = cues.size
        while (low < high) {
            val mid = (low + high) / 2
            if (cues[mid].startMs <= positionMs) low = mid + 1 else high = mid
        }
        val active = mutableListOf<String>()
        var idx = low - 1
        // Cue ASS bisa tumpang tindih; cukup periksa sejumlah cue terakhir yang sudah mulai.
        while (idx >= 0 && low - idx <= 40) {
            if (positionMs < cues[idx].endMs) active.add(cues[idx].text)
            idx--
        }
        return active.asReversed().distinct().joinToString("\n")
    }
}
