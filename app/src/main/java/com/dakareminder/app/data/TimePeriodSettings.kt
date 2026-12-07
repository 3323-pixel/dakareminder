package com.dakareminder.app.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import android.util.Log

/**
 * 时间段配置管理
 */
class TimePeriodSettings(private val context: Context) {
    private val logTag = "TimePeriodSettings"

    /**
     * 时段配置数据类
     */
    data class PeriodConfig(
        val stableId: String,
        val index: Int,
        val name: String,
        val startHour: Int,
        val startMinute: Int,
        val endHour: Int,
        val endMinute: Int
    ) {
        fun getStartTime(): String = String.format("%02d:%02d", startHour, startMinute)
        fun getEndTime(): String = String.format("%02d:%02d", endHour, endMinute)
        fun getTimeRange(): String = "${getStartTime()}-${getEndTime()}"

        companion object {
            fun generateNewId(): String = java.util.UUID.randomUUID().toString()
        }
    }

    companion object {
        const val MAX_PERIODS = 5
        private val PERIOD_COUNT = intPreferencesKey("period_count")
        private val PERIOD_IDS_MIGRATED = booleanPreferencesKey("period_ids_migrated")
        // 时段0（早上）
        private val PERIOD_0_STABLE_ID = stringPreferencesKey("period_0_stable_id")
        private val PERIOD_0_START_HOUR = intPreferencesKey("period_0_start_hour")
        private val PERIOD_0_START_MINUTE = intPreferencesKey("period_0_start_minute")
        private val PERIOD_0_END_HOUR = intPreferencesKey("period_0_end_hour")
        private val PERIOD_0_END_MINUTE = intPreferencesKey("period_0_end_minute")
        private val PERIOD_0_NAME = stringPreferencesKey("period_0_name")

        // 时段1（下午）
        private val PERIOD_1_STABLE_ID = stringPreferencesKey("period_1_stable_id")
        private val PERIOD_1_START_HOUR = intPreferencesKey("period_1_start_hour")
        private val PERIOD_1_START_MINUTE = intPreferencesKey("period_1_start_minute")
        private val PERIOD_1_END_HOUR = intPreferencesKey("period_1_end_hour")
        private val PERIOD_1_END_MINUTE = intPreferencesKey("period_1_end_minute")
        private val PERIOD_1_NAME = stringPreferencesKey("period_1_name")

        // 时段2（晚上）
        private val PERIOD_2_STABLE_ID = stringPreferencesKey("period_2_stable_id")
        private val PERIOD_2_START_HOUR = intPreferencesKey("period_2_start_hour")
        private val PERIOD_2_START_MINUTE = intPreferencesKey("period_2_start_minute")
        private val PERIOD_2_END_HOUR = intPreferencesKey("period_2_end_hour")
        private val PERIOD_2_END_MINUTE = intPreferencesKey("period_2_end_minute")
        private val PERIOD_2_NAME = stringPreferencesKey("period_2_name")

        // 时段3
        private val PERIOD_3_STABLE_ID = stringPreferencesKey("period_3_stable_id")
        private val PERIOD_3_START_HOUR = intPreferencesKey("period_3_start_hour")
        private val PERIOD_3_START_MINUTE = intPreferencesKey("period_3_start_minute")
        private val PERIOD_3_END_HOUR = intPreferencesKey("period_3_end_hour")
        private val PERIOD_3_END_MINUTE = intPreferencesKey("period_3_end_minute")
        private val PERIOD_3_NAME = stringPreferencesKey("period_3_name")

        // 时段4
        private val PERIOD_4_STABLE_ID = stringPreferencesKey("period_4_stable_id")
        private val PERIOD_4_START_HOUR = intPreferencesKey("period_4_start_hour")
        private val PERIOD_4_START_MINUTE = intPreferencesKey("period_4_start_minute")
        private val PERIOD_4_END_HOUR = intPreferencesKey("period_4_end_hour")
        private val PERIOD_4_END_MINUTE = intPreferencesKey("period_4_end_minute")
        private val PERIOD_4_NAME = stringPreferencesKey("period_4_name")

        // 默认时间段
        val DEFAULT_PERIODS = listOf(
            PeriodConfig(
                stableId = "period_9_30_11_0",
                index = 0,
                name = "早上",
                startHour = 9,
                startMinute = 30,
                endHour = 11,
                endMinute = 0
            ),
            PeriodConfig(
                stableId = "period_14_20_17_0",
                index = 1,
                name = "下午",
                startHour = 14,
                startMinute = 20,
                endHour = 17,
                endMinute = 0
            ),
            PeriodConfig(
                stableId = "period_20_20_23_0",
                index = 2,
                name = "晚上",
                startHour = 20,
                startMinute = 20,
                endHour = 23,
                endMinute = 0
            )
        )

        /**
         * 验证时间段是否有效（静态方法）
         */
        fun validatePeriodStatic(config: PeriodConfig): String? {
            // 检查时间有效性
            if (config.startHour !in 0..23 || config.endHour !in 0..23) {
                return "小时必须在0-23之间"
            }
            if (config.startMinute !in 0..59 || config.endMinute !in 0..59) {
                return "分钟必须在0-59之间"
            }

            // 检查开始时间是否早于结束时间
            val startMinutes = config.startHour * 60 + config.startMinute
            val endMinutes = config.endHour * 60 + config.endMinute
            if (startMinutes >= endMinutes) {
                return "开始时间必须早于结束时间"
            }

            // 检查时段名称
            if (config.name.isBlank()) {
                return "时段名称不能为空"
            }

            return null
        }

        fun validateNoOverlap(config: PeriodConfig, all: List<PeriodConfig>): String? {
            val start = config.startHour * 60 + config.startMinute
            val end = config.endHour * 60 + config.endMinute
            for (p in all) {
                if (p.index == config.index) continue
                val ps = p.startHour * 60 + p.startMinute
                val pe = p.endHour * 60 + p.endMinute
                if (start < pe && end > ps) {
                    return "时间段与 ${p.name}(${p.getTimeRange()}) 冲突"
                }
            }
            return null
        }
    }

