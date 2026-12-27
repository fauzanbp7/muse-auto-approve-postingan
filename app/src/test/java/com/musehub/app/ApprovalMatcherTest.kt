package com.musehub.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ApprovalMatcherTest {

    private val defaultConfig = AutoApproveConfig()

    @Test
    fun normalizeTextCollapsesWhitespaceAndLowercases() {
        assertEquals("tinjau postingan baru", ApprovalMatcher.normalizeText("  Tinjau   Postingan\nBaru  "))
        assertEquals("don't allow", ApprovalMatcher.normalizeText("Don\u2019t Allow"))
    }

    @Test
    fun classifyButtonTextRecognizesIndonesianAndEnglishRoles() {
        assertEquals("review", ApprovalMatcher.classifyButtonText("Tinjau", defaultConfig))
        assertEquals("review", ApprovalMatcher.classifyButtonText("Review & Approve", defaultConfig))
        assertEquals("allow_once", ApprovalMatcher.classifyButtonText("Izinkan sekali", defaultConfig))
        assertEquals("allow_once", ApprovalMatcher.classifyButtonText("Allow once", defaultConfig))
        assertEquals("always_allow", ApprovalMatcher.classifyButtonText("Selalu izinkan", defaultConfig))
        assertEquals("always_allow", ApprovalMatcher.classifyButtonText("Always allow", defaultConfig))
        assertEquals("allow_generic", ApprovalMatcher.classifyButtonText("Posting sekarang", defaultConfig))
        assertEquals("allow_generic", ApprovalMatcher.classifyButtonText("Accept", defaultConfig))
        assertEquals("allow_generic", ApprovalMatcher.classifyButtonText("Proceed", defaultConfig))
        assertEquals("allow_generic", ApprovalMatcher.classifyButtonText("Terima", defaultConfig))
        assertEquals("deny", ApprovalMatcher.classifyButtonText("Tolak", defaultConfig))
        assertEquals("deny", ApprovalMatcher.classifyButtonText("Don't allow", defaultConfig))
        assertEquals("other", ApprovalMatcher.classifyButtonText("Edit profil", defaultConfig))
    }

    @Test
    fun hasApprovalContextRejectsIsolatedGenericButton() {
        val ok = ApprovalMatcher.hasApprovalContext(
            cardText = "Navigasi beranda dan profil pengguna",
            buttons = listOf(CardButton("Lanjutkan", "allow_generic")),
            isDialog = false,
            config = defaultConfig
        )
        assertFalse(ok)
    }

    @Test
    fun hasApprovalContextAcceptsCardWithDenyAndReview() {
        val ok = ApprovalMatcher.hasApprovalContext(
            cardText = "Draft posting Threads",
            buttons = listOf(CardButton("Tinjau", "review"), CardButton("Tolak", "deny")),
            isDialog = false,
            config = defaultConfig
        )
        assertTrue(ok)
    }

    @Test
    fun evaluateStep1ClicksTinjauWhenAutoReviewEnabled() {
        val decision = ApprovalMatcher.evaluateCardDecision(
            title = "Posting Threads #1",
            snippet = "Muse siap memposting artikel.",
            rawText = "Klik Tinjau sebelum publikasi.",
            buttons = listOf(CardButton("Tinjau", "review"), CardButton("Tolak", "deny")),
            config = defaultConfig,
            accountAutoApprove = true,
            accountAutoReviewStep = true
        )
        assertEquals("click_review", decision.action)
        assertEquals(0, decision.targetButtonIndex)
    }

    @Test
    fun evaluateStep1HoldsManuallyWhenAutoReviewDisabled() {
        val decision = ApprovalMatcher.evaluateCardDecision(
            title = "Posting Threads #1",
            snippet = "Klik Tinjau sebelum publikasi.",
            rawText = "",
            buttons = listOf(CardButton("Tinjau", "review"), CardButton("Tolak", "deny")),
            config = defaultConfig,
            accountAutoApprove = true,
            accountAutoReviewStep = false
        )
        assertEquals("manual", decision.action)
    }

    @Test
    fun evaluateStep2PrefersAllowOnceByDefault() {
        val decision = ApprovalMatcher.evaluateCardDecision(
            title = "Tinjau & Konfirmasi Posting",
            snippet = "Izinkan Muse memposting ke Instagram?",
            rawText = "",
            buttons = listOf(
                CardButton("Selalu izinkan", "always_allow"),
                CardButton("Izinkan sekali", "allow_once"),
                CardButton("Tolak", "deny")
            ),
            config = defaultConfig.copy(preferredButton = "allow_once"),
            accountAutoApprove = true,
            accountAutoReviewStep = true
        )
        assertEquals("click_allow", decision.action)
        assertEquals(1, decision.targetButtonIndex)
    }

    @Test
    fun evaluateStep2RespectsAlwaysAllowPreference() {
        val decision = ApprovalMatcher.evaluateCardDecision(
            title = "Confirm Post",
            snippet = "Allow Muse to publish?",
            rawText = "",
            buttons = listOf(
                CardButton("Allow once", "allow_once"),
                CardButton("Always allow", "always_allow"),
                CardButton("Deny", "deny")
            ),
            config = defaultConfig.copy(preferredButton = "always_allow"),
            accountAutoApprove = true,
            accountAutoReviewStep = true
        )
        assertEquals("click_allow", decision.action)
        assertEquals(1, decision.targetButtonIndex)
    }

    @Test
    fun evaluateBlocksPaymentCardForSafety() {
        val decision = ApprovalMatcher.evaluateCardDecision(
            title = "Konfirmasi Pembayaran Rp 500.000",
            snippet = "Checkout langganan iklan.",
            rawText = "",
            buttons = listOf(CardButton("Izinkan sekali", "allow_once"), CardButton("Tolak", "deny")),
            config = defaultConfig,
            accountAutoApprove = true,
            accountAutoReviewStep = true
        )
        assertEquals("block_safety", decision.action)
        assertEquals(-1, decision.targetButtonIndex)
    }

    @Test
    fun evaluateEnforcesAllowKeywordFilterMode() {
        val strictCfg = defaultConfig.copy(
            filterMode = "only_allow_keywords",
            allowKeywords = listOf("threads", "instagram")
        )
        val blocked = ApprovalMatcher.evaluateCardDecision(
            title = "Kirim email ke vendor",
            snippet = "Apakah Anda mengizinkan?",
            rawText = "",
            buttons = listOf(CardButton("Izinkan sekali", "allow_once")),
            config = strictCfg,
            accountAutoApprove = true,
            accountAutoReviewStep = true
        )
        assertEquals("block_filter", blocked.action)

        val allowed = ApprovalMatcher.evaluateCardDecision(
            title = "Siap posting ke Threads",
            snippet = "Draf selesai.",
            rawText = "",
            buttons = listOf(CardButton("Izinkan sekali", "allow_once")),
            config = strictCfg,
            accountAutoApprove = true,
            accountAutoReviewStep = true
        )
        assertEquals("click_allow", allowed.action)
    }

    @Test
    fun evaluateApprovesIndonesianFacebookReelModalIgnoringCaptionWords() {
        val raw = "Izinkan Muse untuk buat, jadwalkan, terbitkan, dan hapus postingan dan edit draf di Halaman Facebook Anda? " +
            "Tindakan Buat reel ID Halaman Facebook 100000000000000 Privasi Publik " +
            "Keterangan Contoh Postingan Reel Promo Produk! Bayar sekarang atau transfer dana tetap dibahas di video promo."
        val decision = ApprovalMatcher.evaluateCardDecision(
            title = "Izinkan Muse untuk buat, jadwalkan, terbitkan, dan hapus postingan dan edit draf di Halaman Facebook Anda?",
            snippet = "Muse ingin memposting contoh video Reel ke Halaman Anda.",
            rawText = raw,
            buttons = listOf(CardButton("Izinkan", "allow_generic"), CardButton("Tolak", "deny")),
            config = defaultConfig,
            accountAutoApprove = true,
            accountAutoReviewStep = true
        )
        assertEquals("click_allow", decision.action)
        assertEquals(0, decision.targetButtonIndex)
    }

    @Test
    fun evaluateApprovesEnglishFacebookReelModal() {
        val raw = "Allow Muse to create, schedule, publish, and delete posts and edit drafts on your Facebook Pages? " +
            "Action Create reel Facebook Page ID 100000000000000 Privacy Public Caption Sample Reel promo caption."
        val decision = ApprovalMatcher.evaluateCardDecision(
            title = "Allow Muse to create, schedule, publish, and delete posts and edit drafts on your Facebook Pages?",
            snippet = "Muse wants to publish a sample Reel to your Page.",
            rawText = raw,
            buttons = listOf(CardButton("Allow", "allow_generic"), CardButton("Deny", "deny")),
            config = defaultConfig,
            accountAutoApprove = true,
            accountAutoReviewStep = true
        )
        assertEquals("click_allow", decision.action)
        assertEquals(0, decision.targetButtonIndex)
    }

    @Test
    fun evaluateRespectsGlobalPauseAndAccountOff() {
        val paused = ApprovalMatcher.evaluateCardDecision(
            title = "Posting sekarang",
            snippet = "Siap diposting.",
            rawText = "",
            buttons = listOf(CardButton("Izinkan sekali", "allow_once")),
            config = defaultConfig.copy(globalPaused = true),
            accountAutoApprove = true,
            accountAutoReviewStep = true
        )
        assertEquals("manual", paused.action)

        val accountOff = ApprovalMatcher.evaluateCardDecision(
            title = "Posting sekarang",
            snippet = "Siap diposting.",
            rawText = "",
            buttons = listOf(CardButton("Izinkan sekali", "allow_once")),
            config = defaultConfig,
            accountAutoApprove = false,
            accountAutoReviewStep = true
        )
        assertEquals("manual", accountOff.action)
    }

    @Test
    fun fingerprintIsDeterministicAcrossButtonOrder() {
        val fp1 = ApprovalMatcher.computeCardFingerprint(
            title = "Konfirmasi Posting",
            snippet = "Publikasikan ke Threads",
            buttons = listOf(CardButton("Tolak", "deny"), CardButton("Tinjau", "review"))
        )
        val fp2 = ApprovalMatcher.computeCardFingerprint(
            title = "  konfirmasi  posting ",
            snippet = "publikasikan ke threads",
            buttons = listOf(CardButton("Tinjau", "review"), CardButton("Tolak", "deny"))
        )
        assertEquals(fp1, fp2)
    }
}
