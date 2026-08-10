package com.dakareminder.app.data

import android.content.Context

object TimePeriodCache {
    @Volatile
    private var periods: List<TimePeriodSettings.PeriodConfig> = TimePeriodSettings.DEFAULT_PERIODS

    fun update(periods: List<TimePeriodSettings.PeriodConfig>) {
        this.periods = periods.sortedWith(compareBy<TimePeriodSettings.PeriodConfig> { it.startHour }.thenBy { it.startMinute })
    }

    fun getPeriods(): List<TimePeriodSettings.PeriodConfig> = periods

    suspend fun refresh(context: Context) {
        update(TimePeriodSettings(context).getAllPeriods())
    }
}