    /**
     * 获取所有时段配置
     */
    suspend fun getAllPeriods(): List<PeriodConfig> {
        val prefs = context.dataStore.data.first()
        ensureStableIdsPersisted(prefs)
        val count = prefs[PERIOD_COUNT] ?: DEFAULT_PERIODS.size
        val periods = (0 until count.coerceAtMost(MAX_PERIODS)).mapNotNull { index ->
            getPeriodConfig(index, prefs)
        }.sortedWith(compareBy<PeriodConfig> { it.startHour }.thenBy { it.startMinute })
        TimePeriodCache.update(periods)
        val summary = periods.joinToString { "${it.index}:${it.name} ${it.getTimeRange()}" }
        Log.d(logTag, "getAllPeriods: $summary")
        return periods
    }

    /**
     * 获取所有时段配置 Flow
     */
    fun getAllPeriodsFlow(): Flow<List<PeriodConfig>> {
        return context.dataStore.data.map { prefs ->
            val count = prefs[PERIOD_COUNT] ?: DEFAULT_PERIODS.size
            (0 until count.coerceAtMost(MAX_PERIODS)).mapNotNull { index ->
                getPeriodConfig(index, prefs)
            }.sortedWith(compareBy<PeriodConfig> { it.startHour }.thenBy { it.startMinute })
        }
    }

    /**
     * 保存时段配置
     */
    suspend fun savePeriod(config: PeriodConfig) {
        context.dataStore.edit { prefs ->
            when (config.index) {
                0 -> {
                    prefs[PERIOD_0_STABLE_ID] = config.stableId
                    prefs[PERIOD_0_NAME] = config.name
                    prefs[PERIOD_0_START_HOUR] = config.startHour
                    prefs[PERIOD_0_START_MINUTE] = config.startMinute
                    prefs[PERIOD_0_END_HOUR] = config.endHour
                    prefs[PERIOD_0_END_MINUTE] = config.endMinute
                }
                1 -> {
                    prefs[PERIOD_1_STABLE_ID] = config.stableId
                    prefs[PERIOD_1_NAME] = config.name
                    prefs[PERIOD_1_START_HOUR] = config.startHour
                    prefs[PERIOD_1_START_MINUTE] = config.startMinute
                    prefs[PERIOD_1_END_HOUR] = config.endHour
                    prefs[PERIOD_1_END_MINUTE] = config.endMinute
                }
                2 -> {
                    prefs[PERIOD_2_STABLE_ID] = config.stableId
                    prefs[PERIOD_2_NAME] = config.name
                    prefs[PERIOD_2_START_HOUR] = config.startHour
                    prefs[PERIOD_2_START_MINUTE] = config.startMinute
                    prefs[PERIOD_2_END_HOUR] = config.endHour
                    prefs[PERIOD_2_END_MINUTE] = config.endMinute
                }
                3 -> {
                    prefs[PERIOD_3_STABLE_ID] = config.stableId
                    prefs[PERIOD_3_NAME] = config.name
                    prefs[PERIOD_3_START_HOUR] = config.startHour
                    prefs[PERIOD_3_START_MINUTE] = config.startMinute
                    prefs[PERIOD_3_END_HOUR] = config.endHour
                    prefs[PERIOD_3_END_MINUTE] = config.endMinute
                }
                4 -> {
                    prefs[PERIOD_4_STABLE_ID] = config.stableId
                    prefs[PERIOD_4_NAME] = config.name
                    prefs[PERIOD_4_START_HOUR] = config.startHour
                    prefs[PERIOD_4_START_MINUTE] = config.startMinute
                    prefs[PERIOD_4_END_HOUR] = config.endHour
                    prefs[PERIOD_4_END_MINUTE] = config.endMinute
                }
            }
        }
        Log.d(logTag, "savePeriod: ${config.index}:${config.name} ${config.getTimeRange()}")
        println("[TimePeriodSettings] 保存时段配置: $config")
    }

