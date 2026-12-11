package com.algospider.airbridge

import com.algospider.airbridge.config.BridgeConfig
import com.algospider.airbridge.config.MacPeerInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BridgeConfigTest {

    @Test
    fun format_bytes_scales_cleanly() {
        assertEquals("512 B", BridgeConfig.formatBytes(512))
        assertEquals("2.0 KB", BridgeConfig.formatBytes(2048))
        assertEquals("1.5 MB", BridgeConfig.formatBytes(1572864))
    }

    @Test
    fun safe_child_path_blocks_traversal() {
        val root = File("/tmp/airbridge_root_test")
        assertTrue(BridgeConfig.isSafeChildPath(root, "AirBridgeDrop/doc.txt"))
        assertFalse(BridgeConfig.isSafeChildPath(root, "../etc/passwd"))
        assertFalse(BridgeConfig.isSafeChildPath(root, "subdir/../../etc/hosts"))
    }

    @Test
    fun peer_configured_predicate() {
        assertFalse(MacPeerInfo().isConfigured)
        assertTrue(MacPeerInfo(host = "192.168.2.1").isConfigured)
    }
}
