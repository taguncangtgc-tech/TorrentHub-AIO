package com.torrenthub.aio.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import com.torrenthub.aio.R
import com.torrenthub.aio.data.AiChatClient
import com.torrenthub.aio.data.GeminiEngine
import com.torrenthub.aio.data.PikPakClient
import com.torrenthub.aio.model.PikPakDriveItem
import com.torrenthub.aio.model.TranslationProvider
import com.torrenthub.aio.util.AiOutputLanguage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

data class HubConfirm(val message: String, val onYes: () -> Unit)

const val PIKPAK_SAFE_DELAY_MS = 400L
private const val MOVE_BATCH_SIZE = 50
const val DUP_FOLDER_NAME = "_Duplikat"
const val TARGET_LANGUAGE_AUTO = "auto"

/** State AI Hub PikPak (Smart Renamer, Auto-Organize, Cek Duplikat). Disimpan di [AppViewModel]. */
class PikPakAiHub(val vm: AppViewModel, context: Context) {
    private val prefs = context.getSharedPreferences("pikpak_ai_hub", Context.MODE_PRIVATE)

    var visible by mutableStateOf(false)
    var folderId by mutableStateOf("")
        private set
    var folderName by mutableStateOf("")
        private set
    var tab by mutableIntStateOf(0)

    var busy by mutableStateOf(false)
        private set
    var status by mutableStateOf("")
    var progress by mutableStateOf<Float?>(null)
    var confirm by mutableStateOf<HubConfirm?>(null)
    var cancelRequested = false
        private set
    private var writing = false
    private var job: Job? = null

    var provider by mutableStateOf(
        AiChatClient.Provider.entries.firstOrNull { it.id == prefs.getString("provider", null) }
            ?: AiChatClient.Provider.GEMINI
    )
        private set
    var model by mutableStateOf(prefs.getString("model_${provider.id}", "").orEmpty())
        private set
    var fallbackModel by mutableStateOf(prefs.getString("fallback_${provider.id}", "").orEmpty())
        private set
    val availableModels = mutableStateListOf<String>()

    /** "auto" (ikut bahasa aplikasi), "en", atau "id". */
    var targetLanguage by mutableStateOf(prefs.getString("target_language", null) ?: TARGET_LANGUAGE_AUTO)
        private set

    val outputLanguage: AiOutputLanguage
        get() = AiOutputLanguage.fromCode(if (targetLanguage == TARGET_LANGUAGE_AUTO) vm.appLanguage.code else targetLanguage)

    fun selectTargetLanguage(value: String) {
        targetLanguage = value
        prefs.edit().putString("target_language", value).apply()
    }

    val renamer = PikPakRenamerState(this, prefs)
    val organize = PikPakOrganizeState(this)
    val duplicates = PikPakDuplicateState(this, context)

    val defaultModel: String
        get() = if (provider == AiChatClient.Provider.GEMINI) vm.geminiModel.ifBlank { GeminiEngine.DEFAULT_MODEL }
        else vm.openaiModel.ifBlank { "gpt-4o-mini" }

    fun selectProvider(next: AiChatClient.Provider) {
        provider = next
        model = prefs.getString("model_${next.id}", "").orEmpty()
        fallbackModel = prefs.getString("fallback_${next.id}", "").orEmpty()
        availableModels.clear()
        prefs.edit().putString("provider", next.id).apply()
    }

    fun updateModel(value: String) {
        model = value
        prefs.edit().putString("model_${provider.id}", value).apply()
    }

    fun updateFallbackModel(value: String) {
        fallbackModel = value
        prefs.edit().putString("fallback_${provider.id}", value).apply()
    }

    private fun apiKeys(): List<String> = GeminiEngine.parseKeys(
        if (provider == AiChatClient.Provider.GEMINI) vm.geminiKeysRaw else vm.openaiApiKey
    )

    val hasApiKey: Boolean get() = apiKeys().isNotEmpty()

