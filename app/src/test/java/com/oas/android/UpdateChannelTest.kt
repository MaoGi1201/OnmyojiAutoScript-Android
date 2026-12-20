package com.oas.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateChannelTest {
    @Test
    fun defaultManifestPointsToGitHubPrimary() {
        assertTrue(RuntimeUpdater.DEFAULT_MANIFEST_URL.startsWith("https://github.com/"))
        assertEquals(RuntimeUpdater.DEFAULT_MANIFEST_URL, RuntimeUpdater.normalizeManifestUrl(""))
    }

    @Test
    fun legacyGiteeDefaultMigratesToPrimary() {
        val legacy = "https://gitee.com/onikiri/OnmyojiAutoScript-Android/releases/latest/download/update.json"
        assertEquals(RuntimeUpdater.DEFAULT_MANIFEST_URL, RuntimeUpdater.normalizeManifestUrl(legacy))
    }

    @Test
    fun customManifestIsPreserved() {
        val custom = "https://example.com/custom/update.json"
        assertEquals(custom, RuntimeUpdater.normalizeManifestUrl(custom))
    }

    @Test
    fun releaseUrlsAllowPrimaryAndFallbackOnly() {
        assertTrue(
            ApkUpdateManager.isAllowedReleaseUrl(
                "https://github.com/MaoGi1201/OnmyojiAutoScript-Android/releases/download/v1.0.19-jp/OASA.apk"
            )
        )
        assertTrue(
            ApkUpdateManager.isAllowedReleaseUrl(
                "https://gitee.com/onikiri/OnmyojiAutoScript-Android/releases/download/v1.0.19-jp/OASA.apk.part01"
            )
        )
        assertFalse(
            ApkUpdateManager.isAllowedReleaseUrl(
                "https://example.com/MaoGi1201/OnmyojiAutoScript-Android/releases/download/v1/OASA.apk"
            )
        )
    }
}
