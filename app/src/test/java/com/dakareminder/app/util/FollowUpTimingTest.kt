package com.dakareminder.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FollowUpTimingTest {

    private val fifteenMin = 15

    @Test
    fun slightlyEarlyFollowUp_isNotBlockedByInterval() {
        val lastReminded = 1_000_000L
        val intervalMs = fifteenMin * 60 * 1000L
        val almostDue = lastReminded + intervalMs - 8_000L

        assertFalse(
            FollowUpTiming.isStillInInterval(almostDue, lastReminded, fifteenMin)
        )
    }

    @Test
    fun fiveMinutesAfterRemind_isStillBlocked() {
        val lastReminded = 1_000_000L
        val fiveMinutesLater = lastReminded + 5 * 60 * 1000L

        assertTrue(
            FollowUpTiming.isStillInInterval(fiveMinutesLater, lastReminded, fifteenMin)
        )
    }

    @Test
    fun neverReminded_isNotInInterval() {
        assertFalse(FollowUpTiming.isStillInInterval(1_000_000L, 0L, fifteenMin))
    }

    @Test
    fun nextTrigger_fromNowWhenNoLastRemind() {
        val now = 5_000_000L
        assertEquals(
            now + fifteenMin * 60 * 1000L,
            FollowUpTiming.nextTriggerMillis(now, fifteenMin, 0L)
        )
    }

    @Test
    fun nextTrigger_keepsOriginalSecondInsteadOfFlooring() {
        val lastReminded = 1_000_008_000L
        val now = lastReminded + 1_000L
        assertEquals(
            lastReminded + fifteenMin * 60 * 1000L,
            FollowUpTiming.nextTriggerMillis(now, fifteenMin, lastReminded)
        )
    }

    @Test
    fun nextTrigger_usesNowWhenLastIntervalAlreadyPassed() {
        val lastReminded = 1_000_000L
        val now = lastReminded + fifteenMin * 60 * 1000L + 2_000L
        assertEquals(
            now + fifteenMin * 60 * 1000L,
            FollowUpTiming.nextTriggerMillis(now, fifteenMin, lastReminded)
        )
    }

    @Test
    fun restoreSavedFollowUp_ifStillInFutureAndBeforePeriodEnd() {
        val now = 1_000_000L
        val saved = now + 60_000L
        val periodEnd = now + 10 * 60 * 1000L
        assertEquals(saved, FollowUpTiming.restoreTriggerMillis(now, saved, periodEnd))
    }

    @Test
    fun restoreSavedFollowUp_ignoresPastOrAfterPeriodEnd() {
        val now = 1_000_000L
        val periodEnd = now + 10 * 60 * 1000L
        assertEquals(-1L, FollowUpTiming.restoreTriggerMillis(now, now - 1, periodEnd))
        assertEquals(-1L, FollowUpTiming.restoreTriggerMillis(now, periodEnd + 1, periodEnd))
        assertEquals(-1L, FollowUpTiming.restoreTriggerMillis(now, 0L, periodEnd))
    }

    @Test
    fun missedFollowUp_retriesSoonIfStillInPeriod() {
        val now = 1_000_000L
        val periodEnd = now + 10 * 60 * 1000L
        assertEquals(
            now + 5_000L,
            FollowUpTiming.missedFollowUpRetryMillis(now, now - 1_000L, periodEnd)
        )
        assertEquals(-1L, FollowUpTiming.missedFollowUpRetryMillis(now, 0L, periodEnd))
        assertEquals(-1L, FollowUpTiming.missedFollowUpRetryMillis(now, now + 1_000L, periodEnd))
        assertEquals(-1L, FollowUpTiming.missedFollowUpRetryMillis(now, now - 1_000L, now))
    }
}
