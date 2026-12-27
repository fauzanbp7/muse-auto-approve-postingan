package com.musehub.app

import android.app.Application
import android.webkit.WebView
import org.json.JSONArray
import org.json.JSONObject

class MuseHubApp : Application() {

    lateinit var store: Store
        private set
    lateinit var accountManager: AccountWebViewManager
        private set
    lateinit var approvalEngine: ApprovalEngine
        private set

    var uiListener: UiListener? = null

    interface UiListener {
        fun onStateChanged()
        fun onInspectResult(accountId: String, result: JSONObject)
        fun onPopupRequested(accountId: String, popupWebView: WebView, title: String)
        fun onPopupClosed()
    }

    override fun onCreate() {
        super.onCreate()
        store = Store(this)

        approvalEngine = ApprovalEngine(
            context = this,
            store = store,
            sendClick = { accountId, cmd -> accountManager.sendClickCommand(accountId, cmd) },
            onStateChanged = { notifyUiSync() }
        )

        accountManager = AccountWebViewManager(
            context = this,
            store = store,
            onSnapshot = { accountId, cards -> approvalEngine.handleSnapshot(accountId, cards) },
            onClickResult = { accountId, result -> approvalEngine.handleClickResult(accountId, result) },
            onInspectResult = { accountId, result -> uiListener?.onInspectResult(accountId, result) },
            onStatusChanged = { notifyUiSync() },
            onPopupRequested = { accountId, popup, title -> uiListener?.onPopupRequested(accountId, popup, title) },
            onPopupClosed = { uiListener?.onPopupClosed() }
        )
    }

    fun buildFullStateJson(): String {
        val accountsArr = JSONArray().also { arr -> store.getAccounts().forEach { arr.put(it.toJson()) } }
        val pendingArr = JSONArray().also { arr -> approvalEngine.getPendingCards().forEach { arr.put(it.toJson()) } }
        val histArr = JSONArray().also { arr -> store.getHistory().forEach { arr.put(it.toJson()) } }
        return JSONObject().apply {
            put("accounts", accountsArr)
            put("autoApproveConfig", store.getAutoApproveConfig().toJson())
            put("settings", store.getSettings().toJson())
            put("runtimeSummaries", accountManager.getRuntimeSummariesJson())
            put("pendingCards", pendingArr)
            put("history", histArr)
            put("multiProfileSupported", accountManager.isMultiProfileSupported)
        }.toString()
    }

    fun notifyUiSync() {
        uiListener?.onStateChanged()
    }
}
