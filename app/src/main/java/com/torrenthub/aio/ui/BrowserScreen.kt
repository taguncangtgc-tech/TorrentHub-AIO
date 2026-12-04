package com.torrenthub.aio.ui

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.torrenthub.aio.R
import com.torrenthub.aio.data.UserscriptManager
import com.torrenthub.aio.model.UserscriptItem
import com.torrenthub.aio.model.UserscriptMenuCmd
import com.torrenthub.aio.network.HttpClient
import com.torrenthub.aio.util.AdBlockHelper
import com.torrenthub.aio.util.ExternalPlayerHelper
import com.torrenthub.aio.util.Formatters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private const val SWIPE_SCROLL_HINT_JS = """
(function(){
  if (window.__thSwipeHintInstalled) return;
  window.__thSwipeHintInstalled = true;
  document.addEventListener('touchstart', function(e) {
    try {
      var canL = false, canR = false, interactive = false;
      var el = e.target;
      while (el && el !== document.body && el !== document.documentElement) {
        var tag = el.tagName || '';
        if (tag === 'INPUT' && el.type === 'range') { interactive = true; break; }
        var role = el.getAttribute && el.getAttribute('role');
        if (role === 'slider' || role === 'scrollbar') { interactive = true; break; }
        var sw = el.scrollWidth || 0, cw = el.clientWidth || 0;
        if (sw > cw + 24) {
          var ox = window.getComputedStyle(el).overflowX;
          if (ox === 'auto' || ox === 'scroll') {
            if (el.scrollLeft > 4) canL = true;
            if (el.scrollLeft + cw < sw - 4) canR = true;
            if (canL || canR) break;
          }
        }
        el = el.parentElement;
      }
      if (window.__thGmBridge && window.__thGmBridge.onTouchScrollHint) {
        window.__thGmBridge.onTouchScrollHint(canL, canR, interactive);
      }
    } catch (_) {}
  }, { passive: true, capture: true });
})();
"""

class SmartBrowserWebView(context: Context) : WebView(context) {
    private val minScrollableOverflowPx = (24f * resources.displayMetrics.density).toInt()
    private val edgeThresholdPx = (8f * resources.displayMetrics.density).toInt()

    fun canPanHorizontally(dx: Float): Boolean {
        val range = computeHorizontalScrollRange()
        val extent = computeHorizontalScrollExtent()
        if (range - extent <= minScrollableOverflowPx) return false
        val offset = computeHorizontalScrollOffset()
        return if (dx < 0f) {
            (range - extent - offset) > edgeThresholdPx
        } else {
            offset > edgeThresholdPx
        }
    }
}

@SuppressLint("ViewConstructor")
class SmartWebViewContainer(
    context: Context,
    private val holder: BrowserWebViewHolder
) : FrameLayout(context) {
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val decisionThreshold = (touchSlop * 0.45f).coerceAtLeast(6f)
    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L
    private var gestureDecided = false

    override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
        // Controlled strictly by SmartWebViewContainer gesture arbitration & allowTabSwipe setting.
    }

    private fun setPagerDisallowIntercept(disallow: Boolean) {
        parent?.requestDisallowInterceptTouchEvent(disallow)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (!holder.allowTabSwipe) {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_MOVE -> {
                    setPagerDisallowIntercept(true)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    setPagerDisallowIntercept(false)
                }
            }
            return super.dispatchTouchEvent(ev)
        }

        val wv = holder.webView
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                downTime = ev.eventTime
                gestureDecided = false
                holder.resetTouchScrollHints()
                setPagerDisallowIntercept(true)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                gestureDecided = true
                setPagerDisallowIntercept(true)
            }
            MotionEvent.ACTION_MOVE -> {
                if (ev.pointerCount > 1) {
                    gestureDecided = true
                    setPagerDisallowIntercept(true)
                } else if (!gestureDecided) {
                    val dx = ev.x - downX
                    val dy = ev.y - downY
                    val absDx = kotlin.math.abs(dx)
                    val absDy = kotlin.math.abs(dy)

                    if (absDx <= touchSlop && absDy <= touchSlop && (ev.eventTime - downTime) > 300L) {
                        gestureDecided = true
                        setPagerDisallowIntercept(true)
                    } else if (absDy > decisionThreshold && absDy >= absDx) {
                        gestureDecided = true
                        setPagerDisallowIntercept(true)
                    } else if (absDx > decisionThreshold && absDx > absDy) {
                        val domScrolls = if (dx < 0f) holder.domCanScrollRight else holder.domCanScrollLeft
                        val keepInWebView = (wv?.canPanHorizontally(dx) == true) ||
                            domScrolls ||
                            holder.domIsInteractiveHorizontal
                        gestureDecided = true
                        setPagerDisallowIntercept(keepInWebView)
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                gestureDecided = false
                setPagerDisallowIntercept(false)
            }
        }
        return super.dispatchTouchEvent(ev)
    }
}

class BrowserWebViewHolder(private val vm: AppViewModel, private val tab: BrowserTab) {
    var webView: SmartBrowserWebView? = null
        private set
    /** Naik bila WebView harus dibuat ulang (proses render mati). */
    var generation by mutableIntStateOf(0)
        private set
    private var contextWrapper: MutableContextWrapper? = null
    private var containerView: SmartWebViewContainer? = null
    private var docStartScriptHandler: ScriptHandler? = null
    private var adShieldScriptHandler: ScriptHandler? = null
    private var swipeHintScriptHandler: ScriptHandler? = null
    private val bridgeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** View.post tertunda selama WebView tidak terpasang, jadi tab latar memakai Handler utama. */
    private val main = Handler(Looper.getMainLooper())
    private var lastAppliedRevision: Int = -1
    private var lastAppliedShield: Boolean? = null
    private var destroyed = false

    val allowTabSwipe: Boolean get() = vm.browserTabSwipeEnabled
    @Volatile var domCanScrollLeft: Boolean = false
    @Volatile var domCanScrollRight: Boolean = false
    @Volatile var domIsInteractiveHorizontal: Boolean = false

