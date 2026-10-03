package com.dakareminder.app.util

import org.junit.Assert.assertEquals
import org.junit.Test

class ReminderCapabilityTest {
    @Test fun batteryRestrictionIsReportedEvenWithAllReminderPermissions() {
        val snapshot = ReminderCapability.Snapshot(true, true, true, true, "A", "", false)
        assertEquals(listOf("电池优化"), ReminderCapability.missingPermissions(snapshot))
    }
    @Test fun setupListsEveryMissingPermissionInOrder() {
        val missing = ReminderCapability.Snapshot(false, false, false, false, "D", "")
        assertEquals(listOf("通知", "精确闹钟", "全屏提醒", "悬浮窗"), ReminderCapability.missingPermissions(missing))
        assertEquals(emptyList<String>(), ReminderCapability.missingPermissions(
            ReminderCapability.Snapshot(true, true, true, true, "A", "")
        ))
    }
    @Test fun disabledNotificationsNeverReportCompletePermissions() {
        for (exact in listOf(false, true)) for (fullScreen in listOf(false, true)) for (overlay in listOf(false, true)) {
            assertEquals("D", ReminderCapability.levelFor(false, exact, fullScreen, overlay))
        }
    }
    @Test fun permissionLevelsReflectAvailableCapabilities() {
        assertEquals("A", ReminderCapability.levelFor(true, true, true, true))
        assertEquals("B", ReminderCapability.levelFor(true, true, true, false))
        assertEquals("C", ReminderCapability.levelFor(true, true, false, true))
        assertEquals("D", ReminderCapability.levelFor(true, false, true, true))
    }
}
