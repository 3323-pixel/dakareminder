package com.example.dakav2.data

import android.content.Context
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import com.example.dakav2.util.AppConstants

/**
 * 设置缓存，用于在精确闹钟调度等不能使用协程的地方同步读取配置
 */
object SettingsCache {
    private var isGuardianEnabled = false
    private var checkIntervalMinutes = AppConstants.CHECK_INTERVAL_MINUTES
    private var isInitialized = false

    fun init(context: Context) {
        if (isInitialized) return
        try {
            runBlocking {
                val repository = SettingsRepository(context)
                isGuardianEnabled = repository.guardianEnabled.first()
                checkIntervalMinutes = repository.checkIntervalMinutes.first()
            }
            isInitialized = true
        } catch (e: Exception) {
            println("[SettingsCache] 初始化失败: ${e.message}")
        }
    }

    fun isGuardianEnabled(): Boolean = isGuardianEnabled
    
    fun getCheckIntervalMinutes(): Int = checkIntervalMinutes
}
