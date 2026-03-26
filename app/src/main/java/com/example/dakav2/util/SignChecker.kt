package com.example.dakav2.util

import android.content.Context
import com.example.dakav2.data.TimePeriodSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

object SignChecker {

    private val timeFormatter = DateTimeFormatter.ofPattern("HH:mm")

    // 时间段定义
    data class TimePeriod(
        val stableId: String,
        val name: String,
        val startHour: Int,
        val startMinute: Int,
        val endHour: Int,
        val endMinute: Int,
        val signIndex: Int
    ) {
        fun isActive(currentTime: LocalTime): Boolean {
            val start = LocalTime.of(startHour, startMinute)
            val end = LocalTime.of(endHour, endMinute)
            return !currentTime.isBefore(start) && !currentTime.isAfter(end)
        }
    }

    /**
     * 获取默认时间段
     */
    private fun getDefaultPeriods(): List<TimePeriod> {
        return TimePeriodSettings.DEFAULT_PERIODS.map { config ->
            TimePeriod(
                stableId = config.stableId,
                name = config.name,
                startHour = config.startHour,
                startMinute = config.startMinute,
                endHour = config.endHour,
                endMinute = config.endMinute,
                signIndex = config.index
            )
        }
    }

    /**
     * 从Context获取自定义时间段（如果有）
     */
    private fun getPeriods(context: Context?): List<TimePeriod> {
        return if (context != null) {
            try {
                val settings = TimePeriodSettings(context)
                runBlocking(Dispatchers.IO) {
                    settings.getAllPeriods().map { config ->
                        TimePeriod(
                            stableId = config.stableId,
                            name = config.name,
                            startHour = config.startHour,
                            startMinute = config.startMinute,
                            endHour = config.endHour,
                            endMinute = config.endMinute,
                            signIndex = config.index
                        )
                    }
                }
            } catch (e: Exception) {
                getDefaultPeriods()
            }
        } else {
            getDefaultPeriods()
        }
    }

    /**
     * 获取当前活跃的时间段（不检查完成状态，仅返回当前时间所在的时段）
     */
    fun getCurrentPeriod(currentTime: LocalTime, context: Context? = null): TimePeriod? {
        val periods = getPeriods(context)
        return periods.find { period ->
            period.isActive(currentTime)
        }
    }

    /**
     * 获取打卡状态描述
     */
    fun getSignStatusDescription(signCount: Int): String {
        return when (signCount) {
            0 -> "今日尚未打卡"
            1 -> "今日已打卡 1 次（还需 2 次）"
            2 -> "今日已打卡 2 次（还需 1 次）"
            3 -> "今日打卡已完成！"
            else -> "今日已打卡 $signCount 次"
        }
    }

    /**
     * 获取所有时间段列表（UI显示用）
     */
    fun getAllPeriods(context: Context? = null): List<TimePeriod> {
        return getPeriods(context)
    }
}
