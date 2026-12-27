package com.musehub.app

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.util.UUID

data class Account(
    val id: String = "acc_" + UUID.randomUUID().toString().replace("-", "").take(12),
    val name: String,
    val platform: String = "muse",
    val url: String = "https://muse.ai",
    val color: String = "#06b6d4",
    val emoji: String = "",
    val pinned: Boolean = false,
    val autoApprove: Boolean = false,
    val autoReviewStep: Boolean = true,
    val createdAt: String = Instant.now().toString(),
    val lastActivityAt: String = Instant.now().toString()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("platform", platform)
        put("url", url)
        put("color", color)
        put("emoji", emoji)
        put("pinned", pinned)
        put("autoApprove", autoApprove)
        put("autoReviewStep", autoReviewStep)
        put("createdAt", createdAt)
        put("lastActivityAt", lastActivityAt)
    }

    companion object {
        fun fromJson(obj: JSONObject): Account {
            val now = Instant.now().toString()
            val plat = obj.optString("platform", "muse").ifBlank { "muse" }
            val defaultUrl = when (plat) {
                "simulator" -> "file:///android_asset/simulator.html"
                "chatgpt" -> "https://chatgpt.com"
                "claude" -> "https://claude.ai"
                "gemini" -> "https://gemini.google.com"
                else -> "https://muse.ai"
            }
            return Account(
                id = obj.optString("id").ifBlank { "acc_" + UUID.randomUUID().toString().replace("-", "").take(12) },
                name = obj.optString("name", "Muse AI").ifBlank { "Muse AI" },
                platform = plat,
                url = obj.optString("url", defaultUrl).ifBlank { defaultUrl },
                color = obj.optString("color", "#06b6d4").ifBlank { "#06b6d4" },
                emoji = obj.optString("emoji", ""),
                pinned = obj.optBoolean("pinned", false),
                autoApprove = obj.optBoolean("autoApprove", false),
                autoReviewStep = obj.optBoolean("autoReviewStep", true),
                createdAt = obj.optString("createdAt", now).ifBlank { now },
                lastActivityAt = obj.optString("lastActivityAt", now).ifBlank { now }
            )
        }
    }
}

