package com.torrenthub.aio.util

import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.Locale
import kotlin.math.roundToLong

enum class SubtitleCharset(val id: String, val label: String, val charsetName: String) {
    AUTO("auto", "Auto (UTF-8)", "UTF-8"),
    UTF8("utf8", "UTF-8", "UTF-8"),
    UTF8_BOM("utf8-bom", "UTF-8 + BOM", "UTF-8"),
    GB18030("gb18030", "GB18030 / GBK", "GB18030"),
    BIG5("big5", "Big5", "Big5"),
    SHIFT_JIS("shift_jis", "Shift_JIS", "Shift_JIS"),
    EUC_KR("euc_kr", "EUC-KR", "EUC-KR"),
    WIN1252("windows-1252", "Windows-1252", "windows-1252"),
    UTF16LE("utf-16le", "UTF-16LE", "UTF-16LE"),
    UTF16BE("utf-16be", "UTF-16BE", "UTF-16BE")
}

object SubtitleTools {

    private fun isStrictValidCharset(bytes: ByteArray, charset: Charset): Boolean {
        return try {
            val decoder = charset.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(bytes))
            true
        } catch (_: Exception) {
            false
        }
    }

    fun detectAndDecode(bytes: ByteArray): Pair<String, SubtitleCharset> {
        if (bytes.isEmpty()) return "" to SubtitleCharset.UTF8

        if (bytes.size >= 3 &&
            (bytes[0].toInt() and 0xFF) == 0xEF &&
            (bytes[1].toInt() and 0xFF) == 0xBB &&
            (bytes[2].toInt() and 0xFF) == 0xBF
        ) {
            val str = String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
            return str to SubtitleCharset.UTF8_BOM
        }

        if (bytes.size >= 2) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            if (b0 == 0xFF && b1 == 0xFE) {
                return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE) to SubtitleCharset.UTF16LE
            }
            if (b0 == 0xFE && b1 == 0xFF) {
                return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE) to SubtitleCharset.UTF16BE
            }
        }

        if (isStrictValidCharset(bytes, Charsets.UTF_8)) {
            return String(bytes, Charsets.UTF_8).removePrefix("\uFEFF") to SubtitleCharset.UTF8
        }

        // File UTF-8 yang hanya rusak di beberapa byte tetap dibaca sebagai UTF-8.
        val lenientUtf8 = String(bytes, Charsets.UTF_8)
        val broken = lenientUtf8.count { it == '\uFFFD' }
        val intact = lenientUtf8.count { it.code >= 0x80 && it != '\uFFFD' }
        if (intact >= 8 && broken * 10 <= intact) return lenientUtf8 to SubtitleCharset.UTF8

        // Encoding lama: decode semua kandidat lalu pilih yang hasilnya paling masuk akal.
        // Cek "valid ketat" saja tidak cukup karena GB18030 menerima hampir semua byte.
        var best: Pair<String, SubtitleCharset>? = null
        var bestScore = Double.NEGATIVE_INFINITY
        for ((candidate, charsetNames) in LEGACY_CANDIDATES) {
            val charset = charsetNames.firstNotNullOfOrNull { runCatching { Charset.forName(it) }.getOrNull() }
                ?: continue
            val text = String(bytes, charset)
            val score = if (candidate == SubtitleCharset.WIN1252) scoreLatinDecode(text) else scoreCjkDecode(text)
            if (score > bestScore) {
                bestScore = score
                best = text to candidate
            }
        }
        return best ?: (lenientUtf8 to SubtitleCharset.UTF8)
    }

    /* ---- Auto-deteksi encoding, diport dari pikpak-aio.user.js (decodeSubtitleBuffer) ---- */

    // Nama pertama yang tersedia dipakai; superset Windows didahulukan seperti TextDecoder di browser.
    private val LEGACY_CANDIDATES = listOf(
        SubtitleCharset.GB18030 to listOf("GB18030"),
        SubtitleCharset.BIG5 to listOf("Big5"),
        SubtitleCharset.SHIFT_JIS to listOf("windows-31j", "Shift_JIS"),
        SubtitleCharset.EUC_KR to listOf("x-windows-949", "EUC-KR"),
        SubtitleCharset.WIN1252 to listOf("windows-1252")
    )

    // Karakter yang sangat sering muncul; membedakan hasil decode yang benar dari yang acak.
    private val COMMON_CJK: Set<Char> = (
        "\u7684\u4E00\u662F\u4E0D\u4E86\u5728\u4EBA\u6709\u6211\u4ED6\u8FD9\u9019\u4E2A\u500B\u4F60\u4EEC\u5011\u4E2D\u6765\u4F86\u4E0A\u5927\u4E3A\u70BA\u548C\u56FD\u570B\u5230\u4EE5\u8BF4\u8AAA\u65F6\u6642\u8981\u5C31\u51FA\u4F1A\u6703\u53EF\u4E5F\u5BF9\u5C0D\u751F\u80FD\u90A3\u5F97\u7740\u4E0B\u8FC7\u904E" +
            "\u540E\u5F8C\u91CC\u88E1\u4E48\u9EBC\u4EC0\u5417\u55CE\u5462\u5427\u554A\u597D\u6CA1\u6C92\u5F88\u770B\u60F3\u77E5\u9053\u8FD8\u9084\u6837\u6A23\u73B0\u73FE" +
            "\uC774\uB2E4\uB294\uC5D0\uC758\uAC00\uACE0\uD558\uC9C0\uD55C\uADF8\uC744\uB9AC\uB098\uAE30\uC544\uC11C\uC694\uC5B4\uC740\uB3C4\uB85C\uC790\uAC8C\uB2C8\uD574\uC0AC\uC788\uC218\uB300\uC2DC\uB77C\uC778\uAC83\uC5EC\uB4E4\uB0B4\uB108\uAC70\uB124\uC57C\uC548\uB9D0\uC815\uBCF4\uC77C\uBB34\uC8FC\uC138"
        ).toSet()

    private fun scoreCjkDecode(text: String): Double {
        var sum = 0.0
        var count = 0
        for (ch in text) {
            val c = ch.code
            if (c < 0x80) continue
            count++
            sum += when {
                c == 0xFFFD -> -2.0
                ch in COMMON_CJK || c in 0x3040..0x30FF -> 1.0
                c in 0x3000..0x303F || c in 0xFF01..0xFF5E || c in 0x2010..0x2027 -> 0.6
                c in 0x4E00..0x9FFF || c in 0xAC00..0xD7A3 || c in 0x3130..0x318F -> 0.3
                c in 0xFF61..0xFF9F -> -0.5 // katakana setengah lebar: ciri salah decode
                else -> -0.7
            }
        }
        return if (count > 0) sum / count else 0.0
    }

    private val ACCENTED_RE = Regex("[\u00C0-\u00D6\u00D8-\u00F6\u00F8-\u00FF\u0160\u0161\u0152\u0153\u017D\u017E\u0178]")
    private const val LATIN_PUNCT = "\u2018\u2019\u201C\u201D\u2013\u2014\u2026\u2022\u00AB\u00BB\u00BF\u00A1\u00B0\u20AC\u00A3\u00A0\u266A"

    private fun scoreLatinDecode(text: String): Double {
        fun accented(ch: Char?) = ch != null && ACCENTED_RE.matches(ch.toString())
        fun asciiLetter(ch: Char?) = ch != null && (ch in 'A'..'Z' || ch in 'a'..'z')
        var sum = 0.0
        var count = 0
        for (i in text.indices) {
            val ch = text[i]
            if (ch.code < 0x80) continue
            count++
            sum += if (accented(ch)) {
                val prev = text.getOrNull(i - 1)
                val next = text.getOrNull(i + 1)
                // Teks Latin asli jarang punya huruf beraksen berderet; byte CJK yang salah baca selalu berderet.
                when {
                    accented(prev) || accented(next) -> -0.5
                    asciiLetter(prev) || asciiLetter(next) -> 1.0
                    else -> 0.3
                }
            } else if (ch in LATIN_PUNCT) 0.6 else -1.0
        }
        return if (count > 0) sum / count else 0.0
    }

    fun decodeWithCharset(bytes: ByteArray, mode: SubtitleCharset): String {
        if (bytes.isEmpty()) return ""
        if (mode == SubtitleCharset.AUTO) {
            return detectAndDecode(bytes).first
        }
        return try {
            val raw = when (mode) {
                SubtitleCharset.UTF8, SubtitleCharset.UTF8_BOM -> String(bytes, Charsets.UTF_8)
                SubtitleCharset.UTF16LE -> String(bytes, Charsets.UTF_16LE)
                SubtitleCharset.UTF16BE -> String(bytes, Charsets.UTF_16BE)
                else -> String(bytes, Charset.forName(mode.charsetName))
            }
            val clean = raw.removePrefix("\uFEFF").replace("\u0000", "")
            if (mode == SubtitleCharset.UTF8_BOM) "\uFEFF$clean" else clean
        } catch (_: Exception) {
            String(bytes, Charsets.UTF_8).removePrefix("\uFEFF")
        }
    }

    fun repairMojibakeUtf8(text: String): String {
        val clean = text.removePrefix("\uFEFF")
        return try {
            val win1252 = Charset.forName("windows-1252")
            val bytes = clean.toByteArray(win1252)
            if (isStrictValidCharset(bytes, Charsets.UTF_8)) {
                String(bytes, Charsets.UTF_8)
            } else {
                clean
            }
        } catch (_: Exception) {
            clean
        }
    }

    fun normalizeToUtf8Bytes(content: String, includeBom: Boolean = false): ByteArray {
        val clean = content.removePrefix("\uFEFF").replace("\u0000", "")
        val finalStr = if (includeBom) "\uFEFF$clean" else clean
        return finalStr.toByteArray(Charsets.UTF_8)
    }

    private fun parseCueTimeToMs(str: String): Long? {
        val m = Regex("^(?:(\\d+):)?(\\d{1,2}):(\\d{1,2})[.,](\\d{1,3})$").find(str.trim()) ?: return null
        val h = m.groupValues[1].toLongOrNull() ?: 0L
        val min = m.groupValues[2].toLong()
        val sec = m.groupValues[3].toLong()
        val ms = m.groupValues[4].padEnd(3, '0').toLong()
        return ((h * 3600L + min * 60L + sec) * 1000L) + ms
    }

    private fun formatMsToCueTime(totalMs: Long, sep: Char, includeHours: Boolean): String {
        val clamped = totalMs.coerceAtLeast(0L)
        val ms = clamped % 1000L
        val totalSec = clamped / 1000L
        val sec = totalSec % 60L
        val totalMin = totalSec / 60L
        val min = totalMin % 60L
        val h = totalMin / 60L
        return if (!includeHours && h == 0L) {
            "%02d:%02d%c%03d".format(Locale.US, min, sec, sep, ms)
        } else {
            "%02d:%02d:%02d%c%03d".format(Locale.US, h, min, sec, sep, ms)
        }
    }

    private val CUE_TIME_LINE_RE = Regex("^(\\s*)((?:\\d+:)?\\d{1,2}:\\d{1,2}[.,]\\d{1,3})(\\s*-->\\s*)((?:\\d+:)?\\d{1,2}:\\d{1,2}[.,]\\d{1,3})(.*)$")
    private val ASS_DIALOGUE_LINE_RE = Regex("^((?:Dialogue|Comment):\\s*[^,]*,)(\\d+:\\d{2}:\\d{2}\\.\\d{2})(,)(\\d+:\\d{2}:\\d{2}\\.\\d{2})(,.*)$")

    private fun parseAssTimeMs(s: String): Long? {
        val p = Regex("^(\\d+):(\\d{2}):(\\d{2})\\.(\\d{2})$").find(s.trim()) ?: return null
        return ((p.groupValues[1].toLong() * 3600L + p.groupValues[2].toLong() * 60L + p.groupValues[3].toLong()) * 1000L) +
            (p.groupValues[4].toLong() * 10L)
    }

    private fun formatAssTimeMs(msTotal: Long): String {
        val c = msTotal.coerceAtLeast(0L)
        val cs = (c % 1000L) / 10L
        val ts = c / 1000L
        return "%d:%02d:%02d.%02d".format(Locale.US, ts / 3600L, (ts / 60L) % 60L, ts % 60L, cs)
    }

    fun shiftTimestamps(content: String, shiftSec: Double): String {
        val shiftMs = (shiftSec * 1000.0).roundToLong()
        if (shiftMs == 0L || content.isBlank()) return content

        val hasBom = content.startsWith("\uFEFF")
        val eol = if (content.contains("\r\n")) "\r\n" else "\n"
        val lines = content.removePrefix("\uFEFF").split(Regex("\\r?\\n"))

        val shifted = lines.map { line ->
            val cueMatch = CUE_TIME_LINE_RE.find(line)
            if (cueMatch != null) {
                val lead = cueMatch.groupValues[1]
                val t1 = cueMatch.groupValues[2]
                val arrow = cueMatch.groupValues[3]
                val t2 = cueMatch.groupValues[4]
                val tail = cueMatch.groupValues[5]
                val sMs = parseCueTimeToMs(t1)
                val eMs = parseCueTimeToMs(t2)
                if (sMs != null && eMs != null) {
                    val sep = if (t1.contains('.')) '.' else ','
                    val hasHours = t1.split(':').size >= 3
                    val dur = (eMs - sMs).coerceAtLeast(100L)
                    val ns = (sMs + shiftMs).coerceAtLeast(0L)
                    val ne = if (sMs + shiftMs < 0L) (eMs + shiftMs).coerceAtLeast(minOf(dur, 500L)) else (eMs + shiftMs).coerceAtLeast(ns + 80L)
                    lead + formatMsToCueTime(ns, sep, hasHours) + arrow + formatMsToCueTime(ne, sep, hasHours) + tail
                } else {
                    line
                }
            } else {
                val assMatch = ASS_DIALOGUE_LINE_RE.find(line)
                if (assMatch != null) {
                    val sMs = parseAssTimeMs(assMatch.groupValues[2])
                    val eMs = parseAssTimeMs(assMatch.groupValues[4])
                    if (sMs != null && eMs != null) {
                        val ns = (sMs + shiftMs).coerceAtLeast(0L)
                        val ne = (eMs + shiftMs).coerceAtLeast(ns + 80L)
                        assMatch.groupValues[1] + formatAssTimeMs(ns) + assMatch.groupValues[3] + formatAssTimeMs(ne) + assMatch.groupValues[5]
                    } else {
                        line
                    }
                } else {
                    line
                }
            }
        }.joinToString(eol)

        return if (hasBom) "\uFEFF$shifted" else shifted
    }

    fun isTimestampLine(line: String): Boolean =
        line.contains("-->") || line.startsWith("Dialogue:") || line.startsWith("Comment:")
}