    fun resetTouchScrollHints() {
        domCanScrollLeft = false
        domCanScrollRight = false
        domIsInteractiveHorizontal = false
    }

    fun syncDocumentStartScripts(context: Context) {
        val wv = webView ?: return
        val supportsDocStart = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        if (!supportsDocStart) return

        if (swipeHintScriptHandler == null) {
            swipeHintScriptHandler = WebViewCompat.addDocumentStartJavaScript(wv, SWIPE_SCROLL_HINT_JS, setOf("*"))
        }

        if (lastAppliedRevision != vm.userscriptRevision) {
            docStartScriptHandler?.remove()
            val bootstrap = UserscriptManager.buildDocumentBootstrapScript(context.applicationContext, vm.installedUserscripts)
            docStartScriptHandler = WebViewCompat.addDocumentStartJavaScript(wv, bootstrap, setOf("*"))
            lastAppliedRevision = vm.userscriptRevision
        }

        if (lastAppliedShield != vm.browserAdShieldEnabled) {
            adShieldScriptHandler?.remove()
            adShieldScriptHandler = if (vm.browserAdShieldEnabled) {
                WebViewCompat.addDocumentStartJavaScript(wv, AdBlockHelper.ANTI_POPUP_AND_COSMETIC_JS, setOf("*"))
            } else {
                null
            }
            lastAppliedShield = vm.browserAdShieldEnabled
        }
    }

