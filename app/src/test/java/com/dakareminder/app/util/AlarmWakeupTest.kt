package com.dakareminder.app.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlarmWakeupTest {

    @Test
    fun keepAliveTap_opensAlarmWhenForcedReminderRinging() {
        assertTrue(AlarmWakeup.notificationTapOpensAlarm(alarmVisible = true))
    }

    @Test
    fun keepAliveTap_opensHomeWhenForcedReminderNotRinging() {
        assertFalse(AlarmWakeup.notificationTapOpensAlarm(alarmVisible = false))
    }
}
