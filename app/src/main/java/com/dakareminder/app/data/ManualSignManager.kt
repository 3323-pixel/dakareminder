package com.dakareminder.app.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.dakareminder.app.util.CheckInRuleConfig
import com.dakareminder.app.util.CheckInRuleEngine
import com.dakareminder.app.util.CheckInRuleMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.LocalDate

/**
 * 手动打卡记录管理器（兼容固定时段、早中晚+间隔、全天按次三种规则，含纯本地近 30 天历史归档）
 */
class ManualSignManager(private val context: Context) {

    private val timePeriodSettings = TimePeriodSettings(context)
    private val settingsRepository = SettingsRepository(context)

    companion object {
        private val Context.manualSignDataStore by preferencesDataStore(name = "manual_sign")
        private val SIGN_COUNT = intPreferencesKey("sign_count")
        private val LAST_RESET_DATE = stringPreferencesKey("last_reset_date")
        private val DATA_VERSION = intPreferencesKey("manual_sign_data_version")
        private val HISTORY_JSON = stringPreferencesKey("sign_history_v1")
        private const val CURRENT_VERSION = 2
        const val MAX_HISTORY_DAYS = 30

        private val json = Json { ignoreUnknownKeys = true }

        @Volatile
        private var cachedDate: String = ""

        @Volatile
        private var cachedSignTimesByStableId: Map<String, Long> = emptyMap()

        fun getCachedSignTimesToday(today: LocalDate = LocalDate.now()): Map<String, Long> {
            return if (cachedDate == today.toString()) cachedSignTimesByStableId else emptyMap()
        }

        private fun updateRuntimeCache(dateStr: String, map: Map<String, Long>) {
            cachedDate = dateStr
            cachedSignTimesByStableId = map
        }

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

    private fun extractSignTimesMap(
        prefs: Preferences,
        baseSlots: List<CheckInRuleEngine.BaseSlotSpec>
    ): Map<String, Long> {
        val map = mutableMapOf<String, Long>()
        for (slot in baseSlots) {
            val completed = prefs[periodCompletedKey(slot.stableId)] == 1
            val ts = prefs[periodTimeKey(slot.stableId)] ?: 0L
            if (completed && ts > 0L) {
                map[slot.stableId] = ts
            }
        }
        return map
    }

    suspend fun refreshRuntimeCache() {
        checkAndResetIfNewDay()
        val ruleConfig = settingsRepository.getCheckInRuleConfigOnce()
        val periods = timePeriodSettings.getAllPeriods()
        val baseSlots = CheckInRuleEngine.getBaseSlots(ruleConfig, periods)
        val prefs = context.manualSignDataStore.data.first()
        updateRuntimeCache(LocalDate.now().toString(), extractSignTimesMap(prefs, baseSlots))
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
     * 重置每日数据（清理固定时段与弹性按次两套槽位）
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
            for (idx in 0 until CheckInRuleConfig.MAX_FLEXIBLE_COUNT) {
                val flexId = "flex_slot_$idx"
                preferences[periodTimeKey(flexId)] = 0L
                preferences[periodCompletedKey(flexId)] = 0
            }
        }
        updateRuntimeCache(today, emptyMap())
    }

    suspend fun resetNow() {
        val today = LocalDate.now().toString()
        resetDailyData(today)
    }

    suspend fun getTodaySignCount(): Int {
        return getTodayRecords().count { it.completed }
    }

    fun getTodaySignCountFlow(): Flow<Int> {
        return context.manualSignDataStore.data.map { preferences ->
            preferences[SIGN_COUNT] ?: 0
        }
    }

    suspend fun isPeriodCompleted(periodIndex: Int): Boolean {
        checkAndResetIfNewDay()
        val ruleConfig = settingsRepository.getCheckInRuleConfigOnce()
        val periods = timePeriodSettings.getAllPeriods()
        val stableId = CheckInRuleEngine.getBaseSlots(ruleConfig, periods)
            .firstOrNull { it.index == periodIndex }
            ?.stableId
            ?: return false
        return context.manualSignDataStore.data.first()[periodCompletedKey(stableId)] == 1
    }

