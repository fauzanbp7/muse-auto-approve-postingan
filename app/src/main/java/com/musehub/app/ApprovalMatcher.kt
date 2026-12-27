package com.musehub.app

object ApprovalMatcher {

    val CONTEXT_PHRASES = listOf(
        "izin", "persetujuan", "tinjau", "konfirmasi", "posting", "publikasikan",
        "permission", "approval", "wants to", "needs your approval", "review before",
        "let muse", "allow muse", "ready to post", "siap diposting",
        "membutuhkan persetujuan", "meminta izin", "perlu ditinjau",
        "action required", "butuh persetujuan", "minta izin", "request",
        "allow this", "approve action"
    )

    fun normalizeText(input: String?): String {
        if (input.isNullOrBlank()) return ""
        return input
            .lowercase()
            .replace('\u2019', '\'')
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun matchesExactOrBoundary(norm: String, candidates: List<String>): Boolean {
        if (norm.isEmpty()) return false
        for (label in candidates) {
            if (norm == label) return true
        }
        for (label in candidates) {
            if (label.length >= 4 && (norm.startsWith("$label ") || norm.endsWith(" $label"))) {
                return true
            }
        }
        return false
    }

    fun classifyButtonText(text: String?, config: AutoApproveConfig = AutoApproveConfig()): String {
        val norm = normalizeText(text)
        if (norm.isEmpty()) return "other"

        val allowOnce = config.allowOnceLabels.map(::normalizeText).filter { it.isNotEmpty() }
        val alwaysAllow = config.alwaysAllowLabels.map(::normalizeText).filter { it.isNotEmpty() }
        val deny = config.denyButtonLabels.map(::normalizeText).filter { it.isNotEmpty() }
        val review = config.reviewButtonLabels.map(::normalizeText).filter { it.isNotEmpty() }
        val allowGeneric = config.allowGenericLabels.map(::normalizeText).filter { it.isNotEmpty() }

        if (matchesExactOrBoundary(norm, allowOnce)) return "allow_once"
        if (matchesExactOrBoundary(norm, alwaysAllow)) return "always_allow"
        if (matchesExactOrBoundary(norm, deny)) return "deny"
        if (matchesExactOrBoundary(norm, review)) return "review"
        if (matchesExactOrBoundary(norm, allowGeneric)) return "allow_generic"

        for (label in allowOnce) if (label.length >= 6 && norm.contains(label)) return "allow_once"
        for (label in alwaysAllow) if (label.length >= 6 && norm.contains(label)) return "always_allow"
        for (label in deny) if (label.length >= 5 && norm.contains(label)) return "deny"
        for (label in review) if (label.length >= 6 && norm.contains(label)) return "review"
        for (label in allowGeneric) if (label.length >= 6 && norm.contains(label)) return "allow_generic"

        return "other"
    }

    fun hasApprovalContext(
        cardText: String,
        buttons: List<CardButton>,
        isDialog: Boolean = false,
        config: AutoApproveConfig = AutoApproveConfig()
    ): Boolean {
        if (buttons.isEmpty()) return false
        val roles = buttons.map { if (it.role.isNotEmpty()) it.role else classifyButtonText(it.text, config) }
        val hasAction = roles.any { it == "review" || it == "allow_once" || it == "always_allow" || it == "allow_generic" }
        if (!hasAction) return false
        if (roles.contains("deny")) return true
        if (roles.contains("allow_once") || roles.contains("always_allow")) return true
        val norm = normalizeText(cardText)
        if (CONTEXT_PHRASES.any { norm.contains(it) }) return true
        return isDialog && hasAction
    }

    fun findMatchedKeyword(text: String, keywords: List<String>): String? {
        val norm = normalizeText(text)
        if (norm.isEmpty()) return null
        for (rawKw in keywords) {
            val kw = normalizeText(rawKw)
            if (kw.isEmpty()) continue
            if (kw.length <= 2) {
                val escaped = Regex.escape(kw)
                val re = Regex("(?:^|[^a-z0-9])$escaped(?:$|[^a-z0-9])")
                if (re.containsMatchIn(norm)) return rawKw
            } else if (norm.contains(kw)) {
                return rawKw
            }
        }
        return null
    }

    private fun selectPreferredAllowIndex(buttons: List<CardButton>, preferredButton: String): Int {
        val priority = if (preferredButton == "always_allow") {
            listOf("always_allow", "allow_once", "allow_generic")
        } else {
            listOf("allow_once", "allow_generic", "always_allow")
        }
        for (role in priority) {
            val idx = buttons.indexOfFirst { it.role == role }
            if (idx != -1) return idx
        }
        return -1
    }

    private val SOCIAL_POST_MARKERS = listOf(
        "buat reel", "buat postingan", "halaman facebook", "terbitkan",
        "create reel", "create post", "facebook pages", "publish", "posting"
    )

    private val CAPTION_SECTION_REGEX = Regex("\\b(keterangan|caption)\\b", RegexOption.IGNORE_CASE)

    fun textForSafetyCheck(combined: String): String {
        val norm = normalizeText(combined)
        val isSocialPost = SOCIAL_POST_MARKERS.any { norm.contains(it) }
        if (!isSocialPost) return combined
        val match = CAPTION_SECTION_REGEX.find(combined) ?: return combined
        return combined.substring(0, match.range.first)
    }

    fun evaluateCardDecision(
        title: String,
        snippet: String,
        rawText: String,
        buttons: List<CardButton>,
        config: AutoApproveConfig,
        accountAutoApprove: Boolean,
        accountAutoReviewStep: Boolean
    ): CardDecision {
        val resolvedButtons = buttons.map {
            if (it.role.isNotEmpty() && it.role != "other") it
            else it.copy(role = classifyButtonText(it.text, config))
        }
        val combined = listOf(title, snippet, rawText).filter { it.isNotBlank() }.joinToString(" ")
        val safetyText = textForSafetyCheck(combined)

        // 1. Always enforce safety deny keywords (excluding social media caption bodies)
        val denyMatch = findMatchedKeyword(safetyText, config.denyKeywords)
        if (denyMatch != null) {
            return CardDecision(
                action = "block_safety",
                targetButtonIndex = -1,
                reason = "Diblokir demi keamanan karena mengandung kata terlarang: \"$denyMatch\"",
                matchedKeyword = denyMatch
            )
        }

        // 2. Enforce strict allow keyword mode if selected
        if (config.filterMode == "only_allow_keywords") {
            val allowMatch = findMatchedKeyword(combined, config.allowKeywords)
            if (allowMatch == null) {
                return CardDecision(
                    action = "block_filter",
                    targetButtonIndex = -1,
                    reason = "Tidak cocok dengan filter kata kunci yang diizinkan",
                    matchedKeyword = null
                )
            }
        }

        // 3. Respect global pause & per-account toggle
        if (config.globalPaused || !accountAutoApprove) {
            return CardDecision(
                action = "manual",
                targetButtonIndex = -1,
                reason = if (config.globalPaused) "Auto-Approve sedang dijeda global" else "Auto-Approve akun nonaktif"
            )
        }

        // 4. Prefer Allow button over Review (handles Step 2 / direct approval)
        val allowIdx = selectPreferredAllowIndex(resolvedButtons, config.preferredButton)
        if (allowIdx != -1) {
            val btn = resolvedButtons[allowIdx]
            return CardDecision(
                action = "click_allow",
                targetButtonIndex = allowIdx,
                reason = "Menyetujui otomatis lewat tombol \"${btn.text}\" (${btn.role})",
                matchedKeyword = findMatchedKeyword(combined, config.allowKeywords)
            )
        }

        // 5. Step 1: Review / Tinjau button
        val reviewIdx = resolvedButtons.indexOfFirst { it.role == "review" }
        val reviewEnabled = config.autoReviewStep && accountAutoReviewStep
        if (reviewIdx != -1) {
            return if (reviewEnabled) {
                val btn = resolvedButtons[reviewIdx]
                CardDecision(
                    action = "click_review",
                    targetButtonIndex = reviewIdx,
                    reason = "Langkah 1/2: Membuka tinjauan lewat tombol \"${btn.text}\"",
                    matchedKeyword = findMatchedKeyword(combined, config.allowKeywords)
                )
            } else {
                CardDecision(
                    action = "manual",
                    targetButtonIndex = reviewIdx,
                    reason = "Auto-Tinjau dinonaktifkan; menunggu tinjauan manual"
                )
            }
        }

        return CardDecision(
            action = "manual",
            targetButtonIndex = -1,
            reason = "Tidak ditemukan tombol persetujuan atau tinjau yang cocok"
        )
    }

    fun computeCardFingerprint(title: String, snippet: String, buttons: List<CardButton>): String {
        val normTitle = normalizeText(title)
        val normSnippet = normalizeText(snippet).take(180)
        val btnPart = buttons.map { "${it.role}:${normalizeText(it.text)}" }.sorted().joinToString("|")
        val base = "$normTitle||$normSnippet||$btnPart"
        var hash = 5381L
        for (ch in base) {
            hash = (((hash shl 5) + hash) + ch.code.toLong()) and 0xFFFFFFFFL
        }
        return "fp_" + hash.toString(16).padStart(8, '0')
    }
}
