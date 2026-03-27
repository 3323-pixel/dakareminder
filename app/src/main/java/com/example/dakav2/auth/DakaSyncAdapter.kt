package com.example.dakav2.auth

import android.content.AbstractThreadedSyncAdapter
import android.content.ContentProviderClient
import android.content.Context
import android.content.SyncResult
import android.os.Bundle
import com.example.dakav2.api.DakaApi
import com.example.dakav2.data.SettingsRepository
import com.example.dakav2.util.CurlParser
import com.example.dakav2.util.DiagnosticsStore
import com.example.dakav2.util.ReminderCoordinator
import com.example.dakav2.util.SignChecker
import com.example.dakav2.service.NotificationHelper
import com.example.dakav2.service.KeepAliveService
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

val Context.syncDataStore: DataStore<Preferences> by preferencesDataStore(name = "sync_cache")

class DakaSyncAdapter(
    private val context: Context,
    autoInitialize: Boolean
) : AbstractThreadedSyncAdapter(context, autoInitialize) {

    private val serviceScope = CoroutineScope(Dispatchers.IO + Job())

    companion object {
        private val LAST_CHECK_PERIOD_KEY = intPreferencesKey("sync_last_check_period")
        private val LAST_SIGN_COUNT_KEY = intPreferencesKey("sync_last_sign_count")
    }

    override fun onPerformSync(
        account: android.accounts.Account?,
        extras: Bundle?,
        authority: String?,
        provider: ContentProviderClient?,
        syncResult: SyncResult?
    ) {
        println("=== [DakaSyncAdapter] 账号同步开始执行 ===")

        serviceScope.launch {
            try {
                // 确保前台服务正在运行
                ensureKeepAliveServiceRunning()

                // 从本地文件读取 curl 命令
                val curlCommand = CurlParser.readCurl(context)

                if (curlCommand.isNullOrBlank()) {
                    println("[DakaSyncAdapter] 未配置 curl 命令，跳过检查")
                    return@launch
                }

                // 解析 Authorization
                val authorization = CurlParser.parseAuthorization(curlCommand)

                if (authorization.isNullOrEmpty()) {
                    println("[DakaSyncAdapter] curl 命令中未找到 Authorization，跳过检查")
                    return@launch
                }

                DiagnosticsStore.init(context)

                // 读取缓存的打卡次数
                val dataStore = context.syncDataStore
                val lastSignCount = dataStore.data.first()[LAST_SIGN_COUNT_KEY] ?: 0
                val lastCheckPeriod = dataStore.data.first()[LAST_CHECK_PERIOD_KEY] ?: -1

                println("[DakaSyncAdapter] 缓存 - 上次打卡次数: $lastSignCount, 上次检查时段: $lastCheckPeriod")

                // 检查当前是否需要发起请求
                val currentTime = java.time.LocalTime.now()
                val currentPeriod = SignChecker.getCurrentPeriod(currentTime, context)

                if (currentPeriod == null) {
                    println("[DakaSyncAdapter] 当前不在打卡时间段内，跳过检查")
                    DiagnosticsStore.recordWorkerCheck("SyncAdapter：不在时段 -> 跳过")
                    return@launch
                }

                println("[DakaSyncAdapter] 当前在 ${currentPeriod.name} 时段，开始检查打卡状态...")

                // 请求打卡状态
                val api = DakaApi(context)
                val result = api.getSignStatus()

                result.fold(
                    onSuccess = { signStatus ->
                        val signCount = signStatus.data.signCount
                        val currentTimeStr = currentTime.format(
                            java.time.format.DateTimeFormatter.ofPattern("HH:mm")
                        )

                        println("[DakaSyncAdapter] 当前时间: $currentTimeStr, 打卡次数: $signCount")

                        // 检查当前时段是否已完成
                        val isPeriodCompleted = when (currentPeriod.signIndex) {
                            0 -> signStatus.data.index0Submit
                            1 -> signStatus.data.index1Submit
                            2 -> signStatus.data.index2Submit
                            else -> true
                        }

                        println("[DakaSyncAdapter] 时段 ${currentPeriod.name} 是否已完成: $isPeriodCompleted")

                        // 更新缓存
                        dataStore.edit { preferences ->
                            preferences[LAST_SIGN_COUNT_KEY] = signCount
                            preferences[LAST_CHECK_PERIOD_KEY] = currentPeriod.signIndex
                        }
                        println("[DakaSyncAdapter] 更新缓存 - 打卡次数: $signCount, 检查时段: ${currentPeriod.signIndex}")

                        // 判断是否需要提醒：当前在时段内 且 该时段未完成
                        if (!isPeriodCompleted) {
                            val intervalMinutes = SettingsRepository(context).checkIntervalMinutes.first()
                                .coerceAtLeast(com.example.dakav2.util.AppConstants.CHECK_INTERVAL_MINUTES)
                            val decision = ReminderCoordinator.evaluate(
                                context = context,
                                source = "SyncAdapter",
                                periodIndex = currentPeriod.signIndex,
                                intervalMinutes = intervalMinutes
                            )
                            if (!decision.shouldNotify) {
                                DiagnosticsStore.recordWorkerCheck(decision.reason)
                                return@fold
                            }
                            println("[DakaSyncAdapter] 需要提醒！当前时段尚未完成打卡")
                            DiagnosticsStore.recordWorkerCheck("SyncAdapter：未完成 -> 提醒")
                            val notificationHelper = NotificationHelper(context)
                            notificationHelper.showReminder(signCount)
                            ReminderCoordinator.markTriggered(context, currentPeriod.signIndex, "SyncAdapter")
                        } else {
                            println("[DakaSyncAdapter] 当前时段已完成，不需要提醒")
                            DiagnosticsStore.recordWorkerCheck("SyncAdapter：已完成 -> 不提醒")
                        }
                    },
                    onFailure = { e ->
                        println("[DakaSyncAdapter] 请求失败: ${e.message}")
                        DiagnosticsStore.recordWorkerCheck("SyncAdapter：请求失败 -> 跳过")
                    }
                )

                println("[DakaSyncAdapter] 账号同步执行完成")

            } catch (e: Exception) {
                println("[DakaSyncAdapter] 异常: ${e.message}")
                e.printStackTrace()
            }
        }
    }

    private fun ensureKeepAliveServiceRunning() {
        try {
            val serviceIntent = android.content.Intent(context, KeepAliveService::class.java).apply {
                action = KeepAliveService.ACTION_START
            }
            context.startForegroundService(serviceIntent)
        } catch (e: Exception) {
            // 服务可能已在运行，忽略错误
        }
    }
}
