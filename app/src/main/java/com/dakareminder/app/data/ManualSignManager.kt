package com.dakareminder.app.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.LocalDate

/**
 * 手动打卡记录管理器（含纯本地近 30 天历史归档）
 */
class ManualSignManager(private val context: Context) {

    private val timePeriodSettings = TimePeriodSettings(context)

    companion object {
        private val Context.manualSignDataStore by preferencesDataStore(name = "manual_sign")
        private val SIGN_COUNT = intPreferencesKey("sign_count")
        private val LAST_RESET_DATE = stringPreferencesKey("last_reset_date")
        private val DATA_VERSION = intPreferencesKey("manual_sign_data_version")
        private val HISTORY_JSON = stringPreferencesKey("sign_history_v1")
        private const val CURRENT_VERSION = 2
        const val MAX_HISTORY_DAYS = 30

        private val json = Json { ignoreUnknownKeys = true }

        fun upsertHistoryEntry(
            existing: List<DailyHistoryEntry>,
            entry: DailyHistoryEntry,
            maxDays: Int = MAX_HISTORY_DAYS
        ): List<DailyHistoryEntry> {
            return (existing.filterNot { it.date == entry.date } + entry)
                .sortedByDescending { it.date }
                .take(maxDays.coerceAtLeast(1))
        }
    }

    private fun periodTimeKey(stableId: String) = longPreferencesKey("period_${stableId}_time")
    private fun periodCompletedKey(stableId: String) = intPreferencesKey("period_${stableId}_completed")

    private suspend fun migrateIfNeeded() {
        val prefs = context.manualSignDataStore.data.first()
        if ((prefs[DATA_VERSION] ?: 1) >= CURRENT_VERSION) return

        val periods = timePeriodSettings.getAllPeriods().associateBy { it.index }
        context.manualSignDataStore.edit { edit ->
            for (index in 0 until TimePeriodSettings.MAX_PERIODS) {
                val legacyTimeKey = longPreferencesKey("period_${index}_time")
                val legacyCompletedKey = intPreferencesKey("period_${index}_completed")
                val signTime = prefs[legacyTimeKey] ?: 0L
                val completed = prefs[legacyCompletedKey] == 1
                val stableId = periods[index]?.stableId ?: continue

                if (signTime > 0L) {
                    edit[periodTimeKey(stableId)] = signTime
                }
                if (completed) {
                    edit[periodCompletedKey(stableId)] = 1
                }
            }
            edit[DATA_VERSION] = CURRENT_VERSION
        }
    }

    /**
     * 检查是否需要重置（新的一天）
     */
    suspend fun checkAndResetIfNewDay() {
        migrateIfNeeded()
        val today = LocalDate.now().toString()
        val lastResetDate = context.manualSignDataStore.data.first()[LAST_RESET_DATE]

        if (lastResetDate != today) {
            if (!lastResetDate.isNullOrBlank()) {
                archiveCurrentSnapshot(lastResetDate)
            }
            println("[ManualSignManager] 检测到新的一天，重置打卡记录")
            resetDailyData(today)
        }
    }

