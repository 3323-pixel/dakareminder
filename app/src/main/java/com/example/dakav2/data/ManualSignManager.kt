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
 * 使用 stableId 绑定打卡状态，避免时段重排/删除后状态错位
 */
class ManualSignManager(private val context: Context) {

    private val timePeriodSettings = TimePeriodSettings(context)

    companion object {
        private val Context.manualSignDataStore by preferencesDataStore(name = "manual_sign")
        private val SIGN_COUNT = intPreferencesKey("sign_count")
        private val LAST_RESET_DATE = stringPreferencesKey("last_reset_date")
        private val DATA_VERSION = intPreferencesKey("manual_sign_data_version")
        private const val CURRENT_VERSION = 2 // 版本2使用 stableId
    }

    /**
     * 检查数据版本，如需迁移则执行
     */
    private suspend fun checkAndMigrateData() {
        val prefs = context.manualSignDataStore.data.first()
        val version = prefs[DATA_VERSION] ?: 1
        if (version < CURRENT_VERSION) {
            migrateToStableId()
            context.manualSignDataStore.edit { it[DATA_VERSION] = CURRENT_VERSION }
        }
    }

    /**
     * 从版本1（index-based）迁移到版本2（stableId-based）
     */
    private suspend fun migrateToStableId() {
        println("[ManualSignManager] 开始迁移数据到版本2（stableId）")
        val prefs = context.manualSignDataStore.data.first()
        val periods = timePeriodSettings.getAllPeriods()

        // 为每个旧记录生成基于时间的 stableId 并迁移
        for (i in 0 until TimePeriodSettings.MAX_PERIODS) {
            val oldTimeKey = longPreferencesKey("period_${i}_time")
            val oldCompletedKey = intPreferencesKey("period_${i}_completed")
            val signTime = prefs[oldTimeKey] ?: 0L
            val completed = prefs[oldCompletedKey] == 1

            if (signTime > 0 || completed) {
                // 找到对应的时段（基于旧索引匹配）
                val period = periods.find { it.index == i }
                if (period != null) {
                    // 使用基于时间的 stableId 迁移数据
                    val timeBasedId = period.generateTimeBasedId()
                    context.manualSignDataStore.edit { edit ->
                        edit[periodTimeKey(timeBasedId)] = signTime
                        if (completed) {
                            edit[periodCompletedKey(timeBasedId)] = 1
                        }
                    }
                    println("[ManualSignManager] 迁移时段 $i -> $timeBasedId")
                }
            }
        }
        println("[ManualSignManager] 数据迁移完成")
    }

    private fun periodTimeKey(stableId: String) = longPreferencesKey("period_${stableId}_time")
    private fun periodCompletedKey(stableId: String) = intPreferencesKey("period_${stableId}_completed")

    /**
     * 检查是否需要重置（新的一天）
     */
    suspend fun checkAndResetIfNewDay() {
        // 先检查数据版本并迁移
        checkAndMigrateData()

        val today = LocalDate.now().toString()
        val lastResetDate = context.manualSignDataStore.data.first()[LAST_RESET_DATE]

        if (lastResetDate != today) {
            println("[ManualSignManager] 检测到新的一天，重置打卡记录")
            resetDailyData(today)
        }
    }

    /**
     * 重置每日数据
     * 注意：只清空当前存在时段的打卡状态，保留历史时段状态（直到被清理）
     */
    private suspend fun resetDailyData(today: String) {
        val periods = timePeriodSettings.getAllPeriods()
        context.manualSignDataStore.edit { preferences ->
            preferences[SIGN_COUNT] = 0
            preferences[LAST_RESET_DATE] = today
            // 只清理当前有效时段的状态
            periods.forEach { period ->
                preferences[periodTimeKey(period.stableId)] = 0L
                preferences[periodCompletedKey(period.stableId)] = 0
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
     * 检查某个时段是否已打卡（使用 index，向后兼容）
     */
    suspend fun isPeriodCompleted(periodIndex: Int): Boolean {
        checkAndResetIfNewDay()
        // 先找到对应的 stableId
        val periods = timePeriodSettings.getAllPeriods()
        val period = periods.find { it.index == periodIndex }
        return if (period != null) {
            isPeriodCompletedByStableId(period.stableId)
        } else {
            false
        }
    }

    /**
     * 检查某个时段是否已打卡（使用 stableId）
     */
    suspend fun isPeriodCompletedByStableId(stableId: String): Boolean {
        checkAndResetIfNewDay()
        val key = periodCompletedKey(stableId)
        return context.manualSignDataStore.data.first()[key] == 1
    }

    /**
     * 记录打卡
     */
    suspend fun recordSign(periodIndex: Int): Result<SignRecord> {
        checkAndResetIfNewDay()

        // 找到对应的时段获取 stableId
        val periods = timePeriodSettings.getAllPeriods()
        val period = periods.find { it.index == periodIndex }
            ?: return Result.failure(IllegalStateException("无效的时段"))

        // 检查是否已经打过卡
        if (isPeriodCompletedByStableId(period.stableId)) {
            return Result.failure(IllegalStateException("该时段已经打过卡了"))
        }

        val now = System.currentTimeMillis()
        val currentCount = getTodaySignCount()
        val newCount = currentCount + 1

        context.manualSignDataStore.edit { preferences ->
            preferences[SIGN_COUNT] = newCount

            preferences[periodTimeKey(period.stableId)] = now
            preferences[periodCompletedKey(period.stableId)] = 1
        }

        println("[ManualSignManager] 打卡成功: 时段=${period.name}:${period.stableId}, 总次数=$newCount")
        return Result.success(SignRecord(periodIndex, period.stableId, now, newCount))
    }

    /**
     * 获取某个时段的打卡时间（通过 index，向后兼容）
     */
    suspend fun getPeriodSignTime(periodIndex: Int): Long? {
        checkAndResetIfNewDay()
        val periods = timePeriodSettings.getAllPeriods()
        val period = periods.find { it.index == periodIndex }
        return period?.let { getPeriodSignTimeByStableId(it.stableId) }
    }

    /**
     * 获取某个时段的打卡时间（通过 stableId）
     */
    suspend fun getPeriodSignTimeByStableId(stableId: String): Long? {
        checkAndResetIfNewDay()
        val key = periodTimeKey(stableId)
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
            // 使用 stableId 读取打卡状态
            val completed = prefs[periodCompletedKey(period.stableId)] == 1
            val signTime = prefs[periodTimeKey(period.stableId)]?.takeIf { it > 0 }

            PeriodRecord(
                periodStableId = period.stableId,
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
        val periodStableId: String,
        val timestamp: Long,
        val totalCount: Int
    )

    /**
     * 时段记录
     * @param periodStableId 时段稳定ID，用于状态绑定
     */
    data class PeriodRecord(
        val periodStableId: String,
        val periodIndex: Int,
        val periodName: String,
        val timeRange: String,
        val completed: Boolean,
        val signTime: Long?
    )
}
