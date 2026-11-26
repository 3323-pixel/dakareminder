package com.dakareminder.app.util

import com.dakareminder.app.data.ManualSignManager
import com.dakareminder.app.data.SettingsRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SignPlatformAndHistoryTest {

    @Test
    fun `universal sign platform modes normalize and validate`() {
        assertTrue(SettingsRepository.isManualOnly(SettingsRepository.SIGN_MODE_MANUAL_ONLY))
        assertTrue(SettingsRepository.isManualOnly(""))
        assertFalse(SettingsRepository.isManualOnly("com.tencent.mm"))

        assertNull(SettingsRepository.buildWebTarget(""))
        assertNull(SettingsRepository.buildWebTarget("not a valid url"))
        val web = SettingsRepository.buildWebTarget("example.gov.cn/checkin")
        assertNotNull(web)
        assertTrue(SettingsRepository.isWebUrl(web!!))
        assertEquals("https://example.gov.cn/checkin", SettingsRepository.extractWebUrl(web))
    }

    @Test
    fun `history upsert deduplicates sorts descending and caps at 30 days`() {
        val initial = (1..32).map { day ->
            val date = String.format("2026-10-%02d", day.coerceAtMost(31))
            ManualSignManager.DailyHistoryEntry(
                date = if (day == 32) "2026-11-01" else date,
                items = listOf(
                    ManualSignManager.PeriodHistoryItem("p0", "早上", "09:30-11:00", true, 1000L)
                )
            )
        }
        var acc = emptyList<ManualSignManager.DailyHistoryEntry>()
        initial.forEach { acc = ManualSignManager.upsertHistoryEntry(acc, it, maxDays = 30) }

        assertEquals(30, acc.size)
        assertEquals("2026-11-01", acc.first().date)

        // 覆盖同一天记录不会重复新增条目
        val updated = ManualSignManager.DailyHistoryEntry(
            date = "2026-11-01",
            items = listOf(
                ManualSignManager.PeriodHistoryItem("p0", "早上", "09:30-11:00", true, 2000L),
                ManualSignManager.PeriodHistoryItem("p1", "下午", "14:20-17:00", false, null)
            )
        )
        val merged = ManualSignManager.upsertHistoryEntry(acc, updated, maxDays = 30)
        assertEquals(30, merged.size)
        assertEquals(1, merged.first().completedCount)
        assertEquals(2, merged.first().totalCount)
        assertFalse(merged.first().isAllCompleted)
    }
}
