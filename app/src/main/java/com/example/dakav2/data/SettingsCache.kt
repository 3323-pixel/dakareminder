package com.example.dakav2.data

import android.content.Context
import android.content.SharedPreferences
import com.example.dakav2.util.AppConstants

/**
 * 设置缓存 - 同步读取配置，避免在 BroadcastReceiver 中使用 runBlocking
 *
 * 注意：写入仍通过 SettingsRepository 进行，此缓存通过监听更新保持同步
 */
object SettingsCache {
    private const val PREFS_NAME = "settings_cache"
    private const val KEY_GUARDIAN_ENABLED = "guardian_enabled"
    private const val KEY_GUARDIAN_SEND_KEY = "guardian_send_key"
    private const val KEY_GUARDIAN_NAME = "guardian_name"
    private const val KEY_CHECK_INTERVAL_MINUTES = "check_interval_minutes"

    @Volatile
    private var prefs: SharedPreferences? = null

    fun init(context: Context) {
        if (prefs == null) {
            synchronized(this) {
                if (prefs == null) {
                    prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                }
            }
        }
    }

    private fun getPrefs(): SharedPreferences {
        return prefs ?: throw IllegalStateException("SettingsCache 未初始化")
    }

    // ===== 同步读取方法 =====

    fun isGuardianEnabled(): Boolean {
        return getPrefs().getBoolean(KEY_GUARDIAN_ENABLED, false)
    }

    fun getGuardianSendKey(): String {
        return getPrefs().getString(KEY_GUARDIAN_SEND_KEY, "") ?: ""
    }

    fun getGuardianName(): String {
        return getPrefs().getString(KEY_GUARDIAN_NAME, "") ?: ""
    }

    fun getCheckIntervalMinutes(): Int {
        val minutes = getPrefs().getInt(KEY_CHECK_INTERVAL_MINUTES, AppConstants.CHECK_INTERVAL_MINUTES)
        return if (minutes < AppConstants.CHECK_INTERVAL_MINUTES) AppConstants.CHECK_INTERVAL_MINUTES else minutes
    }

    // ===== 写入方法（由 SettingsRepository 调用保持同步） =====

    fun setGuardianEnabled(enabled: Boolean) {
        getPrefs().edit().putBoolean(KEY_GUARDIAN_ENABLED, enabled).apply()
    }

    fun setGuardianSendKey(key: String) {
        getPrefs().edit().putString(KEY_GUARDIAN_SEND_KEY, key).apply()
    }

    fun setGuardianName(name: String) {
        getPrefs().edit().putString(KEY_GUARDIAN_NAME, name).apply()
    }

    fun setCheckIntervalMinutes(minutes: Int) {
        getPrefs().edit().putInt(KEY_CHECK_INTERVAL_MINUTES, minutes).apply()
    }

    // ===== 初始化时从 DataStore 同步 =====

    fun syncFromDataStore(settingsRepository: SettingsRepository) {
        // 此方法的调用需要放在协程中
        // 由 Application 或 MainActivity 在启动时调用
    }
}
