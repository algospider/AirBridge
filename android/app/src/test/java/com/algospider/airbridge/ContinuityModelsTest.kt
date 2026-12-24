package com.algospider.airbridge

import com.algospider.airbridge.continuity.ContinuityModels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContinuityModelsTest {

    @Test
    fun clipboard_hash_matches_cross_platform_sha256_contract() {
        val textHash = ContinuityModels.computeTextHash("hello s25")
        // Matches Python hashlib.sha256(b"text:hello s25").hexdigest()
        assertEquals("b44e47f0473b9068503cd353d45f83204508c0af1ad40132eaff2a52e0e79236", textHash)
    }

    @Test
    fun notification_filter_excludes_self_group_summary_and_muted_packages() {
        assertFalse(
            ContinuityModels.shouldMirrorNotification(
                pkg = "com.algospider.airbridge",
                ownPkg = "com.algospider.airbridge",
                isGroupSummary = false,
                hasMediaSession = false,
                mutedPackages = emptySet()
            )
        )
        assertFalse(
            ContinuityModels.shouldMirrorNotification(
                pkg = "com.whatsapp",
                ownPkg = "com.algospider.airbridge",
                isGroupSummary = true,
                hasMediaSession = false,
                mutedPackages = emptySet()
            )
        )
        assertFalse(
            ContinuityModels.shouldMirrorNotification(
                pkg = "com.spam.app",
                ownPkg = "com.algospider.airbridge",
                isGroupSummary = false,
                hasMediaSession = false,
                mutedPackages = setOf("com.spam.app")
            )
        )
        assertTrue(
            ContinuityModels.shouldMirrorNotification(
                pkg = "com.whatsapp",
                ownPkg = "com.algospider.airbridge",
                isGroupSummary = false,
                hasMediaSession = false,
                mutedPackages = setOf("com.spam.app")
            )
        )
        assertFalse(
            ContinuityModels.shouldMirrorNotification(
                pkg = "com.snapchat.android",
                ownPkg = "com.algospider.airbridge",
                isGroupSummary = false,
                hasMediaSession = false,
                mutedPackages = emptySet(),
                isOngoingBackground = true
            )
        )
    }

    @Test
    fun handoff_url_normalization_extracts_first_http_link() {
        val extracted = ContinuityModels.extractFirstUrl("Check this out: https://example.com/docs?q=1 thanks!")
        assertEquals("https://example.com/docs?q=1", extracted)
        assertEquals("", ContinuityModels.extractFirstUrl("plain note without link"))
    }

    @Test
    fun remote_touch_mapping_accounts_for_letterboxing() {
        // Container 1000x1000 showing 16:9 image (1000x562.5 centered vertically -> y offset 218.75..781.25)
        val center = ContinuityModels.mapViewPointToRemoteNormalized(500f, 500f, 1000f, 1000f, 1600, 900)
        assertEquals(0.5f, center.first, 0.01f)
        assertEquals(0.5f, center.second, 0.01f)

        // Tap above top letterbox clamps to 0.0
        val topBar = ContinuityModels.mapViewPointToRemoteNormalized(250f, 50f, 1000f, 1000f, 1600, 900)
        assertEquals(0.25f, topBar.first, 0.01f)
        assertEquals(0.0f, topBar.second, 0.001f)
    }
}
