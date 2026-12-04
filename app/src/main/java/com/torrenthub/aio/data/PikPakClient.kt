package com.torrenthub.aio.data

import com.torrenthub.aio.model.PikPakCredentials
import com.torrenthub.aio.model.PikPakDriveItem
import com.torrenthub.aio.model.PikPakFolder
import com.torrenthub.aio.model.PikPakTaskInfo
import com.torrenthub.aio.model.StreamQuality
import com.torrenthub.aio.network.HttpClient
import com.torrenthub.aio.network.HttpStatusException
import com.torrenthub.aio.util.Formatters
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Locale

object PikPakClient {
    private const val DEFAULT_CLIENT_ID = "YUMx5nI8ZU8Ap8pm"

    private data class CaptchaProfile(
        val clientId: String,
        val clientVersion: String,
        val packageName: String,
        val salts: List<String>
    )

    private val WEB_V2_PROFILE = CaptchaProfile(
        clientId = "YUMx5nI8ZU8Ap8pm",
        clientVersion = "2.0.0",
        packageName = "mypikpak.com",
        salts = listOf(
            "C9qPpZLN8ucRTaTiUMWYS9cQvWOE", "+r6CQVxjzJV6LCV", "F", "pFJRC",
            "9WXYIDGrwTCz2OiVlgZa90qpECPD6olt", "/750aCr4lm/Sly/c", "RB+DT/gZCrbV", "",
            "CyLsf7hdkIRxRm215hl", "7xHvLi2tOYP0Y92b", "ZGTXXxu8E/MIWaEDB+Sm/", "1UI3",
            "E7fP5Pfijd+7K+t6Tg/NhuLq0eEUVChpJSkrKxpO", "ihtqpG6FMt65+Xk+tWUH2", "NhXXU9rg4XXdzo7u5o"
        )
    )

    private val WEB_V1_PROFILE = CaptchaProfile(
        clientId = "YUMx5nI8ZU8Ap8pm",
        clientVersion = "1.0.0",
        packageName = "mypikpak.com",
        salts = listOf(
            "mg3UtlOJ5/6WjxHsGXtAthe",
            "kRG2RIlL/eScz3oDbzeF1",
            "uOIOBDcR5QALlRUUK4JVoreEI0i3RG8ZiUf2hMOH",
            "wa+0OkzHAzpyZ0S/JAnHmF2BlMR9Y",
            "ZWV2OkSLoNkmbr58v0f6U3udtqUNP7XON",
            "Jg4cDxtvbmlakZIOpQN0oY1P0eYkA4xquMY9/xqwZE5sjrcHwufR",
            "XHfs",
            "S4/mRgYpWyNGEUxVsYBw8n//zlywe5Ga1R8ffWJSOPZnMqWb4w"
        )
    )

    private fun jwtSub(token: String): String = try {
        val seg = token.removePrefix("Bearer ").trim().split(".")[1]
        val bytes = android.util.Base64.decode(seg, android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP)
        JSONObject(String(bytes)).optString("sub")
    } catch (e: Exception) { "" }

    private fun normalizeDeviceId(raw: String, fallbackSeed: String): String {
        val cleaned = raw.trim().trim('"')
        if (cleaned.isBlank()) return Formatters.md5Hex("pikpak_dev_$fallbackSeed")
        // WebView localStorage stores deviceid like "wdi10.<64hex>"; strip prefix if present
        val withoutPrefix = if (cleaned.startsWith("wdi10.", ignoreCase = true)) {
            cleaned.substringAfter('.').take(32)
        } else {
            cleaned
        }
        return withoutPrefix.ifBlank { Formatters.md5Hex("pikpak_dev_$fallbackSeed") }
    }

    fun isCaptchaError(code: Int, body: String): Boolean =
        (code == 400 || code == 403 || code == 412) &&
            (body.contains("captcha", true) ||
                body.contains("Verification Code", true) ||
                body.contains("\"error_code\":9") ||
                body.contains("\"error_code\": 9") ||
                body.contains("4002") ||
                body.contains("invalid_request", true))

    /** Ambil x-captcha-token baru dari PikPak shield dengan fallback profil & deviceId. */
    suspend fun ensureCaptcha(creds: PikPakCredentials, action: String, force: Boolean = false): PikPakCredentials {
        val now = System.currentTimeMillis()
        if (!force && creds.captchaToken.isNotBlank() && creds.captchaExpiresAtMs > now) return creds
        val clientId = creds.clientId.ifBlank { DEFAULT_CLIENT_ID }
        val userId = jwtSub(creds.accessToken)
        val seed = userId.ifBlank { creds.accessToken.takeLast(24) }
        val normalizedDevId = normalizeDeviceId(creds.deviceId, seed)
        val rawDevId = creds.deviceId.trim().trim('"')
        val candidateDeviceIds = buildList {
            if (normalizedDevId.isNotBlank()) add(normalizedDevId)
            if (rawDevId.isNotBlank() && rawDevId != normalizedDevId) add(rawDevId)
            val md5Dev = Formatters.md5Hex("pikpak_dev_$seed")
            if (md5Dev !in this) add(md5Dev)
        }
        val profiles = listOf(WEB_V2_PROFILE, WEB_V1_PROFILE)

        for (devId in candidateDeviceIds) {
            for (profile in profiles) {
                val ts = System.currentTimeMillis().toString()
                var sign = clientId + profile.clientVersion + profile.packageName + devId + ts
                for (salt in profile.salts) sign = Formatters.md5Hex(sign + salt)
                val payload = JSONObject()
                    .put("client_id", clientId)
                    .put("action", action)
                    .put("device_id", devId)
                    .put("captcha_token", if (force) "" else creds.captchaToken)
                    .put("meta", JSONObject()
                        .put("captcha_sign", "1.$sign")
                        .put("client_version", profile.clientVersion)
                        .put("package_name", profile.packageName)
                        .put("user_id", userId)
                        .put("timestamp", ts))
                try {
                    val (code, text) = HttpClient.postJson(
                        "https://user.mypikpak.com/v1/shield/captcha/init",
                        payload.toString(),
                        headers = mapOf(
                            "Accept" to "application/json",
                            "Origin" to "https://mypikpak.com",
                            "Referer" to "https://mypikpak.com/",
                            "x-client-id" to clientId,
                            "x-device-id" to devId
                        )
                    )
                    if (code !in 200..299) continue
                    val obj = JSONObject(text)
                    val tok = obj.optString("captcha_token").trim()
                    if (tok.isNotBlank()) {
                        val exp = obj.optLong("expires_in", 300L).coerceAtLeast(30L)
                        return creds.copy(
                            clientId = clientId,
                            deviceId = devId,
                            captchaToken = tok,
                            captchaExpiresAtMs = System.currentTimeMillis() + (exp - 15) * 1000L
                        )
                    }
                } catch (_: Exception) {
                    // Try next profile / deviceId candidate
                }
            }
        }
        return creds.copy(clientId = clientId, deviceId = normalizedDevId)
    }