    fun getOrCreateContainer(activityContext: Context): SmartWebViewContainer {
        if (destroyed) return SmartWebViewContainer(activityContext, this)
        val wv = ensureWebView(activityContext, loadInitial = true)
        contextWrapper?.baseContext = activityContext
        val container = containerView?.takeIf { it.context === activityContext }
            ?: SmartWebViewContainer(activityContext, this).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                (wv.parent as? ViewGroup)?.removeView(wv)
                addView(wv)
            }
        containerView = container
        (container.parent as? ViewGroup)?.removeView(container)
        syncDocumentStartScripts(activityContext)
        wv.onResume()
        return container
    }

    fun pause() {
        webView?.onPause()
    }

    fun resume() {
        webView?.onResume()
    }

    private fun removeContainer() {
        containerView?.let {
            (it.parent as? ViewGroup)?.removeView(it)
            it.removeAllViews()
        }
        containerView = null
    }

    fun detach(appContext: Context) {
        pause()
        removeContainer()
        contextWrapper?.baseContext = appContext
    }

    private fun releaseWebView() {
        removeContainer()
        webView?.let {
            (it.parent as? ViewGroup)?.removeView(it)
            it.stopLoading()
            it.destroy()
        }
        webView = null
        contextWrapper = null
        docStartScriptHandler = null
        adShieldScriptHandler = null
        swipeHintScriptHandler = null
        lastAppliedRevision = -1
        lastAppliedShield = null
    }

    fun destroy() {
        if (destroyed) return
        destroyed = true
        bridgeScope.cancel()
        main.removeCallbacksAndMessages(null)
        releaseWebView()
    }

    /** Tab popup yang ternyata hanya berisi magnet/unduhan tidak perlu dibiarkan kosong. */
    private fun closeIfBlankPopup() {
        if (tab.isBlankPopup) main.post { vm.browserTabs.close(tab.id) }
    }

    private fun interceptMagnet(url: String) {
        vm.browserTabs.interceptedMagnet = url
        closeIfBlankPopup()
    }

    private fun interceptUserscript(url: String) {
        vm.browserTabs.interceptedScriptUrl = url
        closeIfBlankPopup()
    }

    /** @return true bila URL pertama tab popup ditolak anti-popup; tabnya ditutup. */
    private fun rejectPopup(url: String): Boolean {
        val popup = tab.pendingPopup ?: return false
        if (!isWebUrl(url)) return false
        tab.pendingPopup = null
        if (!vm.browserAdShieldEnabled) return false
        // Tautan yang benar-benar diketuk boleh lintas domain; window.open skrip kena aturan ketat
        val blocked = if (popup.fromLink) {
            AdBlockHelper.isAdUrl(url, hostOf(popup.openerUrl))
        } else {
            AdBlockHelper.shouldBlockPopupWindow(url, popup.openerUrl, true, vm.browserAntiPopupStrict)
        }
        if (!blocked) return false
        vm.incrementBlockedAds(vm.browserTabs.tabs.firstOrNull { it.id == popup.openerId } ?: tab)
        main.post { vm.browserTabs.close(tab.id) }
        return true
    }

    private fun openPopupTab(view: WebView, isUserGesture: Boolean, resultMsg: Message?): Boolean {
        val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
        val hit = view.hitTestResult
        val fromLink = hit.type == WebView.HitTestResult.SRC_ANCHOR_TYPE ||
            hit.type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE
        val linkUrl = if (hit.type == WebView.HitTestResult.SRC_ANCHOR_TYPE) hit.extra.orEmpty() else ""
        if (linkUrl.startsWith("magnet:", ignoreCase = true) || linkUrl.startsWith("ed2k://", ignoreCase = true)) {
            interceptMagnet(linkUrl)
            return false
        }
        val openerUrl = view.url.orEmpty().ifBlank { tab.url }
        if (vm.browserAdShieldEnabled && (!isUserGesture || AdBlockHelper.isAdUrl(linkUrl, hostOf(openerUrl)))) {
            vm.incrementBlockedAds(tab)
            return false
        }
        val activityContext = contextWrapper?.baseContext ?: return false
        val child = vm.browserTabs.newTab(url = "", opener = tab) ?: return false
        child.isBlankPopup = true
        child.pendingPopup = PopupOrigin(tab.id, openerUrl, fromLink)
        // WebView untuk transport tidak boleh memuat apa pun lebih dulu
        transport.webView = child.holder.ensureWebView(activityContext, loadInitial = false)
        resultMsg.sendToTarget()
        return true
    }

    private fun offerLinkMenu(url: String?): Boolean {
        val clean = url?.trim().orEmpty()
        if (!isWebUrl(clean)) return false
        vm.browserTabs.longPressedLink = clean
        return true
    }

    private fun onLinkLongPress(view: WebView): Boolean {
        val hit = view.hitTestResult
        return when (hit.type) {
            WebView.HitTestResult.SRC_ANCHOR_TYPE -> offerLinkMenu(hit.extra)
            WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                // extra berisi URL gambar; alamat tautannya harus diminta terpisah
                val reply = object : Handler(Looper.getMainLooper()) {
                    override fun handleMessage(msg: Message) {
                        offerLinkMenu(msg.data.getString("url"))
                    }
                }
                view.requestFocusNodeHref(reply.obtainMessage())
                true
            }
            else -> false
        }
    }

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    private fun ensureWebView(activityContext: Context, loadInitial: Boolean): SmartBrowserWebView {
        webView?.let { return it }
        val appCtx = activityContext.applicationContext
        // Context dibungkus agar WebView bisa bertahan saat Activity berganti
        val wrapper = MutableContextWrapper(activityContext)
        val wv = SmartBrowserWebView(wrapper).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.loadsImagesAutomatically = true
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            settings.setSupportMultipleWindows(true)
            settings.javaScriptCanOpenWindowsAutomatically = false
            settings.userAgentString = HttpClient.DEFAULT_UA

            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

            addJavascriptInterface(
                object {
                    @JavascriptInterface
                    fun onTouchScrollHint(canLeft: Boolean, canRight: Boolean, interactive: Boolean) {
                        domCanScrollLeft = canLeft
                        domCanScrollRight = canRight
                        domIsInteractiveHorizontal = interactive
                    }

                    @JavascriptInterface
                    fun onTextSelected(text: String, isCopy: Boolean) {
                        val clean = text.trim()
                        if (clean.length in 2..180) {
                            main.post {
                                if (vm.browserTabs.activeId != tab.id) return@post
                                vm.browserSelectedQuery = clean
                                if (isCopy) {
                                    vm.emitToast(vm.str(R.string.toast_text_selected_hint))
                                }
                            }
                        }
                    }

                    @JavascriptInterface
                    fun setValue(scriptId: String, key: String, rawJsonValue: String) {
                        UserscriptManager.setScriptValue(appCtx, scriptId, key, rawJsonValue)
                    }

                    @JavascriptInterface
                    fun deleteValue(scriptId: String, key: String) {
                        UserscriptManager.deleteScriptValue(appCtx, scriptId, key)
                    }

                    @JavascriptInterface
                    fun setClipboard(text: String) {
                        main.post {
                            val cm = appCtx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("Userscript", text))
                        }
                    }

                    @JavascriptInterface
                    fun openUrlInBrowser(targetUrl: String) {
                        if (targetUrl.startsWith("http://", ignoreCase = true) ||
                            targetUrl.startsWith("https://", ignoreCase = true)
                        ) {
                            main.post { webView?.loadUrl(targetUrl) }
                        }
                    }

                    @JavascriptInterface
                    fun onScriptActivated(scriptId: String, scriptName: String) {
                        main.post {
                            if (scriptName !in tab.activeScriptNames) {
                                tab.activeScriptNames.add(scriptName)
                            }
                        }
                    }

                    @JavascriptInterface
                    fun registerMenuCommand(scriptId: String, scriptName: String, cmdId: String, caption: String) {
                        main.post {
                            if (tab.menuCommands.none { it.cmdId == cmdId }) {
                                tab.menuCommands.add(
                                    UserscriptMenuCmd(scriptId, scriptName, cmdId, caption)
                                )
                            }
                        }
                    }

                    @JavascriptInterface
                    fun onPopupBlocked(blockedUrl: String) {
                        main.post { vm.incrementBlockedAds(tab) }
                    }

                    @JavascriptInterface
                    fun xmlHttpRequest(reqId: String, optionsJson: String, pageUrl: String) {
                        bridgeScope.launch {
                            val resJson = UserscriptManager.executeGmXhr(optionsJson, pageUrl)
                            withContext(Dispatchers.Main) {
                                val js = "window.__thGmOnXhrDone && window.__thGmOnXhrDone(${JSONObject.quote(reqId)}, ${JSONObject.quote(resJson)});"
                                evaluateJavascript(js, null)
                            }
                        }
                    }
                },
                "__thGmBridge"
            )

            setDownloadListener { dlUrl, userAgent, contentDisposition, mimetype, contentLength ->
                val cleanUrl = dlUrl?.trim().orEmpty()
                if (cleanUrl.isBlank()) return@setDownloadListener
                if (cleanUrl.startsWith("magnet:", ignoreCase = true) || cleanUrl.startsWith("ed2k://", ignoreCase = true)) {
                    main.post { interceptMagnet(cleanUrl) }
                    return@setDownloadListener
                }
                val cleanPath = cleanUrl.substringBefore('?').substringBefore('#')
                if (cleanPath.endsWith(".user.js", ignoreCase = true)) {
                    main.post { interceptUserscript(cleanUrl) }
                    return@setDownloadListener
                }
                val ref = this.url ?: tab.url
                main.post {
                    vm.startBrowserFileDownload(
                        url = cleanUrl,
                        userAgent = userAgent,
                        contentDisposition = contentDisposition,
                        mimeType = mimetype,
                        contentLength = contentLength,
                        referer = ref
                    )
                    closeIfBlankPopup()
                }
            }

            setOnLongClickListener { onLinkLongPress(this) }

            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    tab.progress = newProgress
                    tab.isLoading = newProgress in 1..99
                }

                override fun onReceivedTitle(view: WebView?, title: String?) {
                    tab.title = title.orEmpty()
                }

                override fun onCreateWindow(
                    view: WebView?,
                    isDialog: Boolean,
                    isUserGesture: Boolean,
                    resultMsg: Message?
                ): Boolean = view != null && openPopupTab(view, isUserGesture, resultMsg)

                override fun onCloseWindow(window: WebView?) {
                    main.post { vm.browserTabs.close(tab.id) }
                }
            }
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?
                ): WebResourceResponse? {
                    if (request != null && vm.browserAdShieldEnabled) {
                        val reqUrl = request.url?.toString().orEmpty()
                        val pageHost = hostOf(tab.url)
                        if (AdBlockHelper.isAdUrl(reqUrl, pageHost)) {
                            main.post { vm.incrementBlockedAds(tab) }
                            return AdBlockHelper.emptyResponse()
                        }
                    }
                    return super.shouldInterceptRequest(view, request)
                }

                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    val url = request?.url?.toString().orEmpty()
                    if (url.isBlank()) return false

                    if (url.startsWith("magnet:", ignoreCase = true) || url.startsWith("ed2k://", ignoreCase = true)) {
                        interceptMagnet(url)
                        return true
                    }

                    val cleanPath = url.substringBefore('?').substringBefore('#')
                    if (cleanPath.endsWith(".user.js", ignoreCase = true)) {
                        interceptUserscript(url)
                        return true
                    }

                    if (!url.startsWith("http://", ignoreCase = true) &&
                        !url.startsWith("https://", ignoreCase = true)
                    ) {
                        if (vm.browserAdShieldEnabled) {
                            vm.incrementBlockedAds(tab)
                        }
                        closeIfBlankPopup()
                        return true
                    }

                    if (rejectPopup(url)) return true

                    if (vm.browserAdShieldEnabled && request != null) {
                        val curUrl = view?.url?.takeIf { it.isNotBlank() } ?: tab.url
                        if (AdBlockHelper.shouldBlockNavigation(
                                targetUrl = url,
                                currentPageUrl = curUrl,
                                isUserGesture = request.hasGesture(),
                                isRedirect = request.isRedirect,
                                strictAntiPopup = vm.browserAntiPopupStrict
                            )
                        ) {
                            vm.incrementBlockedAds(tab)
                            return true
                        }
                    }
                    return false
                }

                override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                    syncHistoryState(view)
                }

                override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                    // Tanpa penanganan ini aplikasi ikut tertutup; WebView dibuat ulang saat tab tampil
                    main.post {
                        releaseWebView()
                        generation++
                    }
                    return true
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                    if (url != null && isWebUrl(url)) {
                        if (rejectPopup(url)) return
                        tab.isBlankPopup = false
                    }
                    tab.activeScriptNames.clear()
                    tab.menuCommands.clear()
                    if (!url.isNullOrBlank()) {
                        vm.saveBrowserTabUrl(tab, url)
                    }
                    syncHistoryState(view)

                    if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) && view != null) {
                        view.evaluateJavascript(SWIPE_SCROLL_HINT_JS, null)
                        if (vm.browserAdShieldEnabled) {
                            view.evaluateJavascript(AdBlockHelper.ANTI_POPUP_AND_COSMETIC_JS, null)
                        }
                        val bootstrap = UserscriptManager.buildDocumentBootstrapScript(appCtx, vm.installedUserscripts)
                        view.evaluateJavascript(bootstrap, null)
                    }
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    if (!url.isNullOrBlank()) {
                        vm.saveBrowserTabUrl(tab, url)
                    }
                    tab.isLoading = false
                    syncHistoryState(view)

                    if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) && view != null) {
                        view.evaluateJavascript(SWIPE_SCROLL_HINT_JS, null)
                        val bootstrap = UserscriptManager.buildDocumentBootstrapScript(appCtx, vm.installedUserscripts)
                        view.evaluateJavascript(bootstrap, null)
                    }
                }
            }
        }

        contextWrapper = wrapper
        webView = wv
        syncDocumentStartScripts(activityContext)
        if (loadInitial) wv.loadUrl(tab.url.ifBlank { BROWSER_HOME_URL })
        return wv
    }

    private fun syncHistoryState(view: WebView?) {
        tab.canGoBack = view?.canGoBack() == true
        tab.canGoForward = view?.canGoForward() == true
    }
}