    /**
     * 重置每日数据
     */
    private suspend fun resetDailyData(today: String) {
        val periods = timePeriodSettings.getAllPeriods()
        context.manualSignDataStore.edit { preferences ->
            preferences[SIGN_COUNT] = 0
            preferences[LAST_RESET_DATE] = today
            for (i in 0 until TimePeriodSettings.MAX_PERIODS) {
                preferences.remove(longPreferencesKey("period_${i}_time"))
                preferences.remove(intPreferencesKey("period_${i}_completed"))
            }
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
     * 检查某个时段是否已打卡
     */
    suspend fun isPeriodCompleted(periodIndex: Int): Boolean {
        checkAndResetIfNewDay()
        val stableId = timePeriodSettings.getAllPeriods()
            .firstOrNull { it.index == periodIndex }
            ?.stableId
            ?: return false
        return context.manualSignDataStore.data.first()[periodCompletedKey(stableId)] == 1
    }

    /**
     * 记录打卡
     */
    suspend fun recordSign(periodIndex: Int): Result<SignRecord> {
        checkAndResetIfNewDay()

        val stableId = timePeriodSettings.getAllPeriods()
            .firstOrNull { it.index == periodIndex }
            ?.stableId
            ?: return Result.failure(IllegalStateException("无效的时段"))

        // 检查是否已经打过卡
        if (isPeriodCompleted(periodIndex)) {
            return Result.failure(IllegalStateException("该时段已经打过卡了"))
        }

        val now = System.currentTimeMillis()
        val currentCount = getTodaySignCount()
        val newCount = currentCount + 1

        context.manualSignDataStore.edit { preferences ->
            preferences[SIGN_COUNT] = newCount

            preferences[periodTimeKey(stableId)] = now
            preferences[periodCompletedKey(stableId)] = 1
        }
        archiveCurrentSnapshot(LocalDate.now().toString())

        println("[ManualSignManager] 打卡成功: 时段=$periodIndex, 总次数=$newCount")
        return Result.success(SignRecord(periodIndex, stableId, now, newCount))
    }

    /**
     * 获取某个时段的打卡时间
     */
    suspend fun getPeriodSignTime(periodIndex: Int): Long? {
        checkAndResetIfNewDay()
        val stableId = timePeriodSettings.getAllPeriods()
            .firstOrNull { it.index == periodIndex }
            ?.stableId
            ?: return null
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
     * 获取近 30 天纯本地打卡历史记录（含今日实时状态，按日期倒序）
     */
    suspend fun getHistoryEntries(limit: Int = MAX_HISTORY_DAYS): List<DailyHistoryEntry> {
        checkAndResetIfNewDay()
        val todayStr = LocalDate.now().toString()
        val todayItems = getTodayRecords().map {
            PeriodHistoryItem(
                periodStableId = it.periodStableId,
                periodName = it.periodName,
                timeRange = it.timeRange,
                completed = it.completed,
                signTime = it.signTime
            )
        }
        val stored = loadStoredHistory()
        return upsertHistoryEntry(stored, DailyHistoryEntry(todayStr, todayItems), limit)
    }

    private suspend fun archiveCurrentSnapshot(dateStr: String) {
        val periods = timePeriodSettings.getAllPeriods()
        if (periods.isEmpty()) return
        val prefs = context.manualSignDataStore.data.first()
        val items = periods.map { period ->
            val completed = prefs[periodCompletedKey(period.stableId)] == 1
            val signTime = prefs[periodTimeKey(period.stableId)]?.takeIf { it > 0 }
            PeriodHistoryItem(
                periodStableId = period.stableId,
                periodName = period.name,
                timeRange = period.getTimeRange(),
                completed = completed,
                signTime = signTime
            )
        }
        val updated = upsertHistoryEntry(loadStoredHistory(), DailyHistoryEntry(dateStr, items), MAX_HISTORY_DAYS)
        val encoded = runCatching { json.encodeToString(updated) }.getOrNull() ?: return
        context.manualSignDataStore.edit { it[HISTORY_JSON] = encoded }
    }

    private suspend fun loadStoredHistory(): List<DailyHistoryEntry> {
        val raw = context.manualSignDataStore.data.first()[HISTORY_JSON].orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching { json.decodeFromString<List<DailyHistoryEntry>>(raw) }.getOrDefault(emptyList())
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
     */
    data class PeriodRecord(
        val periodStableId: String,
        val periodIndex: Int,
        val periodName: String,
        val timeRange: String,
        val completed: Boolean,
        val signTime: Long?
    )

    @Serializable
    data class PeriodHistoryItem(
        val periodStableId: String,
        val periodName: String,
        val timeRange: String,
        val completed: Boolean,
        val signTime: Long? = null
    )

    @Serializable
    data class DailyHistoryEntry(
        val date: String,
        val items: List<PeriodHistoryItem>
    ) {
        val completedCount: Int get() = items.count { it.completed }
        val totalCount: Int get() = items.size
        val isAllCompleted: Boolean get() = totalCount > 0 && completedCount == totalCount
    }
}