    /**
     * 重置为默认配置
     */
    suspend fun resetToDefault() {
        replaceAllPeriods(DEFAULT_PERIODS)
        println("[TimePeriodSettings] 重置为默认配置")
    }

    /**
     * 原子替换全部时间段配置（用于一键套用早/中/晚宽时段预设等场景）
     */
    suspend fun replaceAllPeriods(newPeriods: List<PeriodConfig>) {
        val safeList = newPeriods.take(MAX_PERIODS)
            .sortedWith(compareBy<PeriodConfig> { it.startHour }.thenBy { it.startMinute })
            .mapIndexed { idx, p -> p.copy(index = idx) }
        if (safeList.isEmpty()) return
        clearAllPeriodKeys()
        context.dataStore.edit { prefs ->
            prefs[PERIOD_COUNT] = safeList.size
            prefs[PERIOD_IDS_MIGRATED] = true
        }
        safeList.forEach { savePeriod(it) }
        TimePeriodCache.update(safeList)
    }

    suspend fun getPeriodCount(): Int {
        val prefs = context.dataStore.data.first()
        return (prefs[PERIOD_COUNT] ?: DEFAULT_PERIODS.size).coerceAtMost(MAX_PERIODS)
    }

    suspend fun createNewPeriodConfig(): PeriodConfig? {
        val periods = getAllPeriods()
        val slot = findFirstAvailableSlot(periods) ?: return null
        return PeriodConfig(
            stableId = PeriodConfig.generateNewId(),
            index = getPeriodCount(),
            name = "自定义",
            startHour = slot.first / 60,
            startMinute = slot.first % 60,
            endHour = slot.second / 60,
            endMinute = slot.second % 60
        )
    }

    suspend fun increasePeriodCount() {
        context.dataStore.edit { prefs ->
            val current = prefs[PERIOD_COUNT] ?: DEFAULT_PERIODS.size
            prefs[PERIOD_COUNT] = (current + 1).coerceAtMost(MAX_PERIODS)
        }
    }

    suspend fun removePeriodAndReindex(targetIndex: Int) {
        val current = getAllPeriods().filter { it.index != targetIndex }
            .sortedWith(compareBy<PeriodConfig> { it.startHour }.thenBy { it.startMinute })
        context.dataStore.edit { prefs ->
            prefs[PERIOD_COUNT] = current.size
            prefs[PERIOD_IDS_MIGRATED] = true
        }
        clearAllPeriodKeys()
        current.forEachIndexed { newIndex, period ->
            savePeriod(period.copy(index = newIndex))
        }
        TimePeriodCache.update(current.mapIndexed { newIndex, period -> period.copy(index = newIndex) })
    }

