package com.example.dakav2.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 手动打卡记录管理器
 */
class ManualSignManager(private val context: Context) {

    private val timePeriodSettings = TimePeriodSettings(context)

    companion object {
        private val Context.manualSignDataStore by preferencesDataStore(name = "manual_sign")
        private val SIGN_COUNT = intPreferencesKey("sign_count")
        private val LAST_RESET_DATE = stringPreferencesKey("last_reset_date")
    }

    private fun periodTimeKey(index: Int) = longPreferencesKey("period_${index}_time")
    private fun periodCompletedKey(index: Int) = intPreferencesKey("period_${index}_completed")

    /**
     * 检查是否需要重置（新的一天）
     */
    suspend fun checkAndResetIfNewDay() {
        val today = LocalDate.now().toString()
        val lastResetDate = context.manualSignDataStore.data.first()[LAST_RESET_DATE]

        if (lastResetDate != today) {
            println("[ManualSignManager] 检测到新的一天，重置打卡记录")
            resetDailyData(today)
        }
    }

    /**
     * 重置每日数据
     */
    private suspend fun resetDailyData(today: String) {
        context.manualSignDataStore.edit { preferences ->
            preferences[SIGN_COUNT] = 0
            preferences[LAST_RESET_DATE] = today
            for (i in 0 until TimePeriodSettings.MAX_PERIODS) {
                preferences[periodTimeKey(i)] = 0L
                preferences[periodCompletedKey(i)] = 0
            }
        }
    }

    suspend fun resetNow() {
        val today = LocalDate.now().toString()
        resetDailyData(today)
    }

    /**
     * 获取今日打卡次数
     */
    suspend fun getTodaySignCount(): Int {
        checkAndResetIfNewDay()
        return context.manualSignDataStore.data.first()[SIGN_COUNT] ?: 0
    }

    /**
     * 获取今日打卡次数 Flow
     */
    fun getTodaySignCountFlow(): Flow<Int> {
        return context.manualSignDataStore.data.map { preferences ->
            preferences[SIGN_COUNT] ?: 0
        }
    }

    /**
     * 检查某个时段是否已打卡
     */
    suspend fun isPeriodCompleted(periodIndex: Int): Boolean {
        checkAndResetIfNewDay()
        val key = periodCompletedKey(periodIndex)
        return context.manualSignDataStore.data.first()[key] == 1
    }

    /**
     * 记录打卡
     */
    suspend fun recordSign(periodIndex: Int): Result<SignRecord> {
        checkAndResetIfNewDay()

        // 检查是否已经打过卡
        if (isPeriodCompleted(periodIndex)) {
            return Result.failure(IllegalStateException("该时段已经打过卡了"))
        }

        val now = System.currentTimeMillis()
        val currentCount = getTodaySignCount()
        val newCount = currentCount + 1

        context.manualSignDataStore.edit { preferences ->
            preferences[SIGN_COUNT] = newCount

            preferences[periodTimeKey(periodIndex)] = now
            preferences[periodCompletedKey(periodIndex)] = 1
        }

        println("[ManualSignManager] 打卡成功: 时段=$periodIndex, 总次数=$newCount")
        return Result.success(SignRecord(periodIndex, now, newCount))
    }

    /**
     * 获取某个时段的打卡时间
     */
    suspend fun getPeriodSignTime(periodIndex: Int): Long? {
        checkAndResetIfNewDay()
        val key = periodTimeKey(periodIndex)
        val time = context.manualSignDataStore.data.first()[key] ?: 0L
        return if (time > 0) time else null
    }

    /**
     * 获取所有打卡记录（今日）
     */
    suspend fun getTodayRecords(): List<PeriodRecord> {
        checkAndResetIfNewDay()
        val prefs = context.manualSignDataStore.data.first()

        // 读取自定义时间段配置
        val periods = timePeriodSettings.getAllPeriods()

        return periods.map { period ->
            val completed = prefs[periodCompletedKey(period.index)] == 1
            val signTime = prefs[periodTimeKey(period.index)]?.takeIf { it > 0 }

            PeriodRecord(
                periodIndex = period.index,
                periodName = period.name,
                timeRange = period.getTimeRange(),
                completed = completed,
                signTime = signTime
            )
        }
    }

    /**
     * 打卡记录
     */
    data class SignRecord(
        val periodIndex: Int,
        val timestamp: Long,
        val totalCount: Int
    )

    /**
     * 时段记录
     */
    data class PeriodRecord(
        val periodIndex: Int,
        val periodName: String,
        val timeRange: String,
        val completed: Boolean,
        val signTime: Long?
    )
}