    /** Kunci dan endpoint mengikuti pengaturan tab penerjemah. */
    fun aiConfig(modelName: String = model): AiChatClient.Config {
        val keys = apiKeys()
        if (keys.isEmpty()) throw IllegalStateException(vm.str(R.string.aihub_err_no_key))
        return AiChatClient.Config(
            provider = provider,
            keys = keys,
            model = modelName.trim().ifBlank { defaultModel },
            endpoint = if (provider == AiChatClient.Provider.GEMINI) vm.geminiEndpoint else vm.openaiEndpoint,
            relaxSafety = vm.geminiRelaxSafety
        )
    }

    fun loadModels() = launchJob {
        report(R.string.aihub_loading_models)
        val list = GeminiEngine.fetchAvailableModels(
            apiKeys(),
            if (provider == AiChatClient.Provider.GEMINI) TranslationProvider.GEMINI else TranslationProvider.OPENAI,
            if (provider == AiChatClient.Provider.GEMINI) vm.geminiEndpoint else vm.openaiEndpoint
        )
        availableModels.clear()
        availableModels.addAll(list)
        report(R.string.aihub_models_loaded, list.size)
    }

    fun open(id: String, name: String) {
        if (!busy && id != folderId) status = ""
        folderId = id
        folderName = name
        duplicates.onFolderChanged(id)
        visible = true
    }

    fun report(resId: Int, vararg args: Any) {
        status = vm.str(resId, *args)
    }

    /** Hanya satu pekerjaan berjalan. [writes] = pembatalan menunggu request tulis yang sedang berjalan selesai. */
    fun launchJob(writes: Boolean = false, block: suspend () -> Unit) {
        if (busy) return
        busy = true
        writing = writes
        cancelRequested = false
        progress = null
        job = vm.viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                report(R.string.aihub_cancelled)
                throw e
            } catch (e: Exception) {
                status = "❌ ${e.message ?: e.javaClass.simpleName}"
            } finally {
                busy = false
                progress = null
            }
        }
    }

    fun cancel() {
        if (!busy) return
        cancelRequested = true
        report(R.string.aihub_stopping)
        if (!writing) job?.cancel()
    }

    suspend fun listFolder(id: String): List<PikPakDriveItem> =
        PikPakClient.listAllItems(id, { vm.pikpakCreds }, vm::applyPikPakSession)

    /** Cari subfolder bernama [name] di [parentId], buat bila belum ada. */
    suspend fun ensureChildFolder(parentId: String, name: String): String {
        listFolder(parentId).firstOrNull { it.isFolder && it.name.trim().equals(name, ignoreCase = true) }
            ?.let { return it.id }
        val id = PikPakClient.createFolder(name, parentId, vm.pikpakCreds, vm::applyPikPakSession)
        delay(PIKPAK_SAFE_DELAY_MS)
        return id
    }

    /** Pindah per 50 file dengan jeda; [onMoved] dipanggil setelah tiap batch berhasil. */
    suspend fun moveInBatches(ids: List<String>, parentId: String, onMoved: (Set<String>) -> Unit) {
        ids.chunked(MOVE_BATCH_SIZE).forEachIndexed { index, chunk ->
            if (cancelRequested) return
            if (index > 0) delay(PIKPAK_SAFE_DELAY_MS)
            PikPakClient.moveFiles(chunk, parentId, vm.pikpakCreds, vm::applyPikPakSession)
            onMoved(chunk.toSet())
        }
    }

    fun refreshBrowser() = vm.loadPikPakDirectory()

    fun percent(done: Int, total: Int) {
        progress = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else null
    }

    fun reset() {
        job?.cancel()
        visible = false
        confirm = null
        status = ""
        folderId = ""
        renamer.reset()
        organize.reset()
        duplicates.reset()
    }
}

fun sameName(a: String, b: String): Boolean = a.trim().lowercase(Locale.ROOT) == b.trim().lowercase(Locale.ROOT)