    suspend fun clearAllPeriodKeys() {
        context.dataStore.edit { prefs ->
            for (i in 0 until MAX_PERIODS) {
                when (i) {
                    0 -> {
                        prefs.remove(PERIOD_0_STABLE_ID)
                        prefs.remove(PERIOD_0_NAME)
                        prefs.remove(PERIOD_0_START_HOUR)
                        prefs.remove(PERIOD_0_START_MINUTE)
                        prefs.remove(PERIOD_0_END_HOUR)
                        prefs.remove(PERIOD_0_END_MINUTE)
                    }
                    1 -> {
                        prefs.remove(PERIOD_1_STABLE_ID)
                        prefs.remove(PERIOD_1_NAME)
                        prefs.remove(PERIOD_1_START_HOUR)
                        prefs.remove(PERIOD_1_START_MINUTE)
                        prefs.remove(PERIOD_1_END_HOUR)
                        prefs.remove(PERIOD_1_END_MINUTE)
                    }
                    2 -> {
                        prefs.remove(PERIOD_2_STABLE_ID)
                        prefs.remove(PERIOD_2_NAME)
                        prefs.remove(PERIOD_2_START_HOUR)
                        prefs.remove(PERIOD_2_START_MINUTE)
                        prefs.remove(PERIOD_2_END_HOUR)
                        prefs.remove(PERIOD_2_END_MINUTE)
                    }
                    3 -> {
                        prefs.remove(PERIOD_3_STABLE_ID)
                        prefs.remove(PERIOD_3_NAME)
                        prefs.remove(PERIOD_3_START_HOUR)
                        prefs.remove(PERIOD_3_START_MINUTE)
                        prefs.remove(PERIOD_3_END_HOUR)
                        prefs.remove(PERIOD_3_END_MINUTE)
                    }
                    4 -> {
                        prefs.remove(PERIOD_4_STABLE_ID)
                        prefs.remove(PERIOD_4_NAME)
                        prefs.remove(PERIOD_4_START_HOUR)
                        prefs.remove(PERIOD_4_START_MINUTE)
                        prefs.remove(PERIOD_4_END_HOUR)
                        prefs.remove(PERIOD_4_END_MINUTE)
                    }
                }
            }
        }
    }

    private fun getPeriodConfig(index: Int, prefs: androidx.datastore.preferences.core.Preferences): PeriodConfig? {
        return when (index) {
            0 -> PeriodConfig(
                stableId = prefs[PERIOD_0_STABLE_ID] ?: DEFAULT_PERIODS[0].stableId,
                index = 0,
                name = prefs[PERIOD_0_NAME] ?: DEFAULT_PERIODS[0].name,
                startHour = prefs[PERIOD_0_START_HOUR] ?: DEFAULT_PERIODS[0].startHour,
                startMinute = prefs[PERIOD_0_START_MINUTE] ?: DEFAULT_PERIODS[0].startMinute,
                endHour = prefs[PERIOD_0_END_HOUR] ?: DEFAULT_PERIODS[0].endHour,
                endMinute = prefs[PERIOD_0_END_MINUTE] ?: DEFAULT_PERIODS[0].endMinute
            )
            1 -> PeriodConfig(
                stableId = prefs[PERIOD_1_STABLE_ID] ?: DEFAULT_PERIODS[1].stableId,
                index = 1,
                name = prefs[PERIOD_1_NAME] ?: DEFAULT_PERIODS[1].name,
                startHour = prefs[PERIOD_1_START_HOUR] ?: DEFAULT_PERIODS[1].startHour,
                startMinute = prefs[PERIOD_1_START_MINUTE] ?: DEFAULT_PERIODS[1].startMinute,
                endHour = prefs[PERIOD_1_END_HOUR] ?: DEFAULT_PERIODS[1].endHour,
                endMinute = prefs[PERIOD_1_END_MINUTE] ?: DEFAULT_PERIODS[1].endMinute
            )
            2 -> PeriodConfig(
                stableId = prefs[PERIOD_2_STABLE_ID] ?: DEFAULT_PERIODS[2].stableId,
                index = 2,
                name = prefs[PERIOD_2_NAME] ?: DEFAULT_PERIODS[2].name,
                startHour = prefs[PERIOD_2_START_HOUR] ?: DEFAULT_PERIODS[2].startHour,
                startMinute = prefs[PERIOD_2_START_MINUTE] ?: DEFAULT_PERIODS[2].startMinute,
                endHour = prefs[PERIOD_2_END_HOUR] ?: DEFAULT_PERIODS[2].endHour,
                endMinute = prefs[PERIOD_2_END_MINUTE] ?: DEFAULT_PERIODS[2].endMinute
            )
            3 -> PeriodConfig(
                stableId = prefs[PERIOD_3_STABLE_ID] ?: legacyStableId(index, prefs),
                index = 3,
                name = prefs[PERIOD_3_NAME] ?: "自定义",
                startHour = prefs[PERIOD_3_START_HOUR] ?: 0,
                startMinute = prefs[PERIOD_3_START_MINUTE] ?: 0,
                endHour = prefs[PERIOD_3_END_HOUR] ?: 1,
                endMinute = prefs[PERIOD_3_END_MINUTE] ?: 0
            )
            4 -> PeriodConfig(
                stableId = prefs[PERIOD_4_STABLE_ID] ?: legacyStableId(index, prefs),
                index = 4,
                name = prefs[PERIOD_4_NAME] ?: "自定义",
                startHour = prefs[PERIOD_4_START_HOUR] ?: 0,
                startMinute = prefs[PERIOD_4_START_MINUTE] ?: 0,
                endHour = prefs[PERIOD_4_END_HOUR] ?: 1,
                endMinute = prefs[PERIOD_4_END_MINUTE] ?: 0
            )
            else -> null
        }
    }