private fun isWebUrl(url: String): Boolean =
    url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)

private fun hostOf(url: String): String =
    try { Uri.parse(url).host.orEmpty() } catch (_: Exception) { "" }
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BrowserScreen(vm: AppViewModel, isActive: Boolean = true) {
    val p = AppTheme.palette
    val browser = vm.browserTabs
    val tab = browser.active
    val holder = tab.holder
    val hasOpener = browser.tabs.any { it.id == tab.openerId }
    val context = LocalContext.current
    val activityContext = LocalView.current.context
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()

    var addressInput by remember(tab.id, tab.url) { mutableStateOf(tab.url) }
    var showTabsSheet by remember { mutableStateOf(false) }
    var showBookmarksDialog by remember { mutableStateOf(false) }
    var showUserscriptsDialog by remember { mutableStateOf(false) }
    var showDetectDialog by remember { mutableStateOf(false) }
    var detectedCandidates by remember { mutableStateOf<List<String>>(emptyList()) }

    var pendingInstallScriptCode by remember { mutableStateOf<String?>(null) }
    var pendingInstallScriptMeta by remember { mutableStateOf<UserscriptItem?>(null) }
    var pendingInstallSourceUrl by remember { mutableStateOf("") }

    val scriptUrlRequest = browser.interceptedScriptUrl
    LaunchedEffect(scriptUrlRequest) {
        val scriptUrl = scriptUrlRequest ?: return@LaunchedEffect
        // Unduhan jalan di scope layar: mengosongkan permintaan akan membatalkan efek ini
        scope.launch {
            vm.emitToast(vm.str(R.string.toast_checking_script))
            try {
                val code = HttpClient.getString(scriptUrl, timeoutSec = 25L)
                if (code.isNotBlank()) {
                    pendingInstallSourceUrl = scriptUrl
                    pendingInstallScriptCode = code
                    pendingInstallScriptMeta = UserscriptManager.parseMetadata(code, scriptUrl)
                }
            } catch (e: Exception) {
                vm.emitToast(vm.str(R.string.toast_download_failed, e.message ?: "Error"))
            }
        }
        browser.interceptedScriptUrl = null
    }
    DisposableEffect(context, isActive) {
        if (!isActive) {
            return@DisposableEffect onDispose {}
        }
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val listener = ClipboardManager.OnPrimaryClipChangedListener {
            val text = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
            if (text.length in 2..180 &&
                !text.startsWith("http://", ignoreCase = true) &&
                !text.startsWith("https://", ignoreCase = true) &&
                !text.startsWith("magnet:", ignoreCase = true)
            ) {
                vm.browserSelectedQuery = text
            }
        }
        cm.addPrimaryClipChangedListener(listener)
        onDispose {
            cm.removePrimaryClipChangedListener(listener)
        }
    }

    LaunchedEffect(tab.id, vm.userscriptRevision, vm.browserAdShieldEnabled) {
        holder.syncDocumentStartScripts(activityContext)
    }

    // Di halaman pertama tab turunan, Back menutup tab dan kembali ke tab induk
    fun goBack() {
        val wv = holder.webView
        if (wv?.canGoBack() == true) wv.goBack() else if (hasOpener) browser.close(tab.id)
    }

    BackHandler(enabled = isActive && (tab.canGoBack || hasOpener)) {
        goBack()
    }

    fun navigateInput(raw: String) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return
        focusManager.clearFocus()
        val finalUrl = when {
            trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true) -> trimmed
            !trimmed.contains(' ') && trimmed.contains('.') -> "https://$trimmed"
            else -> "https://www.google.com/search?q=${Formatters.urlEncode(trimmed)}"
        }
        holder.webView?.loadUrl(finalUrl)
    }

    fun runOneClickPageDetector() {
        val wv = holder.webView
        val fallbackList = mutableListOf<String>()
        Formatters.extractVideoCode(tab.url).takeIf { it.isNotBlank() }?.let { fallbackList.add(it) }
        Formatters.extractVideoCode(tab.title).takeIf { it.isNotBlank() && it !in fallbackList }?.let { fallbackList.add(it) }
        tab.title
            .replace(Regex("\\s*[-|–—·•]\\s*(Watch|Free|Online|IMDb|JavDB|MissAV|MyDramaList|YouTube|Google|Wikipedia).*$", RegexOption.IGNORE_CASE), "")
            .trim()
            .takeIf { it.length in 2..120 && it !in fallbackList }
            ?.let { fallbackList.add(it) }

        if (wv == null) {
            detectedCandidates = fallbackList
            showDetectDialog = true
            return
        }

        wv.evaluateJavascript("window.__thDetectPageCandidates ? window.__thDetectPageCandidates() : '[]'") { raw ->
            val list = mutableListOf<String>()
            try {
                val jsonStr = org.json.JSONTokener(raw).nextValue()?.toString().orEmpty()
                val arr = JSONArray(jsonStr)
                for (i in 0 until arr.length()) {
                    val s = arr.optString(i).trim()
                    if (s.isNotBlank() && s !in list) list.add(s)
                }
            } catch (_: Exception) {}
            fallbackList.forEach { if (it !in list) list.add(it) }
            detectedCandidates = list
            showDetectDialog = true
        }
    }

    val importScriptLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch(Dispatchers.IO) {
            try {
                val content = context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.readText().orEmpty()
                if (content.isNotBlank()) {
                    withContext(Dispatchers.Main) {
                        vm.installOrUpdateUserscript(content)
                        holder.webView?.reload()
                    }
                }
            } catch (e: Exception) {
                vm.emitToast(vm.str(R.string.toast_read_file_failed, e.message ?: "Error"))
            }
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val wideLayout = maxWidth > 600.dp
        Column(modifier = Modifier.fillMaxSize()) {
            // Top Compact Address & Toolbar
            Surface(color = p.barSurface) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        IconButton(
                            onClick = { goBack() },
                            enabled = tab.canGoBack || hasOpener,
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.cd_back), modifier = Modifier.size(19.dp))
                        }

                        OutlinedTextField(
                            value = addressInput,
                            onValueChange = { addressInput = it },
                            singleLine = true,
                            placeholder = { Text(stringResource(R.string.browser_url_placeholder), fontSize = 12.sp) },
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                            keyboardActions = KeyboardActions(onGo = { navigateInput(addressInput) }),
                            trailingIcon = {
                                if (addressInput.isNotEmpty()) {
                                    IconButton(onClick = { addressInput = "" }, modifier = Modifier.size(28.dp)) {
                                        Icon(Icons.Default.Clear, contentDescription = stringResource(R.string.cd_clear), modifier = Modifier.size(16.dp))
                                    }
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 44.dp),
                            shape = RoundedCornerShape(10.dp),
                            textStyle = LocalTextStyle.current.copy(fontSize = 12.5.sp)
                        )

                        IconButton(
                            onClick = {
                                if (tab.isLoading) holder.webView?.stopLoading()
                                else holder.webView?.reload()
                            },
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(
                                if (tab.isLoading) Icons.Default.Close else Icons.Default.Refresh,
                                contentDescription = stringResource(R.string.cd_refresh),
                                modifier = Modifier.size(19.dp),
                                tint = p.textPrimary
                            )
                        }

                        BrowserTabCountButton(browser.tabs.size) {
                            focusManager.clearFocus()
                            showTabsSheet = true
                        }

                        IconButton(
                            onClick = { vm.showSettingsDialog = true },
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(
                                Icons.Default.Settings,
                                contentDescription = stringResource(R.string.cd_settings),
                                modifier = Modifier.size(19.dp),
                                tint = p.textPrimary
                            )
                        }
                    }

                    if (wideLayout) BrowserTabStrip(browser)

                    // Second compact action strip
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 8.dp, end = 8.dp, bottom = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Surface(
                                color = Color(0xFF0F766E),
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.clickable { runOneClickPageDetector() }
                            ) {
                                Text(
                                    stringResource(R.string.browser_btn_detect),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
                                )
                            }

                            Surface(
                                color = p.subCardSurface,
                                shape = RoundedCornerShape(8.dp),
                                border = BorderStroke(1.dp, p.borderColor),
                                modifier = Modifier.clickable { showBookmarksDialog = true }
                            ) {
                                Text(
                                    stringResource(R.string.browser_btn_bookmark),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = p.accentAmber,
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
                                )
                            }
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                            val activeDl = vm.activeDownloadsCount
                            Surface(
                                color = if (activeDl > 0) p.accentBlue.copy(alpha = if (p.isLight) 0.16f else 0.25f) else p.subCardSurface,
                                shape = RoundedCornerShape(8.dp),
                                border = BorderStroke(1.dp, if (activeDl > 0) p.accentBlue else p.borderColor),
                                modifier = Modifier.clickable { vm.showDownloadManagerDialog = true }
                            ) {
                                Text(
                                    text = if (vm.downloadRecords.isNotEmpty()) {
                                        stringResource(R.string.browser_btn_downloads, vm.downloadRecords.size)
                                    } else {
                                        stringResource(R.string.browser_btn_downloads_idle)
                                    },
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (activeDl > 0) p.accentBlue else p.textPrimary,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                                )
                            }

                            val activeCount = vm.activePageScriptNames.size
                            Surface(
                                color = if (activeCount > 0) Color(0xFF4C1D95) else p.subCardSurface,
                                shape = RoundedCornerShape(8.dp),
                                border = if (activeCount > 0) null else BorderStroke(1.dp, p.borderColor),
                                modifier = Modifier.clickable { showUserscriptsDialog = true }
                            ) {
                                Text(
                                    stringResource(R.string.browser_btn_script) + (if (activeCount > 0) " ($activeCount)" else ""),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (activeCount > 0) Color(0xFFE9D5FF) else p.textPrimary,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                                )
                            }

                            Surface(
                                color = if (vm.browserAdShieldEnabled) p.accentGreen.copy(alpha = if (p.isLight) 0.15f else 0.22f) else p.chipBg,
                                shape = RoundedCornerShape(8.dp),
                                border = BorderStroke(1.dp, if (vm.browserAdShieldEnabled) p.accentGreen else p.borderColor),
                                modifier = Modifier.clickable {
                                    vm.toggleBrowserAdShield(!vm.browserAdShieldEnabled)
                                    holder.webView?.reload()
                                }
                            ) {
                                Text(
                                    text = if (vm.browserAdShieldEnabled) {
                                        stringResource(R.string.browser_adblock_badge_on, tab.blockedAdsCount)
                                    } else {
                                        stringResource(R.string.browser_adblock_badge_off)
                                    },
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (vm.browserAdShieldEnabled) p.accentGreen else p.textMuted,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                                )
                            }
                        }
                    }

                    if (tab.isLoading) {
                        LinearProgressIndicator(
                            progress = { (tab.progress / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(2.dp),
                            color = p.accentBlue,
                            trackColor = Color.Transparent
                        )
                    } else {
                        HorizontalDivider(color = p.borderColor, thickness = 1.dp)
                    }
                }
            }

            // WebView per tab disimpan di holder; AndroidView hanya memasang milik tab aktif
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                key(tab.id, holder.generation) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { holder.getOrCreateContainer(activityContext) }
                    )
                }
            }
        }

        // Floating Action Card when user selects or copies movie title / code!
        val selText = vm.browserSelectedQuery.trim()
        if (selText.isNotEmpty()) {
            val extractedCode = remember(selText) { Formatters.extractVideoCode(selText) }
            Surface(
                color = p.cardSurface.copy(alpha = 0.98f),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, p.borderColor),
                tonalElevation = 8.dp,
                shadowElevation = 12.dp,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 12.dp, vertical = 12.dp)
                    .fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                stringResource(R.string.browser_selected_label),
                                fontSize = 10.5.sp,
                                color = p.accentBlue,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                selText,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = p.textPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        IconButton(
                            onClick = { vm.browserSelectedQuery = "" },
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(Icons.Default.Close, contentDescription = stringResource(R.string.cd_close), tint = p.textMuted, modifier = Modifier.size(18.dp))
                        }
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Button(
                            onClick = { vm.searchTorrentFromBrowser(selText) },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF059669)),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text(stringResource(R.string.browser_btn_search_torrent), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color.White)
                        }

                        if (extractedCode.isNotBlank() && !extractedCode.equals(selText, ignoreCase = true)) {
                            Button(
                                onClick = { vm.searchTorrentFromBrowser(extractedCode) },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0284C7)),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Text(stringResource(R.string.browser_btn_search_code, extractedCode), fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = Color.White)
                            }
                        }

                        OutlinedButton(
                            onClick = { vm.searchSubtitleFromBrowser(extractedCode.ifBlank { selText }) },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Text(stringResource(R.string.browser_btn_search_sub), fontSize = 11.5.sp)
                        }
                    }
                }
            }
        }
    }

    if (showTabsSheet) {
        BrowserTabsSheet(browser) { showTabsSheet = false }
    }

    browser.longPressedLink?.let { link ->
        BrowserLinkDialog(
            link = link,
            onOpenInNewTab = {
                browser.longPressedLink = null
                browser.newTab(url = link, opener = tab)
            },
            onCopy = {
                browser.longPressedLink = null
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("URL", link))
                vm.emitToast(vm.str(R.string.toast_link_copied, link.take(40)))
            },
            onDismiss = { browser.longPressedLink = null }
        )
    }

    // 1-Click Detect Code / Title Dialog
    if (showDetectDialog) {
        Dialog(onDismissRequest = { showDetectDialog = false }) {
            Surface(color = p.barSurface, shape = RoundedCornerShape(14.dp), border = BorderStroke(1.dp, p.borderColor)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(stringResource(R.string.browser_detect_title), fontWeight = FontWeight.Bold, fontSize = 14.5.sp, color = p.textPrimary, modifier = Modifier.weight(1f))
                        IconButton(onClick = { showDetectDialog = false }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Default.Close, contentDescription = stringResource(R.string.cd_close), tint = p.textPrimary)
                        }
                    }

                    if (detectedCandidates.isEmpty()) {
                        Text(
                            stringResource(R.string.browser_detect_empty),
                            fontSize = 12.sp,
                            color = p.textMuted
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier.heightIn(max = 360.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(detectedCandidates) { cand ->
                                Surface(color = p.cardSurface, shape = RoundedCornerShape(10.dp), border = p.cardBorder) {
                                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(cand, fontWeight = FontWeight.Bold, fontSize = 13.sp, color = p.textPrimary)
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Button(
                                                onClick = {
                                                    showDetectDialog = false
                                                    vm.searchTorrentFromBrowser(cand)
                                                },
                                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF059669)),
                                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                            ) {
                                                Text(stringResource(R.string.browser_btn_search_torrent_short), fontSize = 11.5.sp, color = Color.White)
                                            }
                                            OutlinedButton(
                                                onClick = {
                                                    showDetectDialog = false
                                                    vm.searchSubtitleFromBrowser(cand)
                                                },
                                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                            ) {
                                                Text(stringResource(R.string.browser_btn_search_sub), fontSize = 11.5.sp)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Bookmarks Dialog
    if (showBookmarksDialog) {
        Dialog(onDismissRequest = { showBookmarksDialog = false }) {
            Surface(color = p.barSurface, shape = RoundedCornerShape(14.dp), border = BorderStroke(1.dp, p.borderColor)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(stringResource(R.string.browser_bookmarks_title), fontWeight = FontWeight.Bold, fontSize = 15.sp, color = p.textPrimary)
                        IconButton(onClick = { showBookmarksDialog = false }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Default.Close, contentDescription = stringResource(R.string.cd_close), tint = p.textPrimary)
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                vm.addBrowserBookmark(
                                    title = tab.title.ifBlank { tab.url },
                                    url = tab.url
                                )
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0284C7)),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(stringResource(R.string.browser_btn_save_page), fontSize = 12.sp, color = Color.White)
                        }
                        if (tab.canGoForward) {
                            OutlinedButton(onClick = {
                                holder.webView?.goForward()
                                showBookmarksDialog = false
                            }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = stringResource(R.string.cd_forward), modifier = Modifier.size(16.dp))
                            }
                        }
                    }

                    LazyColumn(
                        modifier = Modifier.heightIn(max = 340.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(vm.browserBookmarks, key = { it.url }) { bm ->
                            Surface(
                                color = p.cardSurface,
                                shape = RoundedCornerShape(8.dp),
                                border = p.cardBorder,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        showBookmarksDialog = false
                                        holder.webView?.loadUrl(bm.url)
                                    }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(bm.title, fontWeight = FontWeight.Bold, fontSize = 13.sp, color = p.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(bm.url, fontSize = 11.sp, color = p.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    IconButton(
                                        onClick = { vm.removeBrowserBookmark(bm.url) },
                                        modifier = Modifier.size(28.dp)
                                    ) {
                                        Icon(Icons.Default.Delete, contentDescription = stringResource(R.string.cd_delete), tint = p.accentRed, modifier = Modifier.size(17.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Tampermonkey / Userscripts Manager Dialog
    if (showUserscriptsDialog) {
        UserscriptManagerDialog(
            vm = vm,
            onDismiss = { showUserscriptsDialog = false },
            onImportFile = { importScriptLauncher.launch(arrayOf("*/*")) },
            onInvokeMenuCmd = { cmdId ->
                showUserscriptsDialog = false
                holder.webView?.evaluateJavascript(
                    "window.__thGmInvokeMenu && window.__thGmInvokeMenu(${JSONObject.quote(cmdId)});",
                    null
                )
            },
            onReloadWebView = { holder.webView?.reload() }
        )
    }

    // Auto-Intercepted .user.js Install Confirmation Dialog
    if (pendingInstallScriptMeta != null && pendingInstallScriptCode != null) {
        val meta = pendingInstallScriptMeta!!
        AlertDialog(
            onDismissRequest = {
                pendingInstallScriptMeta = null
                pendingInstallScriptCode = null
            },
            title = { Text(stringResource(R.string.browser_install_script_title), fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("${meta.name} (v${meta.version})", fontWeight = FontWeight.Bold, color = p.accentBlue)
                    if (meta.description.isNotBlank()) {
                        Text(meta.description, fontSize = 12.sp, maxLines = 4, overflow = TextOverflow.Ellipsis)
                    }
                    Text(stringResource(R.string.browser_install_script_target, meta.matches.take(3).joinToString(", ")), fontSize = 11.sp, color = p.textMuted)
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val code = pendingInstallScriptCode.orEmpty()
                        val src = pendingInstallSourceUrl
                        pendingInstallScriptMeta = null
                        pendingInstallScriptCode = null
                        vm.installOrUpdateUserscript(code, src)
                        holder.webView?.reload()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF059669))
                ) {
                    Text(stringResource(R.string.browser_btn_install_now), color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    pendingInstallScriptMeta = null
                    pendingInstallScriptCode = null
                }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }

    // Intercepted Magnet / ED2K Link Dialog inside Browser
    browser.interceptedMagnet?.let { rawMag ->
        val enrichedMag = vm.prepareMagnet(rawMag)
        AlertDialog(
            onDismissRequest = { browser.interceptedMagnet = null },
            title = { Text(stringResource(R.string.browser_magnet_title), fontWeight = FontWeight.Bold) },
            text = {
                Text(enrichedMag, fontSize = 11.5.sp, fontFamily = FontFamily.Monospace, maxLines = 4, overflow = TextOverflow.Ellipsis)
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(
                        onClick = {
                            browser.interceptedMagnet = null
                            vm.sendMagnetsToPikPak(listOf(enrichedMag))
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0284C7))
                    ) {
                        Text(stringResource(R.string.browser_btn_to_pikpak), fontSize = 12.sp, color = Color.White)
                    }
                    Button(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("Magnet", enrichedMag))
                            browser.interceptedMagnet = null
                            vm.emitToast(vm.str(R.string.toast_link_copied, enrichedMag.take(40)))
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF059669))
                    ) {
                        Text("📋 ${stringResource(R.string.common_copy)}", fontSize = 12.sp, color = Color.White)
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    browser.interceptedMagnet = null
                    ExternalPlayerHelper.streamMagnetWithChooser(context, enrichedMag, vm)
                }) {
                    Text(stringResource(R.string.browser_btn_external_app))
                }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UserscriptManagerDialog(
    vm: AppViewModel,
    onDismiss: () -> Unit,
    onImportFile: () -> Unit,
    onInvokeMenuCmd: (String) -> Unit,
    onReloadWebView: () -> Unit
) {
    val p = AppTheme.palette
    var showUrlInput by remember { mutableStateOf(false) }
    var urlInput by remember { mutableStateOf("") }
    var showPasteEditor by remember { mutableStateOf(false) }
    var pasteCodeInput by remember { mutableStateOf("") }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            color = p.barSurface,
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, p.borderColor),
            modifier = Modifier
                .fillMaxWidth(0.96f)
                .fillMaxHeight(0.88f)
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.userscript_title), fontWeight = FontWeight.ExtraBold, fontSize = 15.sp, color = p.textPrimary)
                        Text(
                            stringResource(R.string.userscript_subtitle),
                            fontSize = 11.sp,
                            color = p.textMuted
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = stringResource(R.string.cd_close), tint = p.textPrimary)
                    }
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Button(
                        onClick = onImportFile,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF7C3AED)),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(stringResource(R.string.userscript_btn_import), fontSize = 11.5.sp, color = Color.White)
                    }
                    OutlinedButton(
                        onClick = { showUrlInput = !showUrlInput; showPasteEditor = false },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(stringResource(R.string.userscript_btn_from_url), fontSize = 11.5.sp)
                    }
                    OutlinedButton(
                        onClick = { showPasteEditor = !showPasteEditor; showUrlInput = false },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(stringResource(R.string.userscript_btn_paste), fontSize = 11.5.sp)
                    }
                }

                if (showUrlInput) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = urlInput,
                            onValueChange = { urlInput = it },
                            singleLine = true,
                            placeholder = { Text("https://.../script.user.js", fontSize = 12.sp) },
                            modifier = Modifier.weight(1f),
                            textStyle = LocalTextStyle.current.copy(fontSize = 12.sp)
                        )
                        Button(
                            onClick = {
                                vm.installUserscriptFromUrl(urlInput) {
                                    urlInput = ""
                                    showUrlInput = false
                                    onReloadWebView()
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF059669))
                        ) {
                            Text(stringResource(R.string.userscript_btn_install), fontSize = 12.sp, color = Color.White)
                        }
                    }
                }

                if (showPasteEditor) {
                    OutlinedTextField(
                        value = pasteCodeInput,
                        onValueChange = { pasteCodeInput = it },
                        minLines = 4,
                        maxLines = 7,
                        placeholder = { Text("// ==UserScript==\n// @name My Script\n...", fontSize = 11.5.sp) },
                        modifier = Modifier.fillMaxWidth(),
                        textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 11.5.sp)
                    )
                    Button(
                        onClick = {
                            vm.installOrUpdateUserscript(pasteCodeInput)
                            pasteCodeInput = ""
                            showPasteEditor = false
                            onReloadWebView()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF059669))
                    ) {
                        Text(stringResource(R.string.userscript_btn_save_install), color = Color.White)
                    }
                }

                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (vm.activePageMenuCommands.isNotEmpty()) {
                        item {
                            Text(
                                stringResource(R.string.userscript_menu_cmds, vm.activePageMenuCommands.size),
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = p.accentBlue
                            )
                        }
                        items(vm.activePageMenuCommands, key = { it.cmdId }) { cmd ->
                            Surface(
                                color = p.cardSurface,
                                shape = RoundedCornerShape(8.dp),
                                border = p.cardBorder,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onInvokeMenuCmd(cmd.cmdId) }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(cmd.caption, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = p.textPrimary)
                                        Text(cmd.scriptName, fontSize = 10.5.sp, color = p.textMuted)
                                    }
                                    Icon(Icons.Default.PlayArrow, contentDescription = null, tint = p.accentGreen)
                                }
                            }
                        }
                    }

                    item {
                        Text(
                            stringResource(R.string.userscript_installed_header, vm.installedUserscripts.size),
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = p.textPrimary
                        )
                    }

                    if (vm.installedUserscripts.isEmpty()) {
                        item {
                            Surface(color = p.cardSurface, shape = RoundedCornerShape(10.dp), border = p.cardBorder) {
                                Text(
                                    stringResource(R.string.userscript_empty_tips),
                                    fontSize = 12.sp,
                                    color = p.textMuted,
                                    modifier = Modifier.padding(12.dp)
                                )
                            }
                        }
                    } else {
                        items(vm.installedUserscripts, key = { it.id }) { sc ->
                            val isActiveHere = sc.name in vm.activePageScriptNames
                            Surface(color = p.cardSurface, shape = RoundedCornerShape(10.dp), border = p.cardBorder) {
                                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                if (isActiveHere) {
                                                    Box(Modifier.size(8.dp).background(p.accentGreen, CircleShape))
                                                }
                                                Text(
                                                    "${sc.name} (v${sc.version})",
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = 13.sp,
                                                    color = p.textPrimary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            Text(
                                                "Run-at: ${sc.runAt} · ${Formatters.formatBytes(sc.codeSize.toLong())}",
                                                fontSize = 10.5.sp,
                                                color = p.textMuted
                                            )
                                        }
                                        Switch(
                                            checked = sc.enabled,
                                            onCheckedChange = {
                                                vm.toggleUserscript(sc.id, it)
                                                onReloadWebView()
                                            }
                                        )
                                    }
                                    if (sc.description.isNotBlank()) {
                                        Text(sc.description, fontSize = 11.5.sp, color = p.textSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            sc.matches.take(2).joinToString(", "),
                                            fontSize = 10.5.sp,
                                            color = p.textMuted,
                                            modifier = Modifier.weight(1f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        TextButton(
                                            onClick = {
                                                vm.deleteUserscript(sc.id)
                                                onReloadWebView()
                                            },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                        ) {
                                            Text(stringResource(R.string.common_delete), fontSize = 11.5.sp, color = p.accentRed)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