    /**
     * 记录打卡（支持传入实际官方平台打卡时间 customSignTimeMillis）
     */
    suspend fun recordSign(periodIndex: Int, customSignTimeMillis: Long? = null): Result<SignRecord> {
        checkAndResetIfNewDay()
        val ruleConfig = settingsRepository.getCheckInRuleConfigOnce()
        val periods = timePeriodSettings.getAllPeriods()
        val baseSlots = CheckInRuleEngine.getBaseSlots(ruleConfig, periods)
        val targetSpec = baseSlots.firstOrNull { it.index == periodIndex }
            ?: return Result.failure(IllegalStateException("无效的时段"))

        val prefs = context.manualSignDataStore.data.first()
        if (prefs[periodCompletedKey(targetSpec.stableId)] == 1) {
            return Result.failure(IllegalStateException("该时段已经打过卡了"))
        }

        val existingMap = extractSignTimesMap(prefs, baseSlots)
        val nowMillis = System.currentTimeMillis()
        val recordTimestamp = customSignTimeMillis ?: nowMillis

        if (customSignTimeMillis != null || ruleConfig.resolvedMode() != CheckInRuleMode.FIXED) {
            val validationErr = CheckInRuleEngine.validateCustomSignTime(
                targetSlotIndex = periodIndex,
                candidateMillis = recordTimestamp,
                config = ruleConfig,
                configuredPeriods = periods,
                existingSignTimesByStableId = existingMap,
                today = LocalDate.now(),
                nowMillis = nowMillis
            )
            if (validationErr != null) {
                return Result.failure(IllegalStateException(validationErr))
            }
        }

        val updatedMap = existingMap.toMutableMap().apply { put(targetSpec.stableId, recordTimestamp) }
        val newCount = updatedMap.size

        context.manualSignDataStore.edit { edit ->
            edit[SIGN_COUNT] = newCount
            edit[periodTimeKey(targetSpec.stableId)] = recordTimestamp
            edit[periodCompletedKey(targetSpec.stableId)] = 1
        }
        updateRuntimeCache(LocalDate.now().toString(), updatedMap)
        archiveCurrentSnapshot(LocalDate.now().toString())

        println("[ManualSignManager] 打卡成功: 时段=$periodIndex(${targetSpec.name}), 时间=$recordTimestamp, 总次数=$newCount")
        return Result.success(SignRecord(periodIndex, targetSpec.stableId, recordTimestamp, newCount))
    }

    /**
     * 校准今日已完成打卡项的实际打卡时间（重新校验前后 4 小时间隔并联动更新后续闹钟）
     */
    suspend fun updateCompletedSignTime(periodIndex: Int, newSignTimeMillis: Long): Result<SignRecord> {
        checkAndResetIfNewDay()
        val ruleConfig = settingsRepository.getCheckInRuleConfigOnce()
        val periods = timePeriodSettings.getAllPeriods()
        val baseSlots = CheckInRuleEngine.getBaseSlots(ruleConfig, periods)
        val targetSpec = baseSlots.firstOrNull { it.index == periodIndex }
            ?: return Result.failure(IllegalStateException("无效的时段"))

        val prefs = context.manualSignDataStore.data.first()
        if (prefs[periodCompletedKey(targetSpec.stableId)] != 1) {
            return Result.failure(IllegalStateException("该时段尚未打卡，无法校准时间"))
        }

        val existingWithoutSelf = extractSignTimesMap(prefs, baseSlots).toMutableMap().apply {
            remove(targetSpec.stableId)
        }
        val validationErr = CheckInRuleEngine.validateCustomSignTime(
            targetSlotIndex = periodIndex,
            candidateMillis = newSignTimeMillis,
            config = ruleConfig,
            configuredPeriods = periods,
            existingSignTimesByStableId = existingWithoutSelf,
            today = LocalDate.now(),
            nowMillis = System.currentTimeMillis()
        )
        if (validationErr != null) {
            return Result.failure(IllegalStateException(validationErr))
        }

        val updatedMap = existingWithoutSelf.apply { put(targetSpec.stableId, newSignTimeMillis) }
        context.manualSignDataStore.edit { edit ->
            edit[periodTimeKey(targetSpec.stableId)] = newSignTimeMillis
            edit[SIGN_COUNT] = updatedMap.size
        }
        updateRuntimeCache(LocalDate.now().toString(), updatedMap)
        archiveCurrentSnapshot(LocalDate.now().toString())

        return Result.success(SignRecord(periodIndex, targetSpec.stableId, newSignTimeMillis, updatedMap.size))
    }