data class AutoApproveConfig(
    val globalPaused: Boolean = false,
    val preferredButton: String = "allow_once",
    val autoReviewStep: Boolean = true,
    val clickDelayMs: Long = 600L,
    val scanIntervalMs: Long = 1500L,
    val maxRetries: Int = 5,
    val retryBackoffMs: Long = 2000L,
    val reviewStepTimeoutMs: Long = 12000L,
    val filterMode: String = "all_except_deny",
    val allowKeywords: List<String> = DEFAULT_ALLOW_KEYWORDS,
    val denyKeywords: List<String> = DEFAULT_DENY_KEYWORDS,
    val reviewButtonLabels: List<String> = DEFAULT_REVIEW_LABELS,
    val allowOnceLabels: List<String> = DEFAULT_ALLOW_ONCE_LABELS,
    val alwaysAllowLabels: List<String> = DEFAULT_ALWAYS_ALLOW_LABELS,
    val allowGenericLabels: List<String> = DEFAULT_ALLOW_GENERIC_LABELS,
    val denyButtonLabels: List<String> = DEFAULT_DENY_LABELS
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("globalPaused", globalPaused)
        put("preferredButton", preferredButton)
        put("autoReviewStep", autoReviewStep)
        put("clickDelayMs", clickDelayMs)
        put("scanIntervalMs", scanIntervalMs)
        put("maxRetries", maxRetries)
        put("retryBackoffMs", retryBackoffMs)
        put("reviewStepTimeoutMs", reviewStepTimeoutMs)
        put("filterMode", filterMode)
        put("allowKeywords", JSONArray(allowKeywords))
        put("denyKeywords", JSONArray(denyKeywords))
        put("reviewButtonLabels", JSONArray(reviewButtonLabels))
        put("allowOnceLabels", JSONArray(allowOnceLabels))
        put("alwaysAllowLabels", JSONArray(alwaysAllowLabels))
        put("allowGenericLabels", JSONArray(allowGenericLabels))
        put("denyButtonLabels", JSONArray(denyButtonLabels))
    }

    fun mergedWith(patch: JSONObject): AutoApproveConfig {
        fun readList(key: String, current: List<String>): List<String> {
            val arr = patch.optJSONArray(key) ?: return current
            val out = mutableListOf<String>()
            for (i in 0 until arr.length()) {
                val s = arr.optString(i, "").trim()
                if (s.isNotEmpty()) out.add(s)
            }
            return out
        }

        val pref = if (patch.has("preferredButton")) {
            if (patch.optString("preferredButton") == "always_allow") "always_allow" else "allow_once"
        } else preferredButton

        val mode = if (patch.has("filterMode")) {
            if (patch.optString("filterMode") == "only_allow_keywords") "only_allow_keywords" else "all_except_deny"
        } else filterMode

        return copy(
            globalPaused = if (patch.has("globalPaused")) patch.optBoolean("globalPaused", globalPaused) else globalPaused,
            preferredButton = pref,
            autoReviewStep = if (patch.has("autoReviewStep")) patch.optBoolean("autoReviewStep", autoReviewStep) else autoReviewStep,
            clickDelayMs = if (patch.has("clickDelayMs")) patch.optLong("clickDelayMs", clickDelayMs).coerceIn(0L, 15000L) else clickDelayMs,
            scanIntervalMs = if (patch.has("scanIntervalMs")) patch.optLong("scanIntervalMs", scanIntervalMs).coerceIn(500L, 15000L) else scanIntervalMs,
            maxRetries = if (patch.has("maxRetries")) patch.optInt("maxRetries", maxRetries).coerceIn(1, 15) else maxRetries,
            retryBackoffMs = if (patch.has("retryBackoffMs")) patch.optLong("retryBackoffMs", retryBackoffMs).coerceIn(500L, 30000L) else retryBackoffMs,
            reviewStepTimeoutMs = if (patch.has("reviewStepTimeoutMs")) patch.optLong("reviewStepTimeoutMs", reviewStepTimeoutMs).coerceIn(2000L, 60000L) else reviewStepTimeoutMs,
            filterMode = mode,
            allowKeywords = readList("allowKeywords", allowKeywords),
            denyKeywords = readList("denyKeywords", denyKeywords),
            reviewButtonLabels = readList("reviewButtonLabels", reviewButtonLabels),
            allowOnceLabels = readList("allowOnceLabels", allowOnceLabels),
            alwaysAllowLabels = readList("alwaysAllowLabels", alwaysAllowLabels),
            allowGenericLabels = readList("allowGenericLabels", allowGenericLabels),
            denyButtonLabels = readList("denyButtonLabels", denyButtonLabels)
        )
    }

    companion object {
        val DEFAULT_ALLOW_KEYWORDS = listOf(
            "posting", "post", "publish", "publikasikan", "unggah", "upload",
            "jadwalkan", "schedule", "kirim", "send", "share", "bagikan",
            "threads", "instagram", "facebook", "tiktok", "x", "linkedin"
        )
        val DEFAULT_DENY_KEYWORDS = listOf(
            "konfirmasi pembayaran", "bayar sekarang", "selesaikan pembayaran",
            "confirm payment", "pay now", "complete purchase", "checkout pembayaran",
            "transfer dana", "kirim uang", "hapus akun", "delete account",
            "permanently delete", "hapus permanen"
        )
        val DEFAULT_REVIEW_LABELS = listOf(
            "tinjau", "tinjau & setujui", "tinjau postingan", "tinjau tindakan",
            "review", "review & approve", "review action", "review post", "periksa"
        )
        val DEFAULT_ALLOW_ONCE_LABELS = listOf(
            "izinkan sekali", "allow once", "setujui sekali", "approve once"
        )
        val DEFAULT_ALWAYS_ALLOW_LABELS = listOf(
            "selalu izinkan", "izinkan selalu", "always allow", "always approve"
        )
        val DEFAULT_ALLOW_GENERIC_LABELS = listOf(
            "izinkan", "allow", "setujui", "approve", "accept", "terima",
            "konfirmasi", "confirm", "konfirmasi & posting", "posting sekarang",
            "posting", "publikasikan", "publish", "post now", "ya, izinkan",
            "yes, allow", "lanjutkan & posting", "continue", "proceed", "run",
            "lanjut", "skip", "lewati"
        )
        val DEFAULT_DENY_LABELS = listOf(
            "tolak", "deny", "reject", "decline", "batalkan", "batal",
            "cancel", "jangan izinkan", "don't allow"
        )

        fun fromJson(obj: JSONObject?): AutoApproveConfig {
            if (obj == null) return AutoApproveConfig()
            return AutoApproveConfig().mergedWith(obj)
        }
    }
}

