package com.dakareminder.app.util

import android.content.Context
import android.content.SharedPreferences

/**
 * 打卡状态缓存管理器
 * 用于缓存每个时间段的打卡状态
 */
object SignCacheManager {

    private const val PREFS_NAME = "sign_cache"
    private const val KEY_LAST_CHECK_DATE = "last_check_date"
    private const val KEY_SIGN_COUNT = "sign_count"
    private const val KEY_LAST_DISMISS_TIME = "last_dismiss_time"
    private const val KEY_LAST_DISMISS_MINUTE = "last_dismiss_minute"
    private const val KEY_LAST_ALARM_TIME = "last_alarm_time"
    private const val KEY_LAST_ALARM_MINUTE = "last_alarm_minute"

    // 时段完成状态的键前缀
    private const val KEY_PERIOD_COMPLETED_PREFIX = "period_"

    @Volatile
    private var prefs: SharedPreferences? = null

    private fun getPrefs(): SharedPreferences {
        return prefs ?: throw IllegalStateException(
            "SignCacheManager 未初始化，请先调用 init(context)"
        )
    }

    /**
     * 初始化
     */
    fun init(context: Context) {
        if (prefs == null) {
            synchronized(this) {
                if (prefs == null) {
                    prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                }
            }
        }
    }

    /**
     * 检查是否是新的一天
     * 如果是新的一天，会清除所有缓存
     * @return true 如果是新的一天
     */
    fun isNewDay(): Boolean {
        val p = getPrefs()
        val formatter = java.text.SimpleDateFormat("yyyy/MM/dd", java.util.Locale.getDefault())
        val today = formatter.format(java.util.Date())
        val lastDate = p.getString(KEY_LAST_CHECK_DATE, "")

        val isNewDay = today != lastDate

        if (isNewDay) {
            println("[SignCacheManager] 检测到新的一天，清除所有缓存")
            clearAllCache()
            p.edit().putString(KEY_LAST_CHECK_DATE, today).apply()
        }

        return isNewDay
    }

    /**
     * 保存打卡次数
     */
    fun saveSignCount(count: Int) {
        getPrefs().edit().putInt(KEY_SIGN_COUNT, count).apply()
        println("[SignCacheManager] 保存打卡次数: $count")
    }

    fun saveLastDismissTime(timeMillis: Long) {
        val minuteKey = timeMillis / 60000L
        getPrefs().edit()
            .putLong(KEY_LAST_DISMISS_TIME, timeMillis)
            .putLong(KEY_LAST_DISMISS_MINUTE, minuteKey)
            .apply()
    }

    fun getLastDismissTime(): Long {
        return getPrefs().getLong(KEY_LAST_DISMISS_TIME, 0L)
    }

    fun getLastDismissMinuteKey(): Long {
        return getPrefs().getLong(KEY_LAST_DISMISS_MINUTE, 0L)
    }

    fun saveLastAlarmTime(timeMillis: Long) {
        val minuteKey = timeMillis / 60000L
        getPrefs().edit()
            .putLong(KEY_LAST_ALARM_TIME, timeMillis)
            .putLong(KEY_LAST_ALARM_MINUTE, minuteKey)
            .apply()
    }

    fun getLastAlarmTime(): Long {
        return getPrefs().getLong(KEY_LAST_ALARM_TIME, 0L)
    }

    fun getLastAlarmMinuteKey(): Long {
        return getPrefs().getLong(KEY_LAST_ALARM_MINUTE, 0L)
    }

    /**
     * 获取缓存的打卡次数
     */
    fun getCachedSignCount(): Int {
        return getPrefs().getInt(KEY_SIGN_COUNT, 0)
    }

    /**
     * 保存时段完成状态
     * @param index 时段索引（0=早上，1=下午，2=晚上）
     */
    fun savePeriodCompleted(index: Int) {
        val key = "${KEY_PERIOD_COMPLETED_PREFIX}$index"
        getPrefs().edit().putBoolean(key, true).apply()
        println("[SignCacheManager] 时段 $index 已标记为完成")
    }

    /**
     * 检查时段是否已完成
     * @param index 时段索引（0=早上，1=下午，2=晚上）
     * @return true 如果该时段已完成
     */
    fun isPeriodCompleted(index: Int): Boolean {
        val key = "${KEY_PERIOD_COMPLETED_PREFIX}$index"
        return getPrefs().getBoolean(key, false)
    }

    /**
     * 清除所有缓存（原子操作）
     */
    private fun clearAllCache() {
        val editor = getPrefs().edit()
            .remove(KEY_SIGN_COUNT)
            .remove(KEY_LAST_DISMISS_TIME)
            .remove(KEY_LAST_DISMISS_MINUTE)
            .remove(KEY_LAST_ALARM_TIME)
            .remove(KEY_LAST_ALARM_MINUTE)
        for (i in 0 until com.dakareminder.app.data.TimePeriodSettings.MAX_PERIODS) {
            editor.remove("${KEY_PERIOD_COMPLETED_PREFIX}$i")
        }
        editor.apply()
        println("[SignCacheManager] 清除所有缓存")
    }

    fun clearForPeriodChange() {
        clearAllCache()
    }

    /**
     * 获取调试信息
     */
    fun getDebugInfo(): String {
        val p = getPrefs()
        val count = getCachedSignCount()
        val periods = (0 until com.dakareminder.app.data.TimePeriodSettings.MAX_PERIODS).map { isPeriodCompleted(it) }
        val lastDate = p.getString(KEY_LAST_CHECK_DATE, "无")

        return """
            缓存打卡次数: $count
            上次检查日期: $lastDate
            时段完成: $periods
        """.trimIndent()
    }
}