    suspend fun getPeriodSignTime(periodIndex: Int): Long? {
        checkAndResetIfNewDay()
        val ruleConfig = settingsRepository.getCheckInRuleConfigOnce()
        val periods = timePeriodSettings.getAllPeriods()
        val stableId = CheckInRuleEngine.getBaseSlots(ruleConfig, periods)
            .firstOrNull { it.index == periodIndex }
            ?.stableId
            ?: return null
        val time = context.manualSignDataStore.data.first()[periodTimeKey(stableId)] ?: 0L
        return if (time > 0L) time else null
    }

    /**
     * 获取今日所有槽位及动态间隔解析结果
     */
    suspend fun getTodayRecords(): List<PeriodRecord> {
        checkAndResetIfNewDay()
        val prefs = context.manualSignDataStore.data.first()
        val ruleConfig = settingsRepository.getCheckInRuleConfigOnce()
        val periods = timePeriodSettings.getAllPeriods()
        val baseSlots = CheckInRuleEngine.getBaseSlots(ruleConfig, periods)
        val signMap = extractSignTimesMap(prefs, baseSlots)
        updateRuntimeCache(LocalDate.now().toString(), signMap)

        val resolved = CheckInRuleEngine.resolveTodaySlots(
            config = ruleConfig,
            configuredPeriods = periods,
            completedSignTimesByStableId = signMap
        )

        return resolved.map { slot ->
            PeriodRecord(
                periodStableId = slot.stableId,
                periodIndex = slot.index,
                periodName = slot.name,
                timeRange = slot.effectiveTimeRange(),
                completed = slot.completed,
                signTime = slot.signTimeMillis,
                baseTimeRange = slot.baseTimeRange(),
                earliestAllowedSignMillis = slot.earliestAllowedSignMillis,
                previousSignMillis = slot.previousSignMillis,
                latestDeadlineMillis = slot.latestDeadlineMillis,
                exactStartTriggerMillis = slot.exactStartTriggerMillis,
                fullTargetSurvivalMillis = slot.fullTargetSurvivalMillis,
                survivalDeadlineMillis = slot.survivalDeadlineMillis,
                impossibleToday = slot.impossibleToday,
                missedWindow = slot.missedWindow,
                waitingPreviousName = slot.waitingPreviousSlotName,
                baseStartHour = slot.baseStartHour,
                baseStartMinute = slot.baseStartMinute
            )
        }
    }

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
        val ruleConfig = settingsRepository.getCheckInRuleConfigOnce()
        val periods = timePeriodSettings.getAllPeriods()
        val baseSlots = CheckInRuleEngine.getBaseSlots(ruleConfig, periods)
        if (baseSlots.isEmpty()) return
        val prefs = context.manualSignDataStore.data.first()
        val items = baseSlots.map { slot ->
            val completed = prefs[periodCompletedKey(slot.stableId)] == 1
            val signTime = prefs[periodTimeKey(slot.stableId)]?.takeIf { it > 0L }
            PeriodHistoryItem(
                periodStableId = slot.stableId,
                periodName = slot.name,
                timeRange = slot.baseTimeRange(),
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

    data class SignRecord(
        val periodIndex: Int,
        val periodStableId: String,
        val timestamp: Long,
        val totalCount: Int
    )

    data class PeriodRecord(
        val periodStableId: String,
        val periodIndex: Int,
        val periodName: String,
        val timeRange: String,
        val completed: Boolean,
        val signTime: Long?,
        val baseTimeRange: String = timeRange,
        val earliestAllowedSignMillis: Long? = null,
        val previousSignMillis: Long? = null,
        val latestDeadlineMillis: Long? = null,
        val exactStartTriggerMillis: Long = 0L,
        val fullTargetSurvivalMillis: Long? = null,
        val survivalDeadlineMillis: Long? = null,
        val impossibleToday: Boolean = false,
        val missedWindow: Boolean = false,
        val waitingPreviousName: String? = null,
        val baseStartHour: Int = 0,
        val baseStartMinute: Int = 0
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
