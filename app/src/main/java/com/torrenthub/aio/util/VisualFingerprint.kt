package com.torrenthub.aio.util

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Sidik jari visual v4 thumbnail video (port dari userscript PikPak AIO):
 * auto-crop bingkai hitam dan sidebar blur, histogram warna 3x3, struktur 24x24, dHash 256-bit.
 */
object VisualFingerprint {
    private const val MIN_STDDEV = 12.0

    /** Bentuk ringkas yang disimpan di cache. [isBlank] = frame polos/placeholder. */
    class Raw(
        val hash: LongArray,
        val color: ByteArray,
        val gray: ByteArray,
        val grayZoom: ByteArray,
        val isBlank: Boolean
    )

    class Print(
        val hash: LongArray,
        val colorSqrt: FloatArray,
        val gray: IntArray,
        val norm: FloatArray,
        val grayZoom: IntArray?,
        val normZoom: FloatArray?
    )

    data class Score(val combined: Double, val ncc: Double, val color: Double, val dhash: Double) {
        val combinedPct: Int get() = pct(combined)
        val visualPct: Int get() = pct(ncc)
        val colorPct: Int get() = pct(color)
        val dhashPct: Int get() = pct(dhash)
        private fun pct(v: Double) = (v.coerceIn(0.0, 1.0) * 100).roundToInt()
    }

    private val BLANK = Raw(LongArray(4), ByteArray(0), ByteArray(0), ByteArray(0), true)

    private class Image(val px: IntArray, val w: Int, val h: Int)

    /** Perkecil area sumber dengan rata-rata luas; hasil RGB berselang-seling. */
    private fun resample(src: Image, sx: Double, sy: Double, sw: Double, sh: Double, outW: Int, outH: Int): FloatArray {
        val out = FloatArray(outW * outH * 3)
        val stepX = sw / outW
        val stepY = sh / outH
        for (oy in 0 until outH) {
            val y0 = sy + oy * stepY
            val y1 = y0 + stepY
            for (ox in 0 until outW) {
                val x0 = sx + ox * stepX
                val x1 = x0 + stepX
                var r = 0.0
                var g = 0.0
                var b = 0.0
                var weight = 0.0
                var y = floor(y0).toInt()
                while (y < y1 && y < src.h) {
                    val wy = min(y1, y + 1.0) - max(y0, y.toDouble())
                    var x = floor(x0).toInt()
                    while (x < x1 && x < src.w) {
                        val w = (min(x1, x + 1.0) - max(x0, x.toDouble())) * wy
                        if (w > 0 && x >= 0 && y >= 0) {
                            val c = src.px[y * src.w + x]
                            r += ((c shr 16) and 0xFF) * w
                            g += ((c shr 8) and 0xFF) * w
                            b += (c and 0xFF) * w
                            weight += w
                        }
                        x++
                    }
                    y++
                }
                if (weight > 0) {
                    val o = (oy * outW + ox) * 3
                    out[o] = (r / weight).toFloat()
                    out[o + 1] = (g / weight).toFloat()
                    out[o + 2] = (b / weight).toFloat()
                }
            }
        }
        return out
    }

    private fun lum(rgb: FloatArray, i: Int): Double = 0.299 * rgb[i * 3] + 0.587 * rgb[i * 3 + 1] + 0.114 * rgb[i * 3 + 2]

