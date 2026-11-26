package com.dakareminder.app.update

import com.dakareminder.app.data.SettingsCache
import com.dakareminder.app.util.AppConstants
import com.dakareminder.app.util.FollowUpTiming
import com.dakareminder.app.util.ReminderCoordinator
import com.dakareminder.app.util.ReminderGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AppUpdateAndIntervalTest {

    private val validSha = "05a218a729e79be1cda09ce07535e4241758c3590fdd07889dc30e2003a4f60c"
    private val manifestUrl = "https://remind.332310086.xyz/downloads/version.json"

    @Test
    fun parseManifest_newerVersion_resolvesRelativeHttpsUrlAndNormalizesSha() {
        val json = """
            {
              "version_name": "1.11",
              "version_code": 12,
              "apk_url": "daka-v1.11-release.apk",
              "sha256": "${validSha.uppercase()}",
              "size_bytes": 28004460,
              "notes": "修复部分细节",
              "mandatory": false
            }
        """.trimIndent()

        val info = AppUpdateManager.parseManifestJson(json, manifestUrl, currentVersionCode = 11L)
        assertNotNull(info)
        assertEquals("1.11", info!!.versionName)
        assertEquals(12L, info.versionCode)
        assertEquals("https://remind.332310086.xyz/downloads/daka-v1.11-release.apk", info.apkUrl)
        assertEquals(validSha, info.sha256)
        assertEquals(28004460L, info.sizeBytes)
        assertEquals("修复部分细节", info.notes)
        assertFalse(info.mandatory)
    }

    @Test
    fun parseManifest_sameOrOlderVersion_returnsNull() {
        val json = """
            {
              "version_name": "1.10",
              "version_code": 11,
              "apk_url": "https://remind.332310086.xyz/downloads/daka-v1.10-release.apk",
              "sha256": "$validSha",
              "size_bytes": 28004460
            }
        """.trimIndent()

        assertNull(AppUpdateManager.parseManifestJson(json, manifestUrl, currentVersionCode = 11L))
        assertNull(AppUpdateManager.parseManifestJson(json, manifestUrl, currentVersionCode = 12L))
    }

    @Test
    fun parseManifest_rejectsHttpApkUrl() {
        val json = """
            {
              "version_name": "1.11",
              "version_code": 12,
              "apk_url": "http://remind.332310086.xyz/downloads/daka-v1.11-release.apk",
              "sha256": "$validSha",
              "size_bytes": 28004460
            }
        """.trimIndent()

        try {
            AppUpdateManager.parseManifestJson(json, manifestUrl, currentVersionCode = 11L)
            fail("Expected AppUpdateException for HTTP URL")
        } catch (e: AppUpdateException) {
            assertTrue(e.message!!.contains("HTTPS"))
        }
    }

    @Test
    fun parseManifest_rejectsInvalidSha256() {
        val json = """
            {
              "version_name": "1.11",
              "version_code": 12,
              "apk_url": "https://remind.332310086.xyz/downloads/daka-v1.11-release.apk",
              "sha256": "not-a-valid-sha",
              "size_bytes": 28004460
            }
        """.trimIndent()

        try {
            AppUpdateManager.parseManifestJson(json, manifestUrl, currentVersionCode = 11L)
            fail("Expected AppUpdateException for invalid SHA-256")
        } catch (_: AppUpdateException) {
            // expected
        }
    }

    @Test
    fun oneMinuteInterval_allowsFollowUpAndScalesLocksCorrectly() {
        assertEquals(1, AppConstants.MIN_CHECK_INTERVAL_MINUTES)
        assertEquals(15, AppConstants.DEFAULT_CHECK_INTERVAL_MINUTES)

        // SettingsCache should preserve 1-minute interval and clamp <= 0 to 1
        SettingsCache.updateCheckIntervalMinutes(1)
        assertEquals(1, SettingsCache.getCheckIntervalMinutes())
        SettingsCache.updateCheckIntervalMinutes(0)
        assertEquals(1, SettingsCache.getCheckIntervalMinutes())
        SettingsCache.updateCheckIntervalMinutes(15)
        assertEquals(15, SettingsCache.getCheckIntervalMinutes())

        // FollowUpTiming at 1 minute: blocks at 30s, allows early alarm at 50s
        val last = 1_000_000L
        assertTrue(FollowUpTiming.isStillInInterval(last + 30_000L, last, 1))
        assertFalse(FollowUpTiming.isStillInInterval(last + 50_000L, last, 1))

        // Dynamic dismiss lock & gate window never starve a 1-minute alarm
        assertEquals(45_000L, ReminderCoordinator.computeDismissLockMillis(1))
        assertEquals(105_000L, ReminderCoordinator.computeDismissLockMillis(2))
        assertEquals(120_000L, ReminderCoordinator.computeDismissLockMillis(15))
        assertEquals(45_000L, ReminderGate.computeGateWindowMs(1))
        assertEquals(60_000L, ReminderGate.computeGateWindowMs(15))
    }

    @Test
    fun captchaGenerator_sumNeverExceedsTen() {
        assertEquals(45, com.dakareminder.app.ui.screen.CAPTCHA_PAIRS_SUM_AT_MOST_TEN.size)
        val rng = kotlin.random.Random(20261126)
        repeat(500) {
            val (a, b) = com.dakareminder.app.ui.screen.generateCaptchaPair(rng)
            assertTrue("a=$a should be in 1..9", a in 1..9)
            assertTrue("b=$b should be in 1..9", b in 1..9)
            assertTrue("sum=${a + b} must not exceed 10", a + b <= 10)
        }
    }
}
