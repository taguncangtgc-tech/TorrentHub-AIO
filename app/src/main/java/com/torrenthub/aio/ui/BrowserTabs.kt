package com.torrenthub.aio.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.torrenthub.aio.R
import com.torrenthub.aio.model.UserscriptMenuCmd

const val BROWSER_HOME_URL = "https://www.google.com"
const val BROWSER_MAX_TABS = 20

/** Tab yang dibuka halaman lain; URL pertamanya masih harus lolos pemeriksaan anti-popup. */
class PopupOrigin(val openerId: Long, val openerUrl: String, val fromLink: Boolean)

/** Satu tab Browser beserta cache WebView-nya. */
class BrowserTab(val id: Long, initialUrl: String, vm: AppViewModel) {
    var url by mutableStateOf(initialUrl)
    var title by mutableStateOf("")
    var isLoading by mutableStateOf(false)
    var progress by mutableIntStateOf(0)
    var canGoBack by mutableStateOf(false)
    var canGoForward by mutableStateOf(false)
    var blockedAdsCount by mutableIntStateOf(0)
    val activeScriptNames = mutableStateListOf<String>()
    val menuCommands = mutableStateListOf<UserscriptMenuCmd>()

    var openerId: Long? = null
    /** Terisi sampai URL pertama tab popup diperiksa. */
    var pendingPopup: PopupOrigin? = null
    /** true selama tab popup belum memuat halaman apa pun. */
    var isBlankPopup = false

    val holder = BrowserWebViewHolder(vm, this)
}

/** Daftar tab Browser. Disimpan di [AppViewModel] agar halaman tidak dimuat ulang saat berpindah layar. */
class BrowserTabsState(private val vm: AppViewModel, initialUrl: String) {
    private var nextId = 1L
    val tabs = mutableStateListOf<BrowserTab>()
    var activeId by mutableLongStateOf(0L)
        private set

    /** Peristiwa dari halaman yang ditampilkan sebagai dialog oleh layar Browser. */
    var interceptedMagnet by mutableStateOf<String?>(null)
    var interceptedScriptUrl by mutableStateOf<String?>(null)
    var longPressedLink by mutableStateOf<String?>(null)

    init {
        val first = create(initialUrl)
        tabs.add(first)
        activeId = first.id
    }

    val active: BrowserTab
        get() = tabs.firstOrNull { it.id == activeId } ?: tabs.first()

    private fun create(url: String) = BrowserTab(nextId++, url, vm)

    /** @return null bila batas jumlah tab tercapai. WebView dibuat saat tab pertama kali ditampilkan. */
    fun newTab(url: String = BROWSER_HOME_URL, opener: BrowserTab? = null): BrowserTab? {
        if (tabs.size >= BROWSER_MAX_TABS) {
            vm.emitToast(vm.str(R.string.toast_tab_limit, BROWSER_MAX_TABS))
            return null
        }
        val tab = create(url)
        tab.openerId = opener?.id
        // Tab turunan diletakkan tepat setelah induknya
        val at = opener?.let { tabs.indexOf(it) } ?: -1
        if (at >= 0) tabs.add(at + 1, tab) else tabs.add(tab)
        select(tab.id)
        return tab
    }

    fun select(id: Long) {
        if (id == activeId) return
        val next = tabs.firstOrNull { it.id == id } ?: return
        tabs.firstOrNull { it.id == activeId }?.holder?.pause()
        activeId = id
        next.holder.resume()
        vm.browserSelectedQuery = ""
        vm.persistBrowserUrl(next.url)
    }

    /** Menutup tab menghancurkan WebView-nya; tab terakhir diganti tab beranda baru. */
    fun close(id: Long) {
        val index = tabs.indexOfFirst { it.id == id }
        if (index < 0) return
        val tab = tabs[index]
        if (tabs.size == 1) {
            val fresh = create(BROWSER_HOME_URL)
            tabs.add(fresh)
            select(fresh.id)
        } else if (id == activeId) {
            val opener = tabs.firstOrNull { it.id == tab.openerId }
            select((opener ?: tabs[if (index > 0) index - 1 else 1]).id)
        }
        tabs.remove(tab)
        tab.holder.destroy()
    }

    fun closeAll() {
        val old = tabs.toList()
        val fresh = create(BROWSER_HOME_URL)
        tabs.add(fresh)
        activeId = fresh.id
        vm.browserSelectedQuery = ""
        tabs.removeAll(old)
        old.forEach { it.holder.destroy() }
    }

    /** Lepaskan WebView dari Activity (layar kunci atau Activity dihancurkan) tanpa membuang halaman. */
    fun detachFromActivity(appContext: Context) {
        tabs.forEach { it.holder.detach(appContext) }
    }

    fun destroyAll() {
        tabs.forEach { it.holder.destroy() }
    }
}