    suspend fun findPeriodByStableId(stableId: String): PeriodConfig? {
        return getAllPeriods().firstOrNull { it.stableId == stableId }
    }

    private suspend fun ensureStableIdsPersisted(prefs: androidx.datastore.preferences.core.Preferences) {
        if (prefs[PERIOD_IDS_MIGRATED] == true) return
        context.dataStore.edit { edit ->
            if (!edit.contains(PERIOD_0_STABLE_ID)) edit[PERIOD_0_STABLE_ID] = DEFAULT_PERIODS[0].stableId
            if (!edit.contains(PERIOD_1_STABLE_ID)) edit[PERIOD_1_STABLE_ID] = DEFAULT_PERIODS[1].stableId
            if (!edit.contains(PERIOD_2_STABLE_ID)) edit[PERIOD_2_STABLE_ID] = DEFAULT_PERIODS[2].stableId
            if (!edit.contains(PERIOD_3_STABLE_ID) && edit.contains(PERIOD_3_NAME)) edit[PERIOD_3_STABLE_ID] = legacyStableId(3, edit)
            if (!edit.contains(PERIOD_4_STABLE_ID) && edit.contains(PERIOD_4_NAME)) edit[PERIOD_4_STABLE_ID] = legacyStableId(4, edit)
            edit[PERIOD_IDS_MIGRATED] = true
        }
    }

    private fun legacyStableId(
        index: Int,
        prefs: androidx.datastore.preferences.core.Preferences
    ): String {
        val startHour = when (index) {
            0 -> prefs[PERIOD_0_START_HOUR] ?: DEFAULT_PERIODS[0].startHour
            1 -> prefs[PERIOD_1_START_HOUR] ?: DEFAULT_PERIODS[1].startHour
            2 -> prefs[PERIOD_2_START_HOUR] ?: DEFAULT_PERIODS[2].startHour
            3 -> prefs[PERIOD_3_START_HOUR] ?: 0
            4 -> prefs[PERIOD_4_START_HOUR] ?: 0
            else -> 0
        }
        val startMinute = when (index) {
            0 -> prefs[PERIOD_0_START_MINUTE] ?: DEFAULT_PERIODS[0].startMinute
            1 -> prefs[PERIOD_1_START_MINUTE] ?: DEFAULT_PERIODS[1].startMinute
            2 -> prefs[PERIOD_2_START_MINUTE] ?: DEFAULT_PERIODS[2].startMinute
            3 -> prefs[PERIOD_3_START_MINUTE] ?: 0
            4 -> prefs[PERIOD_4_START_MINUTE] ?: 0
            else -> 0
        }
        val endHour = when (index) {
            0 -> prefs[PERIOD_0_END_HOUR] ?: DEFAULT_PERIODS[0].endHour
            1 -> prefs[PERIOD_1_END_HOUR] ?: DEFAULT_PERIODS[1].endHour
            2 -> prefs[PERIOD_2_END_HOUR] ?: DEFAULT_PERIODS[2].endHour
            3 -> prefs[PERIOD_3_END_HOUR] ?: 1
            4 -> prefs[PERIOD_4_END_HOUR] ?: 1
            else -> 1
        }
        val endMinute = when (index) {
            0 -> prefs[PERIOD_0_END_MINUTE] ?: DEFAULT_PERIODS[0].endMinute
            1 -> prefs[PERIOD_1_END_MINUTE] ?: DEFAULT_PERIODS[1].endMinute
            2 -> prefs[PERIOD_2_END_MINUTE] ?: DEFAULT_PERIODS[2].endMinute
            3 -> prefs[PERIOD_3_END_MINUTE] ?: 0
            4 -> prefs[PERIOD_4_END_MINUTE] ?: 0
            else -> 0
        }
        return "period_${index}_${startHour}_${startMinute}_${endHour}_${endMinute}"
    }

    private fun findFirstAvailableSlot(periods: List<PeriodConfig>): Pair<Int, Int>? {
        val existing = periods.sortedWith(compareBy<PeriodConfig> { it.startHour }.thenBy { it.startMinute })
        val total = 24 * 60
        val step = 10
        val duration = 60
        for (start in 0 until (total - duration) step step) {
            val end = start + duration
            val overlap = existing.any { p ->
                val ps = p.startHour * 60 + p.startMinute
                val pe = p.endHour * 60 + p.endMinute
                start < pe && end > ps
            }
            if (!overlap) return Pair(start, end)
        }
        return null
    }
}