    /** Area gambar aktif (x, y, lebar, tinggi) tanpa bingkai hitam dan sidebar blur; null bila hitam semua. */
    private fun activeCrop(img: Image): DoubleArray? {
        val scale = min(1.0, 320.0 / max(img.w, img.h))
        val w = max(1, (img.w * scale).roundToInt())
        val h = max(1, (img.h * scale).roundToInt())
        val rgb = resample(img, 0.0, 0.0, img.w.toDouble(), img.h.toDouble(), w, h)
        fun avg(x: Int, y: Int): Float {
            val o = (y * w + x) * 3
            return (rgb[o] + rgb[o + 1] + rgb[o + 2]) / 3f
        }
        fun isBlack(count: Int, at: (Int) -> Float): Boolean {
            var sum = 0f
            var black = 0
            for (i in 0 until count) {
                val v = at(i)
                sum += v
                if (v < 18f) black++
            }
            return sum / count < 18f && black.toFloat() / count >= 0.95f
        }
        var top = 0
        while (top < h && isBlack(w) { avg(it, top) }) top++
        var bottom = h - 1
        while (bottom >= top && isBlack(w) { avg(it, bottom) }) bottom--
        val spanH = bottom - top + 1
        if (spanH < max(8, (h * 0.12).toInt())) return null
        var left = 0
        while (left < w && isBlack(spanH) { avg(left, top + it) }) left++
        var right = w - 1
        while (right >= left && isBlack(spanH) { avg(right, top + it) }) right--
        var spanW = right - left + 1
        if (spanW < max(8, (w * 0.12).toInt())) return null

        // Video vertikal 9:16: sisi kiri-kanan blur punya variansi Laplacian jauh di bawah tengah
        if (spanW >= 24 && spanH >= 12) {
            fun l(x: Int, y: Int) = lum(rgb, y * w + x)
            val leftEnd = left + (spanW * 0.30).toInt()
            val centerEnd = left + (spanW * 0.70).toInt()
            val sum = DoubleArray(3)
            val sq = DoubleArray(3)
            val cnt = IntArray(3)
            for (y in top + 1 until bottom) {
                for (x in left + 1 until right) {
                    val lap = 4 * l(x, y) - l(x - 1, y) - l(x + 1, y) - l(x, y - 1) - l(x, y + 1)
                    val region = if (x < leftEnd) 0 else if (x < centerEnd) 1 else 2
                    sum[region] += lap
                    sq[region] += lap * lap
                    cnt[region]++
                }
            }
            fun variance(i: Int): Double {
                if (cnt[i] == 0) return 0.0
                val m = sum[i] / cnt[i]
                return max(0.0, sq[i] / cnt[i] - m * m)
            }
            val center = variance(1)
            if (center > 2 && variance(0) < center * 0.5 && variance(2) < center * 0.5) {
                val trim = (spanW * 0.32).roundToInt()
                if (right - trim - (left + trim) + 1 >= 8) {
                    left += trim
                    right -= trim
                    spanW = right - left + 1
                }
            }
        }
        val x = floor(left / scale).coerceIn(0.0, img.w - 1.0)
        val y = floor(top / scale).coerceIn(0.0, img.h - 1.0)
        return doubleArrayOf(
            x,
            y,
            (spanW / scale).coerceIn(1.0, img.w - x),
            (spanH / scale).coerceIn(1.0, img.h - y)
        )
    }

    private fun grayBytes(rgb: FloatArray): ByteArray =
        ByteArray(576) { lum(rgb, it).roundToInt().coerceIn(0, 255).toByte() }

    private fun stdDev(values: IntArray): Double {
        val mean = values.average()
        var sum = 0.0
        values.forEach { sum += (it - mean) * (it - mean) }
        return sqrt(sum / values.size)
    }

    private fun ByteArray.unsigned() = IntArray(size) { this[it].toInt() and 0xFF }

    /** null bila data bukan gambar yang bisa didekode. */
    fun compute(bytes: ByteArray): Raw? {
        val bmp: Bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        val px = IntArray(bmp.width * bmp.height)
        bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        val img = Image(px, bmp.width, bmp.height)
        bmp.recycle()
        val crop = activeCrop(img) ?: return BLANK
        val (sx, sy, sw, sh) = crop

        val rgb = resample(img, sx, sy, sw, sh, 24, 24)
        val gray = grayBytes(rgb)
        if (stdDev(gray.unsigned()) < MIN_STDDEV) return BLANK

        val hist = FloatArray(576) // 9 zona x 64 bin RGB
        for (i in 0 until 576) {
            val zone = (i / 24 / 8) * 3 + (i % 24) / 8
            val f = FloatArray(3) { rgb[i * 3 + it] / 255f * 3f }
            val base = IntArray(3) { min(2, f[it].toInt()) }
            val frac = FloatArray(3) { f[it] - base[it] }
            for (corner in 0 until 8) {
                var weight = 1f
                var bin = 0
                for (c in 0 until 3) {
                    val up = (corner shr (2 - c)) and 1
                    weight *= if (up == 1) frac[c] else 1f - frac[c]
                    bin = (bin shl 2) or (base[c] + up)
                }
                hist[zone * 64 + bin] += weight
            }
        }
        val color = ByteArray(576) { (hist[it] / 64f * 255f).roundToInt().coerceIn(0, 255).toByte() }

        // Skala crop tengah 92% agar tahan perbedaan zoom kecil
        val zoom = grayBytes(resample(img, sx + sw * 0.04, sy + sh * 0.04, sw * 0.92, sh * 0.92, 24, 24))

        val small = resample(img, sx, sy, sw, sh, 17, 16)
        val hash = LongArray(4)
        for (y in 0 until 16) {
            for (x in 0 until 16) {
                val bit = y * 16 + x
                if (lum(small, y * 17 + x) < lum(small, y * 17 + x + 1)) {
                    hash[bit / 64] = hash[bit / 64] or (1L shl (bit % 64))
                }
            }
        }
        return Raw(hash, color, gray, zoom, false)
    }

    private fun normalize(gray: IntArray, minStd: Double): FloatArray? {
        val sd = stdDev(gray)
        if (sd < minStd) return null
        val mean = gray.average()
        return FloatArray(576) { ((gray[it] - mean) / (sd * 24)).toFloat() }
    }

