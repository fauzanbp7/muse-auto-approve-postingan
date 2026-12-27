package com.musehub.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationCompat
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

class ApprovalEngine(
    private val context: Context,
    private val store: Store,
    private val sendClick: (accountId: String, cmd: JSONObject) -> Boolean,
    private val onStateChanged: () -> Unit
) {
    companion object {
        const val DECISION_CHANNEL_ID = "muse_hub_decisions"
    }

    private val handler = Handler(Looper.getMainLooper())
    private val accountCards = mutableMapOf<String, MutableMap<String, PendingCardState>>()
    private val queues = mutableMapOf<String, ArrayDeque<String>>()
    private val queueRunning = mutableMapOf<String, Boolean>()
    private val recentReviewClicks = mutableMapOf<String, Pair<Long, List<String>>>()
    private val inFlightClicks = mutableMapOf<String, Triple<String, String, String>>()
    private val verifyRunnables = mutableMapOf<String, Runnable>()

    init {
        ensureNotificationChannel()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(
                DECISION_CHANNEL_ID,
                context.getString(R.string.notif_channel_decisions),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.getString(R.string.notif_channel_decisions_desc)
            }
            nm.createNotificationChannel(ch)
        }
    }

    fun getPendingCards(): List<PendingCardState> {
        val out = mutableListOf<PendingCardState>()
        accountCards.values.forEach { map -> out.addAll(map.values) }
        out.sortByDescending { it.firstSeenAt }
        return out
    }

    fun handleSnapshot(accountId: String, cardsArray: JSONArray) {
        handler.post {
            processSnapshot(accountId, cardsArray)
        }
    }

    private fun processSnapshot(accountId: String, cardsArray: JSONArray) {
        val account = store.getAccount(accountId) ?: return
        val cfg = store.getAutoApproveConfig()
        val cardMap = accountCards.getOrPut(accountId) { mutableMapOf() }
        val now = System.currentTimeMillis()
        val nowIso = Instant.now().toString()
        val seenKeys = mutableSetOf<String>()
        var changed = false

        for (i in 0 until cardsArray.length()) {
            val cObj = cardsArray.optJSONObject(i) ?: continue
            val cardKey = cObj.optString("cardKey", "")
            if (cardKey.isBlank()) continue
            seenKeys.add(cardKey)

            val btns = mutableListOf<CardButton>()
            cObj.optJSONArray("buttons")?.let { bArr ->
                for (j in 0 until bArr.length()) {
                    bArr.optJSONObject(j)?.let { btns.add(CardButton.fromJson(it)) }
                }
            }
            val title = cObj.optString("title", "Permintaan Persetujuan Agen")
            val snippet = cObj.optString("snippet", "")
            val rawText = cObj.optString("rawText", "")
            val isDialog = cObj.optBoolean("isDialog", false)

            val decision = ApprovalMatcher.evaluateCardDecision(
                title, snippet, rawText, btns, cfg, account.autoApprove, account.autoReviewStep
            )

            val existing = cardMap[cardKey]
            if (existing == null) {
                val recentRev = recentReviewClicks[accountId]
                val linkedSteps = if (recentRev != null && now - recentRev.first <= cfg.reviewStepTimeoutMs && decision.action == "click_allow") {
                    recentRev.second.toMutableList()
                } else mutableListOf()

                val st = PendingCardState(
                    cardKey = cardKey,
                    accountId = accountId,
                    accountName = account.name,
                    title = title,
                    snippet = snippet,
                    rawText = rawText,
                    buttons = btns,
                    isDialog = isDialog,
                    decision = decision,
                    status = initialStatus(decision),
                    firstSeenAt = nowIso,
                    lastSeenAt = nowIso,
                    steps = linkedSteps
                )
                cardMap[cardKey] = st
                store.touchActivity(accountId)
                changed = true

                if (decision.action == "click_allow" || decision.action == "click_review") {
                    enqueue(accountId, cardKey)
                } else {
                    notifyManual(account, st)
                }
            } else {
                existing.lastSeenAt = nowIso
                val prevAction = existing.decision.action
                existing.decision = decision
                if (existing.status == "review_clicked" && decision.action == "click_allow") {
                    existing.status = "queued_auto"
                    existing.retries = 0
                    existing.nextActionAtMs = 0L
                    changed = true
                    enqueue(accountId, cardKey)
                } else if (existing.status == "manual" && (decision.action == "click_allow" || decision.action == "click_review") && prevAction != decision.action) {
                    existing.status = "queued_auto"
                    existing.nextActionAtMs = 0L
                    changed = true
                    enqueue(accountId, cardKey)
                }
            }
        }

        // Remove disappeared cards
        val goneKeys = cardMap.keys.filter { it !in seenKeys }
        for (key in goneKeys) {
            cancelVerify(key)
            val st = cardMap.remove(key) ?: continue
            changed = true
            when (st.lastActionType) {
                "click_allow" -> {
                    store.addHistory(
                        HistoryEntry(
                            accountId = account.id,
                            accountName = account.name,
                            cardTitle = st.title,
                            snippet = st.snippet,
                            status = "auto_approved",
                            actionLabel = st.lastActionLabel,
                            reason = st.decision.reason,
                            steps = st.steps.toList()
                        )
                    )
                    // Step 2 completed — cancel lingering verify timers for Step 1 (Tinjau) cards
                    for ((otherKey, otherState) in cardMap) {
                        if (otherState.status == "review_clicked") {
                            cancelVerify(otherKey)
                        }
                    }
                }
                "manual_approve" -> store.addHistory(
                    HistoryEntry(
                        accountId = account.id,
                        accountName = account.name,
                        cardTitle = st.title,
                        snippet = st.snippet,
                        status = "manual_approved",
                        actionLabel = st.lastActionLabel,
                        reason = "Disetujui manual oleh pengguna",
                        steps = st.steps.toList()
                    )
                )
                "manual_deny" -> store.addHistory(
                    HistoryEntry(
                        accountId = account.id,
                        accountName = account.name,
                        cardTitle = st.title,
                        snippet = st.snippet,
                        status = "denied",
                        actionLabel = st.lastActionLabel,
                        reason = "Ditolak manual oleh pengguna",
                        steps = st.steps.toList()
                    )
                )
                "click_review" -> {
                    recentReviewClicks[accountId] = Pair(now, st.steps.toList())
                }
                else -> store.addHistory(
                    HistoryEntry(
                        accountId = account.id,
                        accountName = account.name,
                        cardTitle = st.title,
                        snippet = st.snippet,
                        status = "expired",
                        reason = "Kartu sudah hilang sebelum diklik",
                        steps = st.steps.toList()
                    )
                )
            }
        }

        if (changed) onStateChanged()
    }

    private fun initialStatus(decision: CardDecision): String = when (decision.action) {
        "click_allow", "click_review" -> "queued_auto"
        "block_safety" -> "blocked_safety"
        "block_filter" -> "blocked_filter"
        else -> "manual"
    }

    private fun enqueue(accountId: String, cardKey: String) {
        val q = queues.getOrPut(accountId) { ArrayDeque() }
        if (!q.contains(cardKey)) q.addLast(cardKey)
        processNext(accountId)
    }

    private fun processNext(accountId: String) {
        if (queueRunning[accountId] == true) return
        val q = queues[accountId] ?: return
        if (q.isEmpty()) return

        val cardKey = q.removeFirst()
        val cardMap = accountCards[accountId] ?: return
        val st = cardMap[cardKey] ?: return processNext(accountId)
        val account = store.getAccount(accountId) ?: return processNext(accountId)
        val cfg = store.getAutoApproveConfig()

        if (cfg.globalPaused || !account.autoApprove) {
            st.status = "manual"
            onStateChanged()
            return processNext(accountId)
        }

        val waitMs = maxOf(
            if (st.retries > 0) cfg.retryBackoffMs else cfg.clickDelayMs,
            st.nextActionAtMs - System.currentTimeMillis()
        )
        queueRunning[accountId] = true
        st.status = if (st.decision.action == "click_review") "clicking_review" else "clicking_allow"
        onStateChanged()

        handler.postDelayed({
            try {
                executeQueuedClick(accountId, cardKey)
            } finally {
                queueRunning[accountId] = false
                processNext(accountId)
            }
        }, maxOf(0L, waitMs))
    }

    private fun executeQueuedClick(accountId: String, cardKey: String) {
        val st = accountCards[accountId]?.get(cardKey) ?: return
        val account = store.getAccount(accountId) ?: return
        val cfg = store.getAutoApproveConfig()
        val decision = ApprovalMatcher.evaluateCardDecision(
            st.title, st.snippet, st.rawText, st.buttons, cfg, account.autoApprove, account.autoReviewStep
        )
        st.decision = decision
        if (decision.action != "click_allow" && decision.action != "click_review") {
            st.status = initialStatus(decision)
            onStateChanged()
            return
        }

        val btn = st.buttons.getOrNull(decision.targetButtonIndex) ?: return
        val reqId = "clk_${System.currentTimeMillis()}_${st.retries}"
        st.lastActionType = decision.action
        st.lastActionLabel = btn.text
        st.steps.add(btn.text)

        if (decision.action == "click_review") {
            recentReviewClicks[accountId] = Pair(System.currentTimeMillis(), st.steps.toList())
        }

        inFlightClicks[reqId] = Triple(accountId, cardKey, decision.action)
        val cmd = JSONObject().apply {
            put("requestId", reqId)
            put("cardKey", cardKey)
            put("buttonIndex", decision.targetButtonIndex)
            put("buttonText", btn.text)
            put("attempt", st.retries + 1)
        }
        val sent = sendClick(accountId, cmd)
        if (!sent) {
            inFlightClicks.remove(reqId)
            scheduleRetry(accountId, cardKey, "WebView akun belum siap")
        } else {
            scheduleVerify(accountId, cardKey, cfg.retryBackoffMs)
        }
    }

    fun handleClickResult(accountId: String, obj: JSONObject) {
        handler.post {
            val reqId = obj.optString("requestId", "")
            val meta = inFlightClicks.remove(reqId) ?: return@post
            val st = accountCards[meta.first]?.get(meta.second) ?: return@post
            if (!obj.optBoolean("ok", false)) {
                scheduleRetry(meta.first, meta.second, obj.optString("error", "Klik gagal"))
            } else {
                st.status = if (meta.third == "click_review") "review_clicked" else "verifying"
                onStateChanged()
            }
        }
    }

    private fun hasActiveAllowCard(accountId: String): Boolean {
        val map = accountCards[accountId] ?: return false
        return map.values.any { it.decision.action == "click_allow" }
    }

    private fun scheduleVerify(accountId: String, cardKey: String, backoffMs: Long) {
        cancelVerify(cardKey)
        val r = Runnable {
            verifyRunnables.remove(cardKey)
            val st = accountCards[accountId]?.get(cardKey) ?: return@Runnable
            // Do not retry Step 1 (Tinjau) while Step 2 Allow modal is already open
            if (st.lastActionType == "click_review" && hasActiveAllowCard(accountId)) {
                return@Runnable
            }
            if (st.status in listOf("review_clicked", "verifying", "clicking_allow", "clicking_review")) {
                scheduleRetry(accountId, cardKey, "Kartu masih muncul setelah klik")
            }
        }
        verifyRunnables[cardKey] = r
        handler.postDelayed(r, maxOf(1500L, backoffMs))
    }

    private fun cancelVerify(cardKey: String) {
        verifyRunnables.remove(cardKey)?.let { handler.removeCallbacks(it) }
    }

    private fun scheduleRetry(accountId: String, cardKey: String, reason: String) {
        val st = accountCards[accountId]?.get(cardKey) ?: return
        if (st.lastActionType == "click_review" && hasActiveAllowCard(accountId)) {
            return
        }
        val cfg = store.getAutoApproveConfig()
        st.retries++
        if (st.retries >= cfg.maxRetries) {
            st.status = "failed"
            st.decision = st.decision.copy(reason = "$reason (batas ${cfg.maxRetries}x retry)")
            store.getAccount(accountId)?.let { acc ->
                store.addHistory(
                    HistoryEntry(
                        accountId = acc.id,
                        accountName = acc.name,
                        cardTitle = st.title,
                        snippet = st.snippet,
                        status = "failed",
                        actionLabel = st.lastActionLabel,
                        reason = st.decision.reason,
                        steps = st.steps.toList()
                    )
                )
                notifyManual(acc, st)
            }
            onStateChanged()
            return
        }
        st.status = "queued_auto"
        st.nextActionAtMs = System.currentTimeMillis() + cfg.retryBackoffMs
        onStateChanged()
        enqueue(accountId, cardKey)
    }

    fun approveManual(accountId: String, cardKey: String) {
        handler.post {
            val st = accountCards[accountId]?.get(cardKey) ?: return@post
            val idx = st.buttons.indexOfFirst {
                it.role in listOf("allow_once", "allow_generic", "always_allow", "review")
            }
            if (idx == -1) return@post
            val btn = st.buttons[idx]
            val isRev = btn.role == "review"
            st.lastActionType = if (isRev) "click_review" else "manual_approve"
            st.lastActionLabel = btn.text
            st.steps.add(btn.text)
            if (isRev) recentReviewClicks[accountId] = Pair(System.currentTimeMillis(), st.steps.toList())
            sendClick(accountId, JSONObject().apply {
                put("requestId", "man_${System.currentTimeMillis()}")
                put("cardKey", cardKey)
                put("buttonIndex", idx)
                put("buttonText", btn.text)
                put("attempt", 1)
            })
            onStateChanged()
        }
    }

    fun denyManual(accountId: String, cardKey: String) {
        handler.post {
            val st = accountCards[accountId]?.get(cardKey) ?: return@post
            val idx = st.buttons.indexOfFirst { it.role == "deny" }
            if (idx == -1) return@post
            val btn = st.buttons[idx]
            st.lastActionType = "manual_deny"
            st.lastActionLabel = btn.text
            st.steps.add(btn.text)
            sendClick(accountId, JSONObject().apply {
                put("requestId", "den_${System.currentTimeMillis()}")
                put("cardKey", cardKey)
                put("buttonIndex", idx)
                put("buttonText", btn.text)
                put("attempt", 1)
            })
            onStateChanged()
        }
    }

    fun reevaluateAll() {
        handler.post {
            val cfg = store.getAutoApproveConfig()
            for ((accountId, map) in accountCards) {
                val acc = store.getAccount(accountId) ?: continue
                for ((cardKey, st) in map) {
                    val d = ApprovalMatcher.evaluateCardDecision(
                        st.title, st.snippet, st.rawText, st.buttons, cfg, acc.autoApprove, acc.autoReviewStep
                    )
                    st.decision = d
                    if (d.action == "click_allow" || d.action == "click_review") {
                        st.status = "queued_auto"
                        st.retries = 0
                        st.nextActionAtMs = 0L
                        enqueue(accountId, cardKey)
                    } else {
                        st.status = initialStatus(d)
                    }
                }
            }
            onStateChanged()
        }
    }

    fun clearAccount(accountId: String) {
        handler.post {
            accountCards.remove(accountId)?.keys?.forEach { cancelVerify(it) }
            queues.remove(accountId)
            recentReviewClicks.remove(accountId)
            onStateChanged()
        }
    }

    private fun notifyManual(account: Account, st: PendingCardState) {
        if (!store.getSettings().desktopNotifications) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("navigate_page", "decisions")
        }
        val pi = PendingIntent.getActivity(
            context,
            st.cardKey.hashCode(),
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(context, DECISION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notif_muse)
            .setContentTitle("Keputusan Diperlukan: ${account.name}")
            .setContentText("${st.title} — ${st.decision.reason}")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        nm.notify(st.cardKey.hashCode(), notif)
    }
}