data class AppSettings(
    val theme: String = "dark-slate",
    val viewMode: String = "grid",
    val backgroundServiceEnabled: Boolean = true,
    val desktopNotifications: Boolean = true,
    val collapsedHomeGroups: Map<String, Boolean> = emptyMap()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("theme", theme)
        put("viewMode", viewMode)
        put("backgroundServiceEnabled", backgroundServiceEnabled)
        put("desktopNotifications", desktopNotifications)
        put("collapsedHomeGroups", JSONObject().also { map ->
            collapsedHomeGroups.forEach { (k, v) -> map.put(k, v) }
        })
    }

    fun mergedWith(patch: JSONObject): AppSettings {
        val nextTheme = if (patch.has("theme")) patch.optString("theme", theme) else theme
        val nextView = if (patch.has("viewMode")) {
            val vm = patch.optString("viewMode", viewMode)
            if (vm in listOf("grid", "list", "compact")) vm else "grid"
        } else viewMode

        val nextCollapsed = collapsedHomeGroups.toMutableMap()
        patch.optJSONObject("collapsedHomeGroups")?.let { obj ->
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                nextCollapsed[k] = obj.optBoolean(k, false)
            }
        }

        return copy(
            theme = nextTheme,
            viewMode = nextView,
            backgroundServiceEnabled = if (patch.has("backgroundServiceEnabled")) {
                patch.optBoolean("backgroundServiceEnabled", backgroundServiceEnabled)
            } else backgroundServiceEnabled,
            desktopNotifications = if (patch.has("desktopNotifications")) {
                patch.optBoolean("desktopNotifications", desktopNotifications)
            } else desktopNotifications,
            collapsedHomeGroups = nextCollapsed
        )
    }

    companion object {
        fun fromJson(obj: JSONObject?): AppSettings {
            if (obj == null) return AppSettings()
            return AppSettings().mergedWith(obj)
        }
    }
}

data class CardButton(
    val text: String,
    val role: String
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("text", text)
        put("role", role)
    }

    companion object {
        fun fromJson(obj: JSONObject): CardButton = CardButton(
            text = obj.optString("text", ""),
            role = obj.optString("role", "other")
        )
    }
}

data class ApprovalCard(
    val cardKey: String,
    val title: String,
    val snippet: String,
    val rawText: String,
    val buttons: List<CardButton>,
    val isDialog: Boolean = false
)

data class CardDecision(
    val action: String,
    val targetButtonIndex: Int,
    val reason: String,
    val matchedKeyword: String? = null
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("action", action)
        put("targetButtonIndex", targetButtonIndex)
        put("reason", reason)
        put("matchedKeyword", matchedKeyword ?: JSONObject.NULL)
    }
}

data class PendingCardState(
    val cardKey: String,
    val accountId: String,
    val accountName: String,
    val title: String,
    val snippet: String,
    val rawText: String,
    val buttons: List<CardButton>,
    val isDialog: Boolean,
    var decision: CardDecision,
    var status: String,
    val firstSeenAt: String,
    var lastSeenAt: String,
    var retries: Int = 0,
    var nextActionAtMs: Long = 0L,
    var lastActionType: String? = null,
    var lastActionLabel: String = "",
    val steps: MutableList<String> = mutableListOf()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("cardKey", cardKey)
        put("accountId", accountId)
        put("accountName", accountName)
        put("title", title)
        put("snippet", snippet)
        put("buttons", JSONArray().also { arr -> buttons.forEach { arr.put(it.toJson()) } })
        put("isDialog", isDialog)
        put("decision", decision.toJson())
        put("status", status)
        put("firstSeenAt", firstSeenAt)
        put("lastSeenAt", lastSeenAt)
        put("retries", retries)
    }
}

data class HistoryEntry(
    val id: String = "hist_" + UUID.randomUUID().toString().replace("-", "").take(10),
    val timestamp: String = Instant.now().toString(),
    val accountId: String,
    val accountName: String,
    val cardTitle: String,
    val snippet: String = "",
    val status: String,
    val actionLabel: String = "",
    val reason: String = "",
    val steps: List<String> = emptyList()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("timestamp", timestamp)
        put("accountId", accountId)
        put("accountName", accountName)
        put("cardTitle", cardTitle)
        put("snippet", snippet)
        put("status", status)
        put("actionLabel", actionLabel)
        put("reason", reason)
        put("steps", JSONArray(steps))
    }

    companion object {
        fun fromJson(obj: JSONObject): HistoryEntry {
            val stepsArr = obj.optJSONArray("steps")
            val stepsList = mutableListOf<String>()
            if (stepsArr != null) {
                for (i in 0 until stepsArr.length()) {
                    stepsList.add(stepsArr.optString(i, ""))
                }
            }
            return HistoryEntry(
                id = obj.optString("id").ifBlank { "hist_" + UUID.randomUUID().toString().replace("-", "").take(10) },
                timestamp = obj.optString("timestamp", Instant.now().toString()),
                accountId = obj.optString("accountId", ""),
                accountName = obj.optString("accountName", ""),
                cardTitle = obj.optString("cardTitle", "Permintaan agen"),
                snippet = obj.optString("snippet", ""),
                status = obj.optString("status", "auto_approved"),
                actionLabel = obj.optString("actionLabel", ""),
                reason = obj.optString("reason", ""),
                steps = stepsList
            )
        }
    }
}
