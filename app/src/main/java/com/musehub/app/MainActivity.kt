package com.musehub.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject

class MainActivity : AppCompatActivity(), MuseHubApp.UiListener {

    private lateinit var app: MuseHubApp
    private lateinit var dashboardWebView: WebView
    private lateinit var backgroundWebViewHolder: FrameLayout
    private lateinit var workspaceLayer: LinearLayout
    private lateinit var accountWebViewHost: FrameLayout
    private lateinit var popupLayer: LinearLayout
    private lateinit var popupWebViewHost: FrameLayout
    private lateinit var tvWsAccountTitle: TextView
    private lateinit var tvWsDetectBadge: TextView
    private lateinit var tvPopupTitle: TextView
    private lateinit var switchWsAuto: SwitchCompat

    private var activeAccountId: String? = null
    private var activePopupWebView: WebView? = null
    private var dashboardReady = false

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* proceed regardless */ }

    private val exportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        try {
            contentResolver.openOutputStream(uri)?.use { out ->
                out.write(app.store.exportJson().toByteArray(Charsets.UTF_8))
            }
            pushToast("Konfigurasi berhasil diekspor!", "ok")
        } catch (e: Exception) {
            pushToast("Gagal ekspor: ${e.message}", "err")
        }
    }

    private val importLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        try {
            val raw = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: return@registerForActivityResult
            val added = app.store.importJson(raw)
            app.accountManager.pushConfigToAll()
            app.approvalEngine.reevaluateAll()
            syncDashboard()
            pushToast("Impor berhasil ($added akun baru)", "ok")
        } catch (e: Exception) {
            pushToast("Gagal impor: ${e.message}", "err")
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        app = application as MuseHubApp
        app.uiListener = this

        dashboardWebView = findViewById(R.id.dashboardWebView)
        backgroundWebViewHolder = findViewById(R.id.backgroundWebViewHolder)
        workspaceLayer = findViewById(R.id.workspaceLayer)
        accountWebViewHost = findViewById(R.id.accountWebViewHost)
        popupLayer = findViewById(R.id.popupLayer)
        popupWebViewHost = findViewById(R.id.popupWebViewHost)
        tvWsAccountTitle = findViewById(R.id.tvWsAccountTitle)
        tvWsDetectBadge = findViewById(R.id.tvWsDetectBadge)
        tvPopupTitle = findViewById(R.id.tvPopupTitle)
        switchWsAuto = findViewById(R.id.switchWsAuto)

        app.accountManager.attachBackgroundHolder(backgroundWebViewHolder)

        setupDashboardWebView()
        setupWorkspaceToolbar()
        setupBackNavigation()
        requestNotificationPermissionIfNeeded()

        if (app.store.getSettings().backgroundServiceEnabled) {
            MuseForegroundService.start(this)
        }

        intent?.getStringExtra("navigate_page")?.let { page ->
            navigateDashboard(page)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra("navigate_page")?.let { page ->
            closeWorkspace()
            navigateDashboard(page)
        }
    }

    override fun onDestroy() {
        if (app.uiListener === this) {
            app.uiListener = null
        }
        // Detach account WebViews without destroying them so background Auto-Approve keeps running
        app.accountManager.attachBackgroundHolder(null)
        backgroundWebViewHolder.removeAllViews()
        accountWebViewHost.removeAllViews()
        closePopup()
        dashboardWebView.destroy()
        super.onDestroy()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupDashboardWebView() {
        dashboardWebView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
        }
        dashboardWebView.addJavascriptInterface(AndroidHubBridge(), "AndroidHub")
        dashboardWebView.webChromeClient = WebChromeClient()
        dashboardWebView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                dashboardReady = true
                syncDashboard()
            }
        }
        dashboardWebView.loadUrl("file:///android_asset/dashboard/index.html")
    }

    private fun setupWorkspaceToolbar() {
        findViewById<Button>(R.id.btnWsHome).setOnClickListener { closeWorkspace() }
        findViewById<TextView>(R.id.btnWsBack).setOnClickListener {
            activeAccountId?.let { id -> app.accountManager.getWebView(id)?.takeIf { it.canGoBack() }?.goBack() }
        }
        findViewById<TextView>(R.id.btnWsForward).setOnClickListener {
            activeAccountId?.let { id -> app.accountManager.getWebView(id)?.takeIf { it.canGoForward() }?.goForward() }
        }
        findViewById<TextView>(R.id.btnWsReload).setOnClickListener {
            activeAccountId?.let { id -> app.accountManager.getWebView(id)?.reload() }
        }
        findViewById<Button>(R.id.btnWsInspect).setOnClickListener {
            val id = activeAccountId ?: return@setOnClickListener
            closeWorkspace()
            navigateDashboard("auto")
            app.accountManager.inspectDom(id)
        }
        findViewById<Button>(R.id.btnWsSleep).setOnClickListener {
            val id = activeAccountId ?: return@setOnClickListener
            app.accountManager.sleepAccount(id)
            app.approvalEngine.clearAccount(id)
            closeWorkspace()
            Toast.makeText(this, "Akun ditidurkan (login tetap aman).", Toast.LENGTH_SHORT).show()
        }
        switchWsAuto.setOnCheckedChangeListener { buttonView, isChecked ->
            if (!buttonView.isPressed) return@setOnCheckedChangeListener
            val id = activeAccountId ?: return@setOnCheckedChangeListener
            app.store.updateAccount(id, JSONObject().put("autoApprove", isChecked))
            app.accountManager.pushConfigToAll()
            app.approvalEngine.reevaluateAll()
            syncDashboard()
        }
        findViewById<Button>(R.id.btnPopupClose).setOnClickListener { closePopup() }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (popupLayer.visibility == View.VISIBLE) {
                    closePopup()
                    return
                }
                if (workspaceLayer.visibility == View.VISIBLE) {
                    val wv = activeAccountId?.let { app.accountManager.getWebView(it) }
                    if (wv != null && wv.canGoBack()) {
                        wv.goBack()
                    } else {
                        closeWorkspace()
                    }
                    return
                }
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
            }
        })
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun openAccountWorkspace(accountId: String) {
        val acc = app.store.getAccount(accountId) ?: return
        val wv = app.accountManager.wakeAccount(accountId) ?: return

        activeAccountId = accountId
        tvWsAccountTitle.text = acc.name
        switchWsAuto.isChecked = acc.autoApprove

        accountWebViewHost.removeAllViews()
        (wv.parent as? ViewGroup)?.removeView(wv)
        accountWebViewHost.addView(
            wv,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        workspaceLayer.visibility = View.VISIBLE
        updateDetectBadge(accountId)
        if (app.store.getSettings().backgroundServiceEnabled && acc.autoApprove) {
            MuseForegroundService.start(this)
        }
    }

    private fun updateDetectBadge(accountId: String) {
        val count = app.approvalEngine.getPendingCards().count { it.accountId == accountId }
        if (count > 0) {
            tvWsDetectBadge.text = "$count kartu"
            tvWsDetectBadge.visibility = View.VISIBLE
        } else {
            tvWsDetectBadge.visibility = View.GONE
        }
    }

    private fun closeWorkspace() {
        val closingId = activeAccountId
        accountWebViewHost.removeAllViews()
        if (closingId != null) {
            app.accountManager.moveToBackgroundHolder(closingId)
        }
        workspaceLayer.visibility = View.GONE
        syncDashboard()
    }

    private fun closePopup() {
        popupWebViewHost.removeAllViews()
        activePopupWebView?.destroy()
        activePopupWebView = null
        popupLayer.visibility = View.GONE
    }

    private fun syncDashboard() {
        if (!dashboardReady) return
        val json = app.buildFullStateJson()
        dashboardWebView.evaluateJavascript(
            "if (window.__museDashboardSync) window.__museDashboardSync(${JSONObject.quote(json)});",
            null
        )
    }

    private fun navigateDashboard(page: String) {
        if (!dashboardReady) return
        dashboardWebView.evaluateJavascript(
            "if (window.__museDashboardNavigate) window.__museDashboardNavigate(${JSONObject.quote(page)});",
            null
        )
    }

    private fun pushToast(msg: String, kind: String) {
        if (!dashboardReady) return
        dashboardWebView.evaluateJavascript(
            "if (window.__museToast) window.__museToast(${JSONObject.quote(msg)}, ${JSONObject.quote(kind)});",
            null
        )
    }

    private fun requestBatteryExemption() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:$packageName")
                }
                startActivity(intent)
            } else {
                pushToast("Aplikasi sudah bebas dari optimasi baterai.", "ok")
            }
        }
    }

    override fun onStateChanged() {
        runOnUiThread {
            activeAccountId?.let { id ->
                app.store.getAccount(id)?.let { acc ->
                    switchWsAuto.isChecked = acc.autoApprove
                    tvWsAccountTitle.text = acc.name
                }
                updateDetectBadge(id)
            }
            syncDashboard()
        }
    }

    override fun onInspectResult(accountId: String, result: JSONObject) {
        runOnUiThread {
            if (!dashboardReady) return@runOnUiThread
            dashboardWebView.evaluateJavascript(
                "if (window.__museInspectResult) window.__museInspectResult(${JSONObject.quote(result.toString())});",
                null
            )
        }
    }

    override fun onPopupRequested(accountId: String, popupWebView: WebView, title: String) {
        runOnUiThread {
            closePopup()
            activePopupWebView = popupWebView
            tvPopupTitle.text = title
            popupWebViewHost.addView(
                popupWebView,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
            popupLayer.visibility = View.VISIBLE
        }
    }

    override fun onPopupClosed() {
        runOnUiThread { closePopup() }
    }

    inner class AndroidHubBridge {
        @JavascriptInterface
        fun getStateJson(): String = app.buildFullStateJson()

        @JavascriptInterface
        fun addAccount(json: String) {
            runOnUiThread {
                val acc = app.store.addAccount(JSONObject(json))
                syncDashboard()
                openAccountWorkspace(acc.id)
            }
        }

        @JavascriptInterface
        fun addSimulatorAccount() {
            runOnUiThread {
                val existing = app.store.getAccounts().find { it.platform == "simulator" }
                val target = existing ?: app.store.addAccount(JSONObject().apply {
                    put("name", "Simulator Muse (Demo)")
                    put("platform", "simulator")
                    put("url", "file:///android_asset/simulator.html")
                    put("color", "#14b8a6")
                    put("autoApprove", true)
                    put("autoReviewStep", true)
                })
                syncDashboard()
                openAccountWorkspace(target.id)
            }
        }

        @JavascriptInterface
        fun updateAccount(id: String, patchJson: String) {
            runOnUiThread {
                app.store.updateAccount(id, JSONObject(patchJson))
                app.accountManager.pushConfigToAll()
                app.approvalEngine.reevaluateAll()
                syncDashboard()
            }
        }

        @JavascriptInterface
        fun deleteAccount(id: String) {
            runOnUiThread {
                app.accountManager.sleepAccount(id)
                app.approvalEngine.clearAccount(id)
                app.store.deleteAccount(id)
                if (activeAccountId == id) closeWorkspace()
                syncDashboard()
            }
        }

        @JavascriptInterface
        fun openAccount(id: String) {
            runOnUiThread { openAccountWorkspace(id) }
        }

        @JavascriptInterface
        fun refreshAllAccounts() {
            runOnUiThread { app.accountManager.refreshAllAccounts() }
        }

        @JavascriptInterface
        fun bulkSetAutoApprove(filter: String, enabled: Boolean) {
            runOnUiThread {
                val n = app.store.bulkSetAutoApprove(filter, enabled)
                app.accountManager.pushConfigToAll()
                app.approvalEngine.reevaluateAll()
                syncDashboard()
                pushToast("Diperbarui pada $n akun.", "ok")
            }
        }

        @JavascriptInterface
        fun updateAutoApproveConfig(patchJson: String) {
            runOnUiThread {
                app.store.updateAutoApproveConfig(JSONObject(patchJson))
                app.accountManager.pushConfigToAll()
                app.approvalEngine.reevaluateAll()
                syncDashboard()
            }
        }

        @JavascriptInterface
        fun updateSettings(patchJson: String) {
            runOnUiThread {
                val s = app.store.updateSettings(JSONObject(patchJson))
                if (s.backgroundServiceEnabled) {
                    MuseForegroundService.start(this@MainActivity)
                } else {
                    MuseForegroundService.stop(this@MainActivity)
                }
                syncDashboard()
            }
        }

        @JavascriptInterface
        fun approveCard(accountId: String, cardKey: String) {
            app.approvalEngine.approveManual(accountId, cardKey)
        }

        @JavascriptInterface
        fun denyCard(accountId: String, cardKey: String) {
            app.approvalEngine.denyManual(accountId, cardKey)
        }

        @JavascriptInterface
        fun inspectDom(accountId: String) {
            runOnUiThread {
                if (!app.accountManager.inspectDom(accountId)) {
                    onInspectResult(accountId, JSONObject().put("error", "Akun sedang tidur. Buka akun dulu."))
                }
            }
        }

        @JavascriptInterface
        fun clearHistory() {
            runOnUiThread {
                val n = app.store.clearHistory()
                syncDashboard()
                pushToast("$n riwayat dihapus.", "ok")
            }
        }

        @JavascriptInterface
        fun requestBatteryOptimization() {
            runOnUiThread { requestBatteryExemption() }
        }

        @JavascriptInterface
        fun exportConfig() {
            runOnUiThread { exportLauncher.launch("muse-hub-android-config.json") }
        }

        @JavascriptInterface
        fun importConfig() {
            runOnUiThread { importLauncher.launch(arrayOf("application/json", "*/*")) }
        }
    }
}
