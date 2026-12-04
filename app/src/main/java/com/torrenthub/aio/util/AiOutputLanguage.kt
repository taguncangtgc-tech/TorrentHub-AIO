package com.torrenthub.aio.util

import java.util.Locale

/** Bahasa hasil AI Hub (judul, terjemahan, nama folder, alasan). */
enum class AiOutputLanguage(
    val code: String,
    /** Nama bahasa yang dikirim ke AI. */
    val promptName: String,
    /** Label bagian pertama dan terakhir untuk seri dua bagian. */
    val firstPart: String,
    val finalPart: String,
    private val partWord: String,
    /** Folder penampung file yang tidak dikelompokkan AI. */
    val ungroupedFolder: String,
    val exampleTitle: String,
    val exampleFullTitle: String
) {
    ID(
        "id", "Indonesian (Bahasa Indonesia)", "1 - Bagian Awal", "2 - Bagian Akhir", "Bagian",
        "Lainnya (Belum Dikelompokkan)", "Kencan Malam di Tokyo", "Kencan Malam di Pusat Kota Tokyo (Bagian Awal)"
    ),
    EN(
        "en", "English", "1 - First Part", "2 - Final Part", "Part",
        "Others (Ungrouped)", "Night Date in Tokyo", "A Night Date in Downtown Tokyo (First Part)"
    );

    fun numberedPart(number: String): String = "$partWord $number"

    companion object {
        fun fromCode(code: String?): AiOutputLanguage =
            entries.firstOrNull { it.code.equals(code?.lowercase(Locale.ROOT), ignoreCase = true) } ?: ID
    }
}
