package com.dakareminder.app.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ForcedAlarmPolicyTest {

    @Test
    fun overlayFallback_whenStillRingingAndActivityMissing() {
        assertTrue(ForcedAlarmPolicy.shouldShowOverlayFallback(true, false))
    }

    @Test
    fun overlayFallback_skippedWhenActivityAlreadyShown() {
        assertFalse(ForcedAlarmPolicy.shouldShowOverlayFallback(true, true))
    }

    @Test
    fun overlayFallback_skippedAfterAlarmStopped() {
        assertFalse(ForcedAlarmPolicy.shouldShowOverlayFallback(false, false))
        assertFalse(ForcedAlarmPolicy.shouldShowOverlayFallback(false, true))
    }

    @Test
    fun activityDestroy_neverStopsAlarmService() {
        assertFalse(ForcedAlarmPolicy.shouldStopAlarmOnActivityDestroy(isChangingConfigurations = false, alreadyStopped = false))
        assertFalse(ForcedAlarmPolicy.shouldStopAlarmOnActivityDestroy(isChangingConfigurations = true, alreadyStopped = false))
        assertFalse(ForcedAlarmPolicy.shouldStopAlarmOnActivityDestroy(isChangingConfigurations = false, alreadyStopped = true))
    }

    @Test
    fun notificationStopAction_allowedWhenActivityCannotOpen() {
        assertTrue(ForcedAlarmPolicy.allowNotificationStopAction())
    }

    @Test
    fun ringingTimeout_isFiniteAndLimitedToTwoMinutes() {
        org.junit.Assert.assertEquals(120_000L, ForcedAlarmPolicy.MAX_RING_DURATION_MS)
    }

    @Test
    fun activityShownThisSession_detectsResetAndRecordedTime() {
        assertFalse(ForcedAlarmPolicy.activityShownThisSession("无"))
        assertFalse(ForcedAlarmPolicy.activityShownThisSession(""))
        assertFalse(ForcedAlarmPolicy.activityShownThisSession(null))
        assertTrue(ForcedAlarmPolicy.activityShownThisSession("2026-09-03 09:30:00"))
    }
}
