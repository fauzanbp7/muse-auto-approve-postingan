package com.musehub.app

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.json.JSONObject

class AccountWebViewManager(
    private val context: Context,
    private val store: Store,
    private val onSnapshot: (accountId: String, cards: JSONArray) -> Unit,
    private val onClickResult: (accountId: String, result: JSONObject) -> Unit,
    private val onInspectResult: (accountId: String, result: JSONObject) -> Unit,
    private val onStatusChanged: () -> Unit,
    private val onPopupRequested: (accountId: String, webView: WebView, title: String) -> Unit,
    private val onPopupClosed: () -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val webViews = mutableMapOf<String, WebView>()
    private val loadedUrls = mutableMapOf<String, String>()
    private var backgroundHolder: FrameLayout? = null
    private val injectScript: String by lazy {
        context.assets.open("muse-inject.js").bufferedReader().use { it.readText() }
    }

    init {
        try {
            WebView.setWebContentsDebuggingEnabled(true)
        } catch (_e: Exception) {}
    }

    fun attachBackgroundHolder(holder: FrameLayout?) {
        backgroundHolder = holder
        if (holder != null) {
            for ((_, wv) in webViews) {
                if (wv.parent == null) {
                    holder.addView(
                        wv,
                        FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.MATCH_PARENT,
                            FrameLayout.LayoutParams.MATCH_PARENT
                        )
                    )
                }
            }
        }
    }

    fun moveToBackgroundHolder(accountId: String) {
        val wv = webViews[accountId] ?: return
        val holder = backgroundHolder
        (wv.parent as? ViewGroup)?.removeView(wv)
        if (holder != null) {
            holder.addView(
                wv,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
        }
    }

    val isMultiProfileSupported: Boolean by lazy {
        try {
            WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
        } catch (_e: Exception) {
            false
        }
    }

    fun isAwake(accountId: String): Boolean = webViews.containsKey(accountId)

    fun getWebView(accountId: String): WebView? = webViews[accountId]

    fun getRuntimeSummariesJson(): JSONObject {
        val obj = JSONObject()
        for (acc in store.getAccounts()) {
            val wv = webViews[acc.id]
            obj.put(acc.id, JSONObject().apply {
                put("awake", wv != null)
                put("url", loadedUrls[acc.id] ?: acc.url)
            })
        }
        return obj
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun wakeAccount(accountId: String): WebView? {
        val account = store.getAccount(accountId) ?: return null
        webViews[accountId]?.let { return it }

        val wv = WebView(context)
        // MUST set profile BEFORE loadUrl, evaluateJavascript, or getProfile()
        applyIsolatedProfile(wv, account.id)
        configureWebSettings(wv)

        wv.addJavascriptInterface(MuseWebBridge(account.id), "MuseWebBridge")
        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url?.toString() ?: return false
                return !(url.startsWith("http://") || url.startsWith("https://") || url.startsWith("file://"))
            }

            override fun onPageCommitVisible(view: WebView?, url: String?) {
                super.onPageCommitVisible(view, url)
                if (url != null) loadedUrls[accountId] = url
                injectInto(view, accountId)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (url != null) loadedUrls[accountId] = url
                injectInto(view, accountId)
                onStatusChanged()
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                if (url != null) loadedUrls[accountId] = url
                injectInto(view, accountId)
            }
        }
        wv.webChromeClient = object : WebChromeClient() {
            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                val popup = createPopupWebView(account)
                transport.webView = popup
                resultMsg.sendToTarget()
                onPopupRequested(account.id, popup, "Login — ${account.name}")
                return true
            }

            override fun onCloseWindow(window: WebView?) {
                onPopupClosed()
            }
        }

        webViews[accountId] = wv
        backgroundHolder?.let { holder ->
            holder.addView(
                wv,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
        }
        val targetUrl = if (account.platform == "simulator" && !account.url.startsWith("file://")) {
            "file:///android_asset/simulator.html"
        } else {
            account.url
        }
        loadedUrls[accountId] = targetUrl
        wv.loadUrl(targetUrl)
        onStatusChanged()
        return wv
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createPopupWebView(account: Account): WebView {
        val popup = WebView(context)
        applyIsolatedProfile(popup, account.id)
        configureWebSettings(popup)
        popup.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url?.toString() ?: return false
                return !(url.startsWith("http://") || url.startsWith("https://") || url.startsWith("file://"))
            }
        }
        popup.webChromeClient = object : WebChromeClient() {
            override fun onCloseWindow(window: WebView?) {
                onPopupClosed()
            }
        }
        return popup
    }

    private fun applyIsolatedProfile(webView: WebView, accountId: String) {
        if (isMultiProfileSupported) {
            try {
                val profileName = "muse_acc_$accountId"
                val profile = ProfileStore.getInstance().getOrCreateProfile(profileName)
                WebViewCompat.setProfile(webView, profile.name)
                profile.cookieManager.setAcceptCookie(true)
                profile.cookieManager.setAcceptThirdPartyCookies(webView, true)
                return
            } catch (_e: Exception) {
                // Fallback to default CookieManager if system WebView rejects custom profile
            }
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebSettings(webView: WebView) {
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(true)
            useWideViewPort = true
            loadWithOverviewMode = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            // Strip '; wv' so Meta & Google OAuth allow sign-in smoothly
            userAgentString = userAgentString
                .replace("; wv", "")
                .replace(Regex("Version/\\d+\\.\\d+\\s*"), "")
                .trim()
        }
    }

    private fun buildBootstrapScript(accountId: String, account: Account): String {
        val cfgJson = buildInjectConfigJson(account)
        return "window.__MUSE_ACCOUNT_ID__ = ${JSONObject.quote(accountId)};\n" +
            injectScript +
            "\nif (window.__museHubUpdateConfig) window.__museHubUpdateConfig(${JSONObject.quote(cfgJson)});"
    }

    private fun injectInto(webView: WebView?, accountId: String) {
        if (webView == null) return
        val account = store.getAccount(accountId) ?: return
        webView.evaluateJavascript(buildBootstrapScript(accountId, account), null)
    }

    private fun buildInjectConfigJson(account: Account): String {
        val cfg = store.getAutoApproveConfig().toJson()
        cfg.put("autoApprove", account.autoApprove)
        cfg.put("autoReviewStep", account.autoReviewStep)
        return cfg.toString()
    }

    fun pushConfigToAll() {
        mainHandler.post {
            for ((accountId, wv) in webViews) {
                val account = store.getAccount(accountId) ?: continue
                val cfgJson = buildInjectConfigJson(account)
                wv.evaluateJavascript(
                    "if (window.__museHubUpdateConfig) window.__museHubUpdateConfig(${JSONObject.quote(cfgJson)});",
                    null
                )
            }
        }
    }

    fun scanAllAwakeAutoAccounts() {
        mainHandler.post {
            val cfg = store.getAutoApproveConfig()
            if (cfg.globalPaused) return@post
            for ((accountId, wv) in webViews) {
                val acc = store.getAccount(accountId) ?: continue
                if (!acc.autoApprove) continue
                val bootstrap = buildBootstrapScript(accountId, acc)
                wv.evaluateJavascript(
                    "if (!window.__museHubInjected) { $bootstrap } else if (window.__museHubScanNow) { window.__museHubScanNow(); }",
                    null
                )
            }
        }
    }

    fun sendClickCommand(accountId: String, cmd: JSONObject): Boolean {
        val wv = webViews[accountId] ?: return false
        mainHandler.post {
            wv.evaluateJavascript(
                "if (window.__museHubClick) window.__museHubClick(${JSONObject.quote(cmd.toString())});",
                null
            )
        }
        return true
    }

    fun inspectDom(accountId: String): Boolean {
        val wv = webViews[accountId] ?: return false
        val acc = store.getAccount(accountId) ?: return false
        val reqId = "insp_" + System.currentTimeMillis()
        val bootstrap = buildBootstrapScript(accountId, acc)
        mainHandler.post {
            wv.evaluateJavascript(
                "if (!window.__museHubInjected) { $bootstrap }\nif (window.__museHubInspect) window.__museHubInspect(${JSONObject.quote(reqId)});",
                null
            )
        }
        return true
    }

    fun sleepAccount(accountId: String) {
        mainHandler.post {
            val wv = webViews.remove(accountId) ?: return@post
            loadedUrls.remove(accountId)
            (wv.parent as? ViewGroup)?.removeView(wv)
            wv.stopLoading()
            wv.destroy()
            onStatusChanged()
        }
    }

    fun refreshAllAccounts() {
        mainHandler.post {
            for (acc in store.getAccounts()) {
                val existing = webViews[acc.id]
                if (existing != null) {
                    existing.reload()
                } else if (acc.autoApprove) {
                    wakeAccount(acc.id)
                }
            }
            onStatusChanged()
        }
    }

    fun destroyAll() {
        mainHandler.post {
            for (id in webViews.keys.toList()) {
                val wv = webViews.remove(id) ?: continue
                (wv.parent as? ViewGroup)?.removeView(wv)
                wv.destroy()
            }
            loadedUrls.clear()
        }
    }

    inner class MuseWebBridge(private val accountId: String) {
        @JavascriptInterface
        fun onSnapshot(accId: String, payloadJson: String) {
            try {
                val obj = JSONObject(payloadJson)
                val cards = obj.optJSONArray("cards") ?: JSONArray()
                onSnapshot(accountId.ifBlank { accId }, cards)
            } catch (_e: Exception) {}
        }

        @JavascriptInterface
        fun onClickResult(accId: String, payloadJson: String) {
            try {
                onClickResult(accountId.ifBlank { accId }, JSONObject(payloadJson))
            } catch (_e: Exception) {}
        }

        @JavascriptInterface
        fun onInspectResult(accId: String, payloadJson: String) {
            try {
                onInspectResult(accountId.ifBlank { accId }, JSONObject(payloadJson))
            } catch (_e: Exception) {}
        }
    }
}