    private fun buildHeaders(creds: PikPakCredentials): Map<String, String> = buildMap {
        put("Accept", "application/json")
        put("Origin", "https://mypikpak.com")
        put("Referer", "https://mypikpak.com/")
        if (creds.accessToken.isNotBlank()) {
            val auth = if (creds.accessToken.startsWith("Bearer ", ignoreCase = true)) {
                creds.accessToken
            } else {
                "Bearer ${creds.accessToken}"
            }
            put("Authorization", auth)
        }
        put("x-client-id", creds.clientId.ifBlank { DEFAULT_CLIENT_ID })
        if (creds.deviceId.isNotBlank()) put("x-device-id", creds.deviceId)
        if (creds.captchaToken.isNotBlank()) put("x-captcha-token", creds.captchaToken)
    }

    fun parseWebViewLocalStorageJson(rawStorageJson: String, existing: PikPakCredentials): PikPakCredentials? {
        return try {
            val storage = JSONObject(rawStorageJson)
            var accessToken = ""
            var refreshToken = ""
            var clientId = existing.clientId
            var deviceId = existing.deviceId
            var captchaToken = existing.captchaToken
            var email = existing.userEmail

            val keys = storage.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val rawVal = storage.optString(k).orEmpty()
                if (rawVal.isBlank()) continue

                if (k.startsWith("credentials")) {
                    if (k.contains("_")) {
                        val cid = k.substringAfter("_").trim()
                        if (cid.isNotBlank()) clientId = cid
                    }
                    try {
                        val obj = JSONObject(rawVal)
                        val at = obj.optString("access_token")
                        val rt = obj.optString("refresh_token")
                        if (at.isNotBlank()) {
                            val tokenType = obj.optString("token_type", "Bearer")
                            accessToken = "$tokenType $at"
                        }
                        if (rt.isNotBlank()) refreshToken = rt
                    } catch (_: Exception) {}
                } else if (k.startsWith("captcha", ignoreCase = true)) {
                    try {
                        val obj = JSONObject(rawVal)
                        val ct = obj.optString("captcha_token").ifBlank { obj.optString("token") }
                        if (ct.isNotBlank()) captchaToken = ct
                    } catch (_: Exception) {
                        captchaToken = rawVal.trim('"')
                    }
                } else if (Regex("deviceid|device_id", RegexOption.IGNORE_CASE).containsMatchIn(k)) {
                    deviceId = rawVal.trim('"')
                } else if (k.contains("user", ignoreCase = true)) {
                    try {
                        val obj = JSONObject(rawVal)
                        val em = obj.optString("email").ifBlank { obj.optString("name") }
                        if (em.isNotBlank()) email = em
                    } catch (_: Exception) {}
                }
            }

            if (accessToken.isBlank()) null
            else existing.copy(
                accessToken = accessToken,
                refreshToken = refreshToken.ifBlank { existing.refreshToken },
                clientId = clientId.ifBlank { DEFAULT_CLIENT_ID },
                deviceId = deviceId.trim().trim('"'),
                captchaToken = captchaToken,
                captchaExpiresAtMs = 0L,
                userEmail = email
            )
        } catch (_: Exception) {
            null
        }
    }

    suspend fun refreshAccessToken(creds: PikPakCredentials): PikPakCredentials? {
        if (creds.refreshToken.isBlank()) return null
        val cid = creds.clientId.ifBlank { DEFAULT_CLIENT_ID }
        val payload = JSONObject()
            .put("client_id", cid)
            .put("grant_type", "refresh_token")
            .put("refresh_token", creds.refreshToken)

        val (code, text) = HttpClient.postJson(
            "https://user.mypikpak.com/v1/auth/token",
            payload.toString(),
            headers = buildHeaders(creds)
        )
        if (code !in 200..299) return null
        val obj = JSONObject(text)
        val newAccess = obj.optString("access_token")
        if (newAccess.isBlank()) return null
        val newRefresh = obj.optString("refresh_token").ifBlank { creds.refreshToken }
        val tokenType = obj.optString("token_type", "Bearer")
        return creds.copy(
            accessToken = "$tokenType $newAccess",
            refreshToken = newRefresh
        )
    }

    /* ================= GCID HASH & DIRECT SRT UPLOAD TO PIKPAK DRIVE ================= */
    fun calcGcid(bytes: ByteArray): String {
        val size = bytes.size.toLong()
        var blockSize = 0x40000 // 256 KiB
        while (size.toDouble() / blockSize > 0x200 && blockSize < 0x200000) {
            blockSize = blockSize shl 1
        }
        val totalSha1 = MessageDigest.getInstance("SHA-1")
        val blockSha1 = MessageDigest.getInstance("SHA-1")
        var offset = 0
        while (offset < bytes.size) {
            val len = minOf(blockSize, bytes.size - offset)
            blockSha1.reset()
            blockSha1.update(bytes, offset, len)
            totalSha1.update(blockSha1.digest())
            offset += len
        }
        if (bytes.isEmpty()) {
            blockSha1.reset()
            totalSha1.update(blockSha1.digest())
        }
        return totalSha1.digest().joinToString("") { "%02X".format(it) }
    }

    data class UploadFileResult(
        val ok: Boolean,
        val fileName: String,
        val errorMessage: String = "",
        val updatedCreds: PikPakCredentials? = null
    )

    suspend fun uploadSubtitleFile(
        fileName: String,
        content: String,
        creds: PikPakCredentials
    ): UploadFileResult {
        if (!creds.isLoggedIn) {
            return UploadFileResult(false, fileName, "Belum login ke akun PikPak.")
        }
        val bytes = content.toByteArray(Charsets.UTF_8)
        val gcid = calcGcid(bytes)
        var activeCreds = creds
        var refreshed = false
        var captchaRetried = false
        var rootFallbackTried = false

        while (true) {
            activeCreds = ensureCaptcha(activeCreds, "POST:/drive/v1/files")
            val reqJson = JSONObject()
                .put("kind", "drive#file")
                .put("name", fileName)
                .put("size", bytes.size)
                .put("hash", gcid)
                .put("upload_type", "UPLOAD_TYPE_FORM")

            if (activeCreds.targetFolderId.isNotBlank()) {
                reqJson.put("parent_id", activeCreds.targetFolderId)
            } else if (!rootFallbackTried) {
                reqJson.put("folder_type", "DOWNLOAD")
            } else {
                reqJson.put("parent_id", "")
            }

            val (code, respBody) = try {
                HttpClient.postJson(
                    "${activeCreds.apiOrigin}/drive/v1/files",
                    reqJson.toString(),
                    headers = buildHeaders(activeCreds)
                )
            } catch (e: Exception) {
                return UploadFileResult(false, fileName, e.message ?: "Gagal menghubungi PikPak", activeCreds)
            }

            if (code == 401 && !refreshed && activeCreds.refreshToken.isNotBlank()) {
                refreshed = true
                val nextCreds = refreshAccessToken(activeCreds)
                if (nextCreds != null) {
                    activeCreds = nextCreds
                    continue
                }
            }

            if (isCaptchaError(code, respBody) && !captchaRetried) {
                captchaRetried = true
                activeCreds = ensureCaptcha(activeCreds, "POST:/drive/v1/files", force = true)
                continue
            }

            if (code == 400 && activeCreds.targetFolderId.isBlank() && !rootFallbackTried && !isCaptchaError(code, respBody)) {
                rootFallbackTried = true
                continue
            }

            if (code !in 200..299) {
                return UploadFileResult(
                    false,
                    fileName,
                    HttpClient.buildErrorDetail(code, respBody),
                    if (activeCreds != creds) activeCreds else null
                )
            }

            val root = JSONObject(respBody)
            val fileObj = root.optJSONObject("file")
            val phase = fileObj?.optString("phase").orEmpty()
            val upType = root.optString("upload_type")

            // Instant GCID deduplication hit — file already complete on PikPak server!
            if (phase == "PHASE_TYPE_COMPLETE" || upType == "UPLOAD_TYPE_UNKNOWN") {
                return UploadFileResult(
                    true,
                    fileObj?.optString("name") ?: fileName,
                    updatedCreds = if (activeCreds != creds) activeCreds else null
                )
            }

            val formObj = root.optJSONObject("form")
                ?: return UploadFileResult(false, fileName, "Respons form upload PikPak kosong.")
            val formUrl = formObj.optString("url")
            val multiParts = formObj.optJSONObject("multi_parts") ?: JSONObject()
            val fields = LinkedHashMap<String, String>()
            val kIter = multiParts.keys()
            while (kIter.hasNext()) {
                val k = kIter.next()
                fields[k] = multiParts.optString(k)
            }

            val (ossCode, ossBody) = HttpClient.postMultipartForm(
                url = formUrl,
                fields = fields,
                fileFieldName = "file",
                fileName = fileName,
                fileBytes = bytes
            )
            if (ossCode !in 200..299) {
                return UploadFileResult(
                    false,
                    fileName,
                    "OSS Upload HTTP $ossCode: ${ossBody.take(120)}",
                    if (activeCreds != creds) activeCreds else null
                )
            }

            return UploadFileResult(
                true,
                fileObj?.optString("name") ?: fileName,
                updatedCreds = if (activeCreds != creds) activeCreds else null
            )
        }
    }

    /* ================= MAGNET CLOUD DOWNLOAD ================= */
    data class SendMagnetResult(
        val ok: Boolean,
        val addedCount: Int,
        val errorMessage: String = "",
        val updatedCreds: PikPakCredentials? = null
    )

    suspend fun sendMagnetsToCloud(
        magnets: List<String>,
        creds: PikPakCredentials
    ): SendMagnetResult {
        if (!creds.isLoggedIn) {
            return SendMagnetResult(false, 0, "Belum login ke akun PikPak. Buka tab PikPak untuk login dulu.")
        }
        val cleanList = magnets.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleanList.isEmpty()) return SendMagnetResult(false, 0, "Tidak ada tautan magnet.")

        var activeCreds = creds
        var refreshedOnce = false
        var captchaRetried = false
        val endpoint = "${activeCreds.apiOrigin}/drive/v1/files"
        var added = 0
        var lastErr = ""

        var idx = 0
        while (idx < cleanList.size) {
            val magnet = cleanList[idx]
            activeCreds = ensureCaptcha(activeCreds, "POST:/drive/v1/files")
            val payload = JSONObject()
                .put("kind", "drive#file")
                .put("name", "")
                .put("upload_type", "UPLOAD_TYPE_URL")
                .put("url", JSONObject().put("url", magnet))
                .put("params", JSONObject().put("from", "file"))

            if (activeCreds.targetFolderId.isNotBlank()) {
                payload.put("parent_id", activeCreds.targetFolderId)
            } else {
                payload.put("folder_type", "DOWNLOAD")
            }

            val (code, body) = try {
                HttpClient.postJson(endpoint, payload.toString(), headers = buildHeaders(activeCreds))
            } catch (e: Exception) {
                return SendMagnetResult(false, added, e.message ?: "Gagal menghubungi server PikPak", activeCreds)
            }

            if (code in 200..299) {
                added++
                idx++
                continue
            }

            if (isCaptchaError(code, body) && !captchaRetried) {
                captchaRetried = true
                activeCreds = ensureCaptcha(activeCreds, "POST:/drive/v1/files", force = true)
                continue
            }
            captchaRetried = false

            if (code == 401 && !refreshedOnce && activeCreds.refreshToken.isNotBlank()) {
                refreshedOnce = true
                val refreshed = refreshAccessToken(activeCreds)
                if (refreshed != null) {
                    activeCreds = refreshed
                    continue
                }
            }

            lastErr = HttpClient.buildErrorDetail(code, body)
            if (lastErr.contains("captcha", ignoreCase = true) || code == 403 || code == 412) {
                lastErr += " (Buka tab PikPak → 'Buka & Sinkron Ulang Sesi Web PikPak')"
            }
            break
        }

        return SendMagnetResult(
            ok = added == cleanList.size && added > 0,
            addedCount = added,
            errorMessage = lastErr,
            updatedCreds = if (activeCreds != creds) activeCreds else null
        )
    }

    /* ================= MINI FILE MANAGER & STREAMING LINKS ================= */
    suspend fun listFolders(parentId: String, creds: PikPakCredentials): List<PikPakFolder> {
        val filters = JSONObject()
            .put("trashed", JSONObject().put("eq", false))
            .put("kind", JSONObject().put("eq", "drive#folder"))
            .toString()
        val url = "${creds.apiOrigin}/drive/v1/files?parent_id=${Formatters.urlEncode(parentId)}&limit=100&filters=${Formatters.urlEncode(filters)}"
        val raw = HttpClient.getString(url, headers = buildHeaders(creds))
        val arr = JSONObject(raw).optJSONArray("files") ?: return emptyList()
        val out = mutableListOf<PikPakFolder>()
        for (i in 0 until arr.length()) {
            val f = arr.optJSONObject(i) ?: continue
            val kind = f.optString("kind")
            if (kind == "drive#folder") {
                out.add(PikPakFolder(id = f.optString("id"), name = f.optString("name"), kind = kind))
            }
        }
        return out
    }

    suspend fun listDirectoryItems(parentId: String, creds: PikPakCredentials): List<PikPakDriveItem> {
        val filters = JSONObject()
            .put("trashed", JSONObject().put("eq", false))
            .toString()
        val url = "${creds.apiOrigin}/drive/v1/files?parent_id=${Formatters.urlEncode(parentId)}&limit=100&filters=${Formatters.urlEncode(filters)}"
        val raw = try {
            HttpClient.getString(url, headers = buildHeaders(creds))
        } catch (e: HttpStatusException) {
            if (e.code == 401 && creds.refreshToken.isNotBlank()) {
                val refreshed = refreshAccessToken(creds) ?: throw e
                HttpClient.getString(url, headers = buildHeaders(refreshed))
            } else throw e
        }
        return parseDriveItems(JSONObject(raw)).sortedWith(
            compareByDescending<PikPakDriveItem> { it.isFolder }
                .thenBy { it.name.lowercase(Locale.ROOT) }
        )
    }

    private fun parseDriveItems(root: JSONObject): List<PikPakDriveItem> {
        val arr = root.optJSONArray("files") ?: return emptyList()
        val out = mutableListOf<PikPakDriveItem>()
        for (i in 0 until arr.length()) {
            val f = arr.optJSONObject(i) ?: continue
            out.add(
                PikPakDriveItem(
                    id = f.optString("id"),
                    name = f.optString("name"),
                    kind = f.optString("kind"),
                    size = f.optString("size").toLongOrNull() ?: f.optLong("size", 0L),
                    mimeType = f.optString("mime_type"),
                    modifiedTime = f.optString("modified_time").take(10),
                    thumbnailUrl = f.optString("thumbnail_link").takeIf { it.startsWith("http") }.orEmpty(),
                    durationSec = parseDurationSec(f),
                    iconUrl = f.optString("icon_link").takeIf { it.startsWith("http") }.orEmpty(),
                    modifiedAt = f.optString("modified_time")
                )
            )
        }
        return out
    }

    /** Durasi video dalam detik dari `params`, `video_media_metadata`, atau `medias`; 0 bila tidak ada. */
    private fun parseDurationSec(f: JSONObject): Long {
        fun JSONObject?.duration(): Long? =
            this?.optString("duration")?.toDoubleOrNull()?.toLong()?.takeIf { it > 0L }

        f.optJSONObject("params").duration()?.let { return it }
        f.optJSONObject("video_media_metadata").duration()?.let { return it }
        val medias = f.optJSONArray("medias") ?: return 0L
        for (i in 0 until medias.length()) {
            medias.optJSONObject(i)?.optJSONObject("video").duration()?.let { return it }
        }
        return 0L
    }

    /**
     * Satu halaman isi folder untuk sampul dan jumlah item. Sengaja tanpa refresh token atau
     * captcha: banyak folder diperiksa paralel, dan refresh token PikPak tidak aman dipakai ganda.
     */
    suspend fun peekFolder(folderId: String, creds: PikPakCredentials): DirectoryPage {
        val filters = JSONObject()
            .put("trashed", JSONObject().put("eq", false))
            .toString()
        val url = "${creds.apiOrigin}/drive/v1/files?parent_id=${Formatters.urlEncode(folderId)}" +
            "&limit=100&thumbnail_size=SIZE_MEDIUM&filters=${Formatters.urlEncode(filters)}"
        val root = JSONObject(HttpClient.getString(url, headers = buildHeaders(creds)))
        return DirectoryPage(parseDriveItems(root), root.optString("next_page_token").trim())
    }

    data class DirectoryPage(val items: List<PikPakDriveItem>, val nextPageToken: String)

    /**
     * Satu halaman isi folder. [onCredsChanged] dipanggil segera setelah token di-refresh,
     * supaya refresh token baru tidak hilang bila request ulang tetap gagal.
     */
    suspend fun listDirectoryPage(
        parentId: String,
        pageToken: String,
        creds: PikPakCredentials,
        onCredsChanged: (PikPakCredentials) -> Unit,
        thumbnailSize: String = "SIZE_MEDIUM"
    ): DirectoryPage {
        val filters = JSONObject()
            .put("trashed", JSONObject().put("eq", false))
            .toString()
        var url = "${creds.apiOrigin}/drive/v1/files?parent_id=${Formatters.urlEncode(parentId)}" +
            "&limit=100&thumbnail_size=$thumbnailSize&filters=${Formatters.urlEncode(filters)}"
        if (pageToken.isNotBlank()) url += "&page_token=${Formatters.urlEncode(pageToken)}"

        var activeCreds = creds
        var refreshed = false
        var captchaRetried = false
        while (true) {
            try {
                val root = JSONObject(HttpClient.getString(url, headers = buildHeaders(activeCreds)))
                return DirectoryPage(parseDriveItems(root), root.optString("next_page_token").trim())
            } catch (e: HttpStatusException) {
                if (e.code == 401 && !refreshed && activeCreds.refreshToken.isNotBlank()) {
                    refreshed = true
                    val next = refreshAccessToken(activeCreds)
                    if (next != null) {
                        activeCreds = next
                        onCredsChanged(next)
                        continue
                    }
                }
                if (isCaptchaError(e.code, e.rawBody.ifBlank { e.message }) && !captchaRetried) {
                    captchaRetried = true
                    activeCreds = ensureCaptcha(activeCreds, "GET:/drive/v1/files", force = true)
                    onCredsChanged(activeCreds)
                    continue
                }
                throw e
            }
        }
    }

    data class FileDirectLinks(
        val streamUrl: String,
        val downloadUrl: String,
        val updatedCreds: PikPakCredentials? = null,
        val qualities: List<StreamQuality> = emptyList(),
        val parentId: String = ""
    )

    /** File asli di urutan pertama, lalu hasil transcode dari resolusi tertinggi. */
    private fun parseStreamQualities(root: JSONObject, downloadUrl: String): List<StreamQuality> {
        var originUrl = ""
        var originHeight = 0
        val transcodes = mutableListOf<StreamQuality>()
        val medias = root.optJSONArray("medias")
        if (medias != null) {
            for (i in 0 until medias.length()) {
                val m = medias.optJSONObject(i) ?: continue
                val url = m.optJSONObject("link")?.optString("url").orEmpty()
                if (!url.startsWith("http")) continue
                val height = m.optJSONObject("video")?.optInt("height", 0) ?: 0
                if (m.optBoolean("is_origin", false)) {
                    if (originUrl.isBlank()) {
                        originUrl = url
                        originHeight = height
                    }
                    continue
                }
                val label = m.optString("resolution_name")
                    .ifBlank { if (height > 0) "${height}p" else m.optString("media_name") }
                    .ifBlank { "Stream ${i + 1}" }
                transcodes.add(StreamQuality(label = label, url = url, height = height))
            }
        }
        val original = originUrl.ifBlank { downloadUrl }
        val out = mutableListOf<StreamQuality>()
        if (original.isNotBlank()) {
            out.add(StreamQuality(label = "Original", url = original, height = originHeight, isOriginal = true))
        }
        out.addAll(
            transcodes.sortedByDescending { it.height }
                .distinctBy { it.label.lowercase(Locale.ROOT) }
                .filter { it.url != original }
        )
        return out
    }

    suspend fun fetchFileLinks(fileId: String, creds: PikPakCredentials): FileDirectLinks {
        val url = "${creds.apiOrigin}/drive/v1/files/${Formatters.urlEncode(fileId)}?usage=FETCH"
        var activeCreds = ensureCaptcha(creds, "GET:/drive/v1/files/{id}")
        var refreshed = false
        var captchaRetried = false

        var raw = ""
        while (true) {
            try {
                raw = HttpClient.getString(url, headers = buildHeaders(activeCreds))
                break
            } catch (e: HttpStatusException) {
                if (e.code == 401 && !refreshed && activeCreds.refreshToken.isNotBlank()) {
                    refreshed = true
                    val next = refreshAccessToken(activeCreds)
                    if (next != null) {
                        activeCreds = next
                        continue
                    }
                }
                if (isCaptchaError(e.code, e.rawBody.ifBlank { e.message }) && !captchaRetried) {
                    captchaRetried = true
                    activeCreds = ensureCaptcha(activeCreds, "GET:/drive/v1/files/{id}", force = true)
                    continue
                }
                throw e
            }
        }
        val root = JSONObject(raw)

        var downloadUrl = root.optString("web_content_link")
        val linksObj = root.optJSONObject("links")
        if (downloadUrl.isBlank() && linksObj != null) {
            downloadUrl = linksObj.optJSONObject("application/octet-stream")?.optString("url").orEmpty()
            if (downloadUrl.isBlank()) {
                val keys = linksObj.keys()
                while (keys.hasNext()) {
                    val cand = linksObj.optJSONObject(keys.next())?.optString("url").orEmpty()
                    if (cand.startsWith("http")) {
                        downloadUrl = cand
                        break
                    }
                }
            }
        }

        // Prefer medias[0].link.url for video streaming (better multi-range support in VLC/MX/MPV!)
        var streamUrl = ""
        val medias = root.optJSONArray("medias")
        if (medias != null) {
            for (i in 0 until medias.length()) {
                val mUrl = medias.optJSONObject(i)?.optJSONObject("link")?.optString("url").orEmpty()
                if (mUrl.startsWith("http")) {
                    streamUrl = mUrl
                    break
                }
            }
        }
        if (streamUrl.isBlank()) streamUrl = downloadUrl

        return FileDirectLinks(
            streamUrl = streamUrl,
            downloadUrl = downloadUrl.ifBlank { streamUrl },
            updatedCreds = if (activeCreds != creds) activeCreds else null,
            qualities = parseStreamQualities(root, downloadUrl),
            parentId = root.optString("parent_id")
        )
    }

    data class QuickStreamSubmitResult(
        val ok: Boolean,
        val taskId: String = "",
        val fileId: String = "",
        val phase: String = "",
        val progress: Int = 0,
        val taskName: String = "",
        val errorMessage: String = "",
        val updatedCreds: PikPakCredentials? = null
    )

    suspend fun addMagnetForQuickStream(
        magnet: String,
        creds: PikPakCredentials
    ): QuickStreamSubmitResult {
        val cleanMagnet = magnet.trim()
        if (!creds.isLoggedIn || cleanMagnet.isBlank()) {
            return QuickStreamSubmitResult(ok = false, errorMessage = "Invalid credentials or magnet")
        }

        var activeCreds = creds
        var refreshedOnce = false
        var captchaRetried = false
        val endpoint = "${activeCreds.apiOrigin}/drive/v1/files"

        while (true) {
            activeCreds = ensureCaptcha(activeCreds, "POST:/drive/v1/files")
            val payload = JSONObject()
                .put("kind", "drive#file")
                .put("name", "")
                .put("upload_type", "UPLOAD_TYPE_URL")
                .put("url", JSONObject().put("url", cleanMagnet))
                .put("params", JSONObject().put("from", "file"))

            if (activeCreds.targetFolderId.isNotBlank()) {
                payload.put("parent_id", activeCreds.targetFolderId)
            } else {
                payload.put("folder_type", "DOWNLOAD")
            }

            val (code, body) = try {
                HttpClient.postJson(endpoint, payload.toString(), headers = buildHeaders(activeCreds))
            } catch (e: Exception) {
                return QuickStreamSubmitResult(
                    ok = false,
                    errorMessage = e.message ?: "Network error",
                    updatedCreds = if (activeCreds != creds) activeCreds else null
                )
            }

            if (code in 200..299) {
                val root = try { JSONObject(body) } catch (_: Exception) { JSONObject() }
                val taskObj = root.optJSONObject("task")
                val fileObj = root.optJSONObject("file")
                val taskId = taskObj?.optString("id").orEmpty()
                val fileId = taskObj?.optString("file_id").orEmpty()
                    .ifBlank { fileObj?.optString("id").orEmpty() }
                val rawPhase = taskObj?.optString("phase").orEmpty()
                    .ifBlank { fileObj?.optString("phase").orEmpty() }
                val phase = rawPhase.removePrefix("PHASE_TYPE_").ifBlank {
                    if (fileId.isNotBlank() && taskObj == null) "COMPLETE" else "RUNNING"
                }
                val defaultPct = if (phase == "COMPLETE") 100 else 0
                val progress = taskObj?.optInt("progress", defaultPct) ?: defaultPct
                val taskName = taskObj?.optString("name").orEmpty()
                    .ifBlank { taskObj?.optString("file_name").orEmpty() }
                    .ifBlank { fileObj?.optString("name").orEmpty() }
                val errMsg = taskObj?.optString("message").orEmpty()

                return QuickStreamSubmitResult(
                    ok = true,
                    taskId = taskId,
                    fileId = fileId,
                    phase = phase,
                    progress = progress,
                    taskName = taskName,
                    errorMessage = errMsg,
                    updatedCreds = if (activeCreds != creds) activeCreds else null
                )
            }

            if (isCaptchaError(code, body) && !captchaRetried) {
                captchaRetried = true
                activeCreds = ensureCaptcha(activeCreds, "POST:/drive/v1/files", force = true)
                continue
            }

            if (code == 401 && !refreshedOnce && activeCreds.refreshToken.isNotBlank()) {
                refreshedOnce = true
                val refreshed = refreshAccessToken(activeCreds)
                if (refreshed != null) {
                    activeCreds = refreshed
                    continue
                }
            }

            return QuickStreamSubmitResult(
                ok = false,
                errorMessage = HttpClient.buildErrorDetail(code, body),
                updatedCreds = if (activeCreds != creds) activeCreds else null
            )
        }
    }

    private fun parseTaskJson(t: JSONObject): PikPakTaskInfo = PikPakTaskInfo(
        id = t.optString("id"),
        name = t.optString("name").ifBlank { t.optString("file_name", "Cloud Task") },
        phase = t.optString("phase").removePrefix("PHASE_TYPE_"),
        progress = t.optInt("progress", 0),
        fileSize = t.optString("file_size").toLongOrNull() ?: t.optLong("file_size", 0L),
        message = t.optString("message"),
        fileId = t.optString("file_id")
    )

    suspend fun pollOfflineTask(
        taskId: String,
        taskNameHint: String,
        creds: PikPakCredentials
    ): Pair<PikPakTaskInfo?, PikPakCredentials?> {
        var activeCreds = creds
        if (taskId.isNotBlank()) {
            val directUrl = "${activeCreds.apiOrigin}/drive/v1/tasks/${Formatters.urlEncode(taskId)}"
            try {
                val raw = try {
                    HttpClient.getString(directUrl, headers = buildHeaders(activeCreds))
                } catch (e: HttpStatusException) {
                    if (e.code == 401 && activeCreds.refreshToken.isNotBlank()) {
                        val refreshed = refreshAccessToken(activeCreds) ?: throw e
                        activeCreds = refreshed
                        HttpClient.getString(directUrl, headers = buildHeaders(activeCreds))
                    } else throw e
                }
                val root = JSONObject(raw)
                val taskJson = root.optJSONObject("task") ?: root
                if (taskJson.optString("id").isNotBlank() || taskJson.optString("phase").isNotBlank()) {
                    val info = parseTaskJson(taskJson)
                    if (info.phase != "COMPLETE" || info.fileId.isNotBlank()) {
                        return info to (if (activeCreds != creds) activeCreds else null)
                    }
                }
            } catch (_: Exception) {
                // Fall back to recent tasks query below
            }
        }

        return try {
            val filters = JSONObject()
                .put("type", JSONObject().put("in", "offline"))
                .put("phase", JSONObject().put("in", "PHASE_TYPE_RUNNING,PHASE_TYPE_PENDING,PHASE_TYPE_COMPLETE,PHASE_TYPE_ERROR"))
                .toString()
            val listUrl = "${activeCreds.apiOrigin}/drive/v1/tasks?type=offline&limit=30&filters=${Formatters.urlEncode(filters)}"
            val raw = try {
                HttpClient.getString(listUrl, headers = buildHeaders(activeCreds))
            } catch (e: HttpStatusException) {
                if (e.code == 401 && activeCreds.refreshToken.isNotBlank()) {
                    val refreshed = refreshAccessToken(activeCreds) ?: throw e
                    activeCreds = refreshed
                    HttpClient.getString(listUrl, headers = buildHeaders(activeCreds))
                } else throw e
            }
            val arr = JSONObject(raw).optJSONArray("tasks")
            var matched: PikPakTaskInfo? = null
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i)?.let(::parseTaskJson) ?: continue
                    if (taskId.isNotBlank() && item.id == taskId) {
                        matched = item
                        break
                    }
                    if (matched == null && taskNameHint.isNotBlank() && item.name.equals(taskNameHint, ignoreCase = true)) {
                        matched = item
                    }
                }
            }
            matched to (if (activeCreds != creds) activeCreds else null)
        } catch (_: Exception) {
            null to (if (activeCreds != creds) activeCreds else null)
        }
    }

    private suspend fun getDriveItemMetadata(fileId: String, creds: PikPakCredentials): PikPakDriveItem? {
        if (fileId.isBlank()) return null
        val url = "${creds.apiOrigin}/drive/v1/files/${Formatters.urlEncode(fileId)}"
        val raw = try {
            HttpClient.getString(url, headers = buildHeaders(creds))
        } catch (e: HttpStatusException) {
            if (e.code == 401 && creds.refreshToken.isNotBlank()) {
                val refreshed = refreshAccessToken(creds) ?: return null
                HttpClient.getString(url, headers = buildHeaders(refreshed))
            } else return null
        } catch (_: Exception) {
            return null
        }
        val f = try { JSONObject(raw) } catch (_: Exception) { return null }
        if (f.optString("id").isBlank()) return null
        val medias = f.optJSONArray("medias")
        val rawMime = f.optString("mime_type")
        val effectiveMime = if (rawMime.isBlank() && medias != null && medias.length() > 0) "video/mp4" else rawMime
        return PikPakDriveItem(
            id = f.optString("id"),
            name = f.optString("name"),
            kind = f.optString("kind"),
            size = f.optString("size").toLongOrNull() ?: f.optLong("size", 0L),
            mimeType = effectiveMime,
            modifiedTime = f.optString("modified_time").take(10)
        )
    }

    private suspend fun collectVideosRecursive(
        folderId: String,
        creds: PikPakCredentials,
        depth: Int = 0,
        maxDepth: Int = 3
    ): List<PikPakDriveItem> {
        val items = try {
            listDirectoryItems(folderId, creds)
        } catch (_: Exception) {
            emptyList()
        }
        val out = mutableListOf<PikPakDriveItem>()
        for (item in items) {
            if (item.isVideo) {
                out.add(item)
            } else if (item.isFolder && depth < maxDepth) {
                out.addAll(collectVideosRecursive(item.id, creds, depth + 1, maxDepth))
            }
        }
        return out
    }

    suspend fun resolveQuickStreamVideos(
        fileId: String,
        taskName: String,
        creds: PikPakCredentials
    ): List<PikPakDriveItem> {
        if (fileId.isNotBlank()) {
            val meta = getDriveItemMetadata(fileId, creds)
            if (meta != null) {
                if (!meta.isFolder) {
                    if (meta.isVideo) return listOf(meta)
                } else {
                    val nested = collectVideosRecursive(meta.id, creds)
                    if (nested.isNotEmpty()) return nested
                }
            }
        }

        // Fallback: check target download folder or "My Pack" in root by matching taskName
        val searchDirs = buildList {
            if (creds.targetFolderId.isNotBlank()) {
                add(creds.targetFolderId)
            } else {
                add("")
            }
        }
        for (dirId in searchDirs) {
            val dirItems = try { listDirectoryItems(dirId, creds) } catch (_: Exception) { emptyList() }
            if (taskName.isNotBlank()) {
                val directMatch = dirItems.firstOrNull { it.name.equals(taskName, ignoreCase = true) }
                if (directMatch != null) {
                    if (directMatch.isVideo) return listOf(directMatch)
                    if (directMatch.isFolder) {
                        val vids = collectVideosRecursive(directMatch.id, creds)
                        if (vids.isNotEmpty()) return vids
                    }
                }
            }
            if (dirId.isEmpty()) {
                val myPack = dirItems.firstOrNull {
                    it.isFolder && (it.name.equals("My Pack", ignoreCase = true) || it.name.contains("Cloud Download", ignoreCase = true))
                }
                if (myPack != null && taskName.isNotBlank()) {
                    val packItems = try { listDirectoryItems(myPack.id, creds) } catch (_: Exception) { emptyList() }
                    val packMatch = packItems.firstOrNull { it.name.equals(taskName, ignoreCase = true) }
                    if (packMatch != null) {
                        if (packMatch.isVideo) return listOf(packMatch)
                        if (packMatch.isFolder) {
                            val vids = collectVideosRecursive(packMatch.id, creds)
                            if (vids.isNotEmpty()) return vids
                        }
                    }
                }
            }
        }
        return emptyList()
    }

    /**
     * Filters out tiny promo/sample/ad clips when a main feature video exists,
     * while preserving multi-episode or multi-part videos.
     */
    fun filterSignificantVideos(videos: List<PikPakDriveItem>): List<PikPakDriveItem> {
        if (videos.size <= 1) return videos
        val maxSize = videos.maxOfOrNull { it.size } ?: 0L
        val promoRegex = Regex("(^|[\\s._\\-\\[\\(])(sample|trailer|promo|preview|featurette|宣传|广告|福利)([\\s._\\-\\]\\)]|$)", RegexOption.IGNORE_CASE)
        val significant = if (maxSize >= 60L * 1024 * 1024) {
            videos.filter { v ->
                val isTinyClip = v.size in 1L until (25L * 1024 * 1024) && v.size < maxSize / 5
                val isSmallPromo = v.size in 1L until (maxSize / 8) && promoRegex.containsMatchIn(v.name)
                !isTinyClip && !isSmallPromo
            }
        } else {
            videos
        }
        val finalList = significant.ifEmpty { videos }
        return finalList.sortedBy { it.name.lowercase(Locale.ROOT) }
    }

    /**
     * GET dengan satu kali refresh token (401) dan satu kali token captcha baru.
     * [onCredsChanged] dipanggil segera agar refresh token baru tidak hilang.
     */
    private suspend fun getWithSession(
        url: String,
        captchaAction: String,
        creds: PikPakCredentials,
        onCredsChanged: (PikPakCredentials) -> Unit
    ): String {
        var activeCreds = creds
        var refreshed = false
        var captchaRetried = false
        while (true) {
            try {
                return HttpClient.getString(url, headers = buildHeaders(activeCreds))
            } catch (e: HttpStatusException) {
                if (e.code == 401 && !refreshed && activeCreds.refreshToken.isNotBlank()) {
                    refreshed = true
                    val next = refreshAccessToken(activeCreds)
                    if (next != null) {
                        activeCreds = next
                        onCredsChanged(next)
                        continue
                    }
                }
                if (isCaptchaError(e.code, e.rawBody.ifBlank { e.message }) && !captchaRetried) {
                    captchaRetried = true
                    activeCreds = ensureCaptcha(activeCreds, captchaAction, force = true)
                    onCredsChanged(activeCreds)
                    continue
                }
                throw e
            }
        }
    }

    /** Seluruh isi folder (semua halaman). [creds] dibaca ulang tiap halaman agar token baru terpakai. */
    suspend fun listAllItems(
        parentId: String,
        creds: () -> PikPakCredentials,
        onCredsChanged: (PikPakCredentials) -> Unit
    ): List<PikPakDriveItem> {
        val out = LinkedHashMap<String, PikPakDriveItem>()
        val seenTokens = HashSet<String>()
        var token = ""
        do {
            val page = listDirectoryPage(parentId, token, creds(), onCredsChanged, "SIZE_MEDIUM")
            page.items.forEach { out[it.id] = it }
            token = page.nextPageToken
        } while (token.isNotBlank() && seenTokens.add(token))
        return out.values.toList()
    }

    /* ================= OPERASI TULIS FILE ================= */

    /**
     * Request tulis dengan satu kali refresh token (401) dan satu kali token captcha baru.
     * Kegagalan jaringan tidak diulang karena operasinya belum tentu gagal di server.
     */
    private suspend fun writeWithSession(
        method: String,
        path: String,
        captchaPath: String,
        body: JSONObject,
        creds: PikPakCredentials,
        onCredsChanged: (PikPakCredentials) -> Unit
    ): String {
        val action = "$method:$captchaPath"
        var activeCreds = ensureCaptcha(creds, action)
        if (activeCreds != creds) onCredsChanged(activeCreds)
        var refreshed = false
        var captchaRetried = false
        while (true) {
            val (code, text) = HttpClient.sendJson(
                method,
                "${activeCreds.apiOrigin}$path",
                body.toString(),
                headers = buildHeaders(activeCreds)
            )
            if (code in 200..299) return text
            if (code == 401 && !refreshed && activeCreds.refreshToken.isNotBlank()) {
                refreshed = true
                val next = refreshAccessToken(activeCreds)
                if (next != null) {
                    activeCreds = next
                    onCredsChanged(next)
                    continue
                }
            }
            if (isCaptchaError(code, text) && !captchaRetried) {
                captchaRetried = true
                activeCreds = ensureCaptcha(activeCreds, action, force = true)
                onCredsChanged(activeCreds)
                continue
            }
            throw HttpStatusException(code, HttpClient.buildErrorDetail(code, text), text)
        }
    }

    suspend fun renameFile(
        fileId: String,
        newName: String,
        creds: PikPakCredentials,
        onCredsChanged: (PikPakCredentials) -> Unit
    ) {
        require(fileId.isNotBlank() && newName.isNotBlank())
        val path = "/drive/v1/files/${Formatters.urlEncode(fileId)}"
        writeWithSession("PATCH", path, "/drive/v1/files/$fileId", JSONObject().put("name", newName), creds, onCredsChanged)
    }

    /** Mengembalikan ID folder baru. */
    suspend fun createFolder(
        name: String,
        parentId: String,
        creds: PikPakCredentials,
        onCredsChanged: (PikPakCredentials) -> Unit
    ): String {
        require(name.isNotBlank())
        val body = JSONObject().put("kind", "drive#folder").put("name", name).put("parent_id", parentId)
        val root = JSONObject(writeWithSession("POST", "/drive/v1/files", "/drive/v1/files", body, creds, onCredsChanged))
        val id = root.optJSONObject("file")?.optString("id").orEmpty().ifBlank { root.optString("id") }
        if (id.isBlank()) throw IllegalStateException("Folder \"$name\": server tidak mengembalikan ID")
        return id
    }

    suspend fun moveFiles(
        fileIds: List<String>,
        toParentId: String,
        creds: PikPakCredentials,
        onCredsChanged: (PikPakCredentials) -> Unit
    ) {
        require(fileIds.isNotEmpty())
        val body = JSONObject()
            .put("ids", org.json.JSONArray(fileIds))
            .put("to", JSONObject().put("parent_id", toParentId))
        writeWithSession("POST", "/drive/v1/files:batchMove", "/drive/v1/files:batchMove", body, creds, onCredsChanged)
    }

    /** Pindah ke Trash PikPak (masih bisa dipulihkan), bukan hapus permanen. */
    suspend fun trashFiles(
        fileIds: List<String>,
        creds: PikPakCredentials,
        onCredsChanged: (PikPakCredentials) -> Unit
    ) {
        require(fileIds.isNotEmpty())
        val body = JSONObject().put("ids", org.json.JSONArray(fileIds))
        writeWithSession("POST", "/drive/v1/files:batchTrash", "/drive/v1/files:batchTrash", body, creds, onCredsChanged)
    }

    /** Metadata satu file/folder, dipakai untuk membuka hasil tugas Cloud Download. */
    suspend fun getDriveItem(
        fileId: String,
        creds: PikPakCredentials,
        onCredsChanged: (PikPakCredentials) -> Unit
    ): PikPakDriveItem {
        val url = "${creds.apiOrigin}/drive/v1/files/${Formatters.urlEncode(fileId)}"
        val f = JSONObject(getWithSession(url, "GET:/drive/v1/files/$fileId", creds, onCredsChanged))
        return parseDriveItems(JSONObject().put("files", org.json.JSONArray().put(f))).first()
    }

    suspend fun listRecentOfflineTasks(
        creds: PikPakCredentials,
        onCredsChanged: (PikPakCredentials) -> Unit
    ): List<PikPakTaskInfo> {
        val filters = JSONObject()
            .put("type", JSONObject().put("in", "offline"))
            .put("phase", JSONObject().put("in", "PHASE_TYPE_RUNNING,PHASE_TYPE_PENDING,PHASE_TYPE_COMPLETE,PHASE_TYPE_ERROR"))
            .toString()
        val url = "${creds.apiOrigin}/drive/v1/tasks?type=offline&limit=30&filters=${Formatters.urlEncode(filters)}"
        val raw = getWithSession(url, "GET:/drive/v1/tasks", creds, onCredsChanged)
        val arr = JSONObject(raw).optJSONArray("tasks") ?: return emptyList()
        val out = mutableListOf<PikPakTaskInfo>()
        for (i in 0 until arr.length()) {
            val t = arr.optJSONObject(i) ?: continue
            out.add(parseTaskJson(t))
        }
        return out
    }
}