    fun parse(raw: Raw): Print? {
        if (raw.isBlank || raw.hash.size != 4 || raw.color.size != 576 || raw.gray.size != 576) return null
        val color = raw.color.unsigned()
        val colorSqrt = FloatArray(576)
        for (z in 0 until 9) {
            var sum = 0
            for (b in 0 until 64) sum += color[z * 64 + b]
            if (sum <= 0) return null
            for (b in 0 until 64) colorSqrt[z * 64 + b] = sqrt(color[z * 64 + b].toFloat() / sum)
        }
        val gray = raw.gray.unsigned()
        val norm = normalize(gray, MIN_STDDEV) ?: return null
        val zoom = raw.grayZoom.takeIf { it.size == 576 }?.unsigned()
        val normZoom = zoom?.let { normalize(it, 1.0) }
        return Print(raw.hash, colorSqrt, gray, norm, if (normZoom != null) zoom else null, normZoom)
    }

    private fun overlapNcc(a: IntArray, b: IntArray, dx: Int, dy: Int): Double {
        var sa = 0L
        var sb = 0L
        var saa = 0L
        var sbb = 0L
        var sab = 0L
        var n = 0L
        for (y in max(0, dy) until min(24, 24 + dy)) {
            for (x in max(0, dx) until min(24, 24 + dx)) {
                val va = a[y * 24 + x]
                val vb = b[(y - dy) * 24 + x - dx]
                sa += va
                sb += vb
                saa += va * va
                sbb += vb * vb
                sab += va * vb
                n++
            }
        }
        val den = sqrt(max(0.0, (n * saa - sa * sa).toDouble() * (n * sbb - sb * sb)))
        return if (den > 1e-6) ((n * sab - sa * sb) / den).coerceIn(0.0, 1.0) else 0.0
    }

    /** Korelasi terbaik dengan geseran ±2 piksel: cari kandidat secara kasar, lalu hitung persis. */
    private fun shiftNcc(normA: FloatArray, normB: FloatArray, grayA: IntArray, grayB: IntArray): Double {
        var best1 = -1f
        var best2 = -1f
        var dx1 = 0
        var dy1 = 0
        var dx2 = 0
        var dy2 = 0
        for (dy in -2..2) {
            for (dx in -2..2) {
                var dot = 0f
                for (y in max(0, dy) until min(24, 24 + dy)) {
                    val ra = y * 24
                    val rb = (y - dy) * 24 - dx
                    for (x in max(0, dx) until min(24, 24 + dx)) dot += normA[ra + x] * normB[rb + x]
                }
                val approx = dot * (576f / ((24 - kotlin.math.abs(dx)) * (24 - kotlin.math.abs(dy))))
                if (approx > best1) {
                    best2 = best1
                    dx2 = dx1
                    dy2 = dy1
                    best1 = approx
                    dx1 = dx
                    dy1 = dy
                } else if (approx > best2) {
                    best2 = approx
                    dx2 = dx
                    dy2 = dy
                }
            }
        }
        var exact = overlapNcc(grayA, grayB, dx1, dy1)
        if (best2 > best1 - 0.05f) exact = max(exact, overlapNcc(grayA, grayB, dx2, dy2))
        return exact
    }

    private fun dhashSimilarity(a: Print, b: Print): Double {
        var distance = 0
        for (i in 0 until 4) distance += java.lang.Long.bitCount(a.hash[i] xor b.hash[i])
        return (256 - distance) / 256.0
    }

    private fun colorSimilarity(a: Print, b: Print): Double {
        var total = 0.0
        for (i in 0 until 576) total += a.colorSqrt[i] * b.colorSqrt[i]
        return total / 9
    }

    /**
     * Skor gabungan 45% warna + 35% struktur + 20% dHash.
     * Mengembalikan null lebih awal bila skor mustahil mencapai [minPct].
     */
    fun match(a: Print, b: Print, minPct: Int): Score? {
        val dhash = dhashSimilarity(a, b)
        val color = colorSimilarity(a, b)
        if (0.45 * color + 0.35 + 0.20 * dhash < (minPct - 0.5) / 100.0) return null
        var ncc = shiftNcc(a.norm, b.norm, a.gray, b.gray)
        if (a.normZoom != null && a.grayZoom != null) ncc = max(ncc, shiftNcc(a.normZoom, b.norm, a.grayZoom, b.gray))
        if (b.normZoom != null && b.grayZoom != null) ncc = max(ncc, shiftNcc(a.norm, b.normZoom, a.gray, b.grayZoom))
        val combined = (0.45 * color + 0.35 * ncc + 0.20 * dhash).coerceIn(0.0, 1.0)
        return Score(combined, ncc, color, dhash).takeIf { it.combinedPct >= minPct }
    }
}
