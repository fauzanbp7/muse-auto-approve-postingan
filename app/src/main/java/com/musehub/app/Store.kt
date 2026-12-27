package com.musehub.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant

class Store(context: Context) {

    companion object {
        const val MAX_HISTORY = 500
    }

    private val file = File(context.filesDir, "muse-hub-data.json")
    private val lock = Any()

    private val accounts = mutableListOf<Account>()
    private var autoApproveConfig = AutoApproveConfig()
    private var settings = AppSettings()
    private val history = mutableListOf<HistoryEntry>()

    init {
        load()
    }

    private fun load() {
        synchronized(lock) {
            if (!file.exists()) {
                saveLocked()
                return
            }
            try {
                val root = JSONObject(file.readText(Charsets.UTF_8))
                accounts.clear()
                root.optJSONArray("accounts")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        accounts.add(Account.fromJson(arr.getJSONObject(i)))
                    }
                }
                autoApproveConfig = AutoApproveConfig.fromJson(root.optJSONObject("autoApproveConfig"))
                settings = AppSettings.fromJson(root.optJSONObject("settings"))
                history.clear()
                root.optJSONArray("history")?.let { arr ->
                    for (i in 0 until minOf(arr.length(), MAX_HISTORY)) {
                        history.add(HistoryEntry.fromJson(arr.getJSONObject(i)))
                    }
                }
            } catch (_e: Exception) {
                saveLocked()
            }
        }
    }

    private fun saveLocked() {
        val root = JSONObject().apply {
            put("version", 1)
            put("accounts", JSONArray().also { arr -> accounts.forEach { arr.put(it.toJson()) } })
            put("autoApproveConfig", autoApproveConfig.toJson())
            put("settings", settings.toJson())
            put("history", JSONArray().also { arr -> history.forEach { arr.put(it.toJson()) } })
        }
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(root.toString(2), Charsets.UTF_8)
        tmp.renameTo(file)
    }

    fun getAccounts(): List<Account> = synchronized(lock) { accounts.toList() }

    fun getAccount(id: String): Account? = synchronized(lock) { accounts.find { it.id == id } }

    fun addAccount(input: JSONObject): Account = synchronized(lock) {
        val acc = Account.fromJson(input)
        accounts.add(acc)
        saveLocked()
        acc
    }

    fun updateAccount(id: String, patch: JSONObject): Account? = synchronized(lock) {
        val idx = accounts.indexOfFirst { it.id == id }
        if (idx == -1) return null
        val cur = accounts[idx]
        val updated = cur.copy(
            name = if (patch.has("name")) patch.optString("name", cur.name).ifBlank { cur.name } else cur.name,
            platform = if (patch.has("platform")) patch.optString("platform", cur.platform) else cur.platform,
            url = if (patch.has("url")) patch.optString("url", cur.url).ifBlank { cur.url } else cur.url,
            color = if (patch.has("color")) patch.optString("color", cur.color) else cur.color,
            emoji = if (patch.has("emoji")) patch.optString("emoji", cur.emoji) else cur.emoji,
            pinned = if (patch.has("pinned")) patch.optBoolean("pinned", cur.pinned) else cur.pinned,
            autoApprove = if (patch.has("autoApprove")) patch.optBoolean("autoApprove", cur.autoApprove) else cur.autoApprove,
            autoReviewStep = if (patch.has("autoReviewStep")) patch.optBoolean("autoReviewStep", cur.autoReviewStep) else cur.autoReviewStep,
            lastActivityAt = if (patch.has("lastActivityAt")) patch.optString("lastActivityAt", cur.lastActivityAt) else cur.lastActivityAt
        )
        accounts[idx] = updated
        saveLocked()
        updated
    }

    fun touchActivity(id: String) = synchronized(lock) {
        val idx = accounts.indexOfFirst { it.id == id }
        if (idx != -1) {
            accounts[idx] = accounts[idx].copy(lastActivityAt = Instant.now().toString())
            saveLocked()
        }
    }

    fun deleteAccount(id: String): Boolean = synchronized(lock) {
        val removed = accounts.removeAll { it.id == id }
        if (removed) saveLocked()
        removed
    }

    fun bulkSetAutoApprove(filter: String, enabled: Boolean): Int = synchronized(lock) {
        var count = 0
        for (i in accounts.indices) {
            val a = accounts[i]
            val match = filter.isBlank() ||
                a.platform == filter ||
                (filter == "muse_like" && a.platform in listOf("muse", "simulator", "custom"))
            if (match) {
                accounts[i] = a.copy(autoApprove = enabled)
                count++
            }
        }
        saveLocked()
        count
    }

    fun getAutoApproveConfig(): AutoApproveConfig = synchronized(lock) { autoApproveConfig }

    fun updateAutoApproveConfig(patch: JSONObject): AutoApproveConfig = synchronized(lock) {
        autoApproveConfig = autoApproveConfig.mergedWith(patch)
        saveLocked()
        autoApproveConfig
    }

    fun getSettings(): AppSettings = synchronized(lock) { settings }

    fun updateSettings(patch: JSONObject): AppSettings = synchronized(lock) {
        settings = settings.mergedWith(patch)
        saveLocked()
        settings
    }

    fun getHistory(): List<HistoryEntry> = synchronized(lock) { history.toList() }

    fun addHistory(entry: HistoryEntry) = synchronized(lock) {
        history.add(0, entry)
        if (history.size > MAX_HISTORY) {
            history.subList(MAX_HISTORY, history.size).clear()
        }
        saveLocked()
    }

    fun clearHistory(): Int = synchronized(lock) {
        val n = history.size
        history.clear()
        saveLocked()
        n
    }

    fun exportJson(): String = synchronized(lock) {
        JSONObject().apply {
            put("format", "muse-hub-config")
            put("version", 1)
            put("exportedAt", Instant.now().toString())
            put("accounts", JSONArray().also { arr -> accounts.forEach { arr.put(it.toJson()) } })
            put("autoApproveConfig", autoApproveConfig.toJson())
            put("settings", settings.toJson())
        }.toString(2)
    }

    fun importJson(raw: String): Int = synchronized(lock) {
        val obj = JSONObject(raw)
        obj.optJSONObject("autoApproveConfig")?.let { autoApproveConfig = autoApproveConfig.mergedWith(it) }
        obj.optJSONObject("settings")?.let { settings = settings.mergedWith(it) }
        var added = 0
        obj.optJSONArray("accounts")?.let { arr ->
            val existingIds = accounts.map { it.id }.toMutableSet()
            for (i in 0 until arr.length()) {
                val acc = Account.fromJson(arr.getJSONObject(i))
                if (existingIds.add(acc.id)) {
                    accounts.add(acc)
                    added++
                }
            }
        }
        saveLocked()
        added
    }
}
