package com.dakareminder.app.util

import com.dakareminder.app.data.ManualSignManager
import java.time.LocalTime

object TimePeriodUtils {

    fun isInTimeRange(currentTime: LocalTime, timeRange: String): Boolean {
        val parts = timeRange.split("-")
        if (parts.size != 2) return false
        val startParts = parts[0].trim().split(":")
        val endParts = parts[1].trim().split(":")
        if (startParts.size != 2 || endParts.size != 2) return false

        val start = LocalTime.of(startParts[0].toInt(), startParts[1].toInt())
        val end = LocalTime.of(endParts[0].toInt(), endParts[1].toInt())
        return !currentTime.isBefore(start) && !currentTime.isAfter(end)
    }

    fun findActivePeriodIndex(
        currentTime: LocalTime,
        records: List<ManualSignManager.PeriodRecord>
    ): Int? {
        for (record in records) {
            if (isInTimeRange(currentTime, record.timeRange)) {
                return record.periodIndex
            }
        }
        return null
    }
}
