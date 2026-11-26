package com.dakareminder.app.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dakareminder.app.data.ManualSignManager
import com.dakareminder.app.data.SettingsCache
import com.dakareminder.app.data.SettingsRepository
import com.dakareminder.app.data.TimePeriodSettings
import com.dakareminder.app.data.TemporaryReminderStore
import com.dakareminder.app.data.TemporaryReminder
import com.dakareminder.app.util.ExactAlarmScheduler
import com.dakareminder.app.util.AppConstants
import com.dakareminder.app.util.SignCacheManager
import com.dakareminder.app.util.ReminderStateRepository
import com.dakareminder.app.util.SignChecker
import com.dakareminder.app.service.DakaJobService
import com.dakareminder.app.service.DakaWorkerScheduler
import com.dakareminder.app.update.AppUpdateManager
import com.dakareminder.app.update.UpdateUiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalTime

data class DakaUiState(
    val isLoading: Boolean = false,
    val saveResult: Result<Unit>? = null,
    val errorMessage: String? = null,
    val manualSignRecords: List<ManualSignManager.PeriodRecord> = emptyList(),
    val signHistory: List<ManualSignManager.DailyHistoryEntry> = emptyList(),
    val showCaptcha: Boolean = false,
    val captchaPeriodIndex: Int = -1,
    val isSubmittingSign: Boolean = false,
    val showPreSignConfirm: Boolean = false,
    val preSignPeriodIndex: Int = -1,
    val timePeriods: List<TimePeriodSettings.PeriodConfig> = emptyList(),
    val editingPeriod: TimePeriodSettings.PeriodConfig? = null,
    val checkIntervalMinutes: Int = AppConstants.CHECK_INTERVAL_MINUTES,
    val tempReminders: List<TemporaryReminder> = emptyList(),
    val signAppTarget: String = SettingsRepository.DEFAULT_SIGN_APP_PACKAGE,
    val guardianEnabled: Boolean = false,
    val guardianSendKey: String = "",
    val guardianName: String = "",
    val lastGuardianPushSummary: String = "",
    val isTestingGuardian: Boolean = false,
    val alarmSoundUri: String = "",
    val alarmSoundName: String = ""
)

class DakaViewModel(application: Application) : AndroidViewModel(application) {

    private val context = application
    private val settingsRepository = SettingsRepository(context)
    private val manualSignManager = ManualSignManager(context)
    private val timePeriodSettings = TimePeriodSettings(context)
    private val tempReminderStore = TemporaryReminderStore(context)
    private val appUpdateManager = AppUpdateManager(context)

    private val _uiState = MutableStateFlow(DakaUiState())
    val uiState: StateFlow<DakaUiState> = _uiState.asStateFlow()
    val updateState: StateFlow<UpdateUiState> = appUpdateManager.state

    private var startupUpdateChecked = false

    init {
        println("=== [DakaViewModel] ViewModel 初始化 ===")
        // 初始化缓存管理器
        SignCacheManager.init(context)
        // 检查是否是新的一天
        SignCacheManager.isNewDay()
        loadSettings()
        loadSignAppTarget()
        loadCheckInterval()
        loadTimePeriods()
        loadTempReminders()
        loadGuardianSettings()
        loadAlarmSoundSettings()
    }

    private fun loadSignAppTarget() {
        viewModelScope.launch {
            settingsRepository.signAppPackage.collect { target ->
                _uiState.update { it.copy(signAppTarget = target) }
            }
        }
    }

    fun refreshOnResume() {
        loadManualSignRecords()
        loadTimePeriods()
    }

    private fun loadTempReminders() {
        viewModelScope.launch {
            tempReminderStore.observeReminders().collect { list ->
                _uiState.update { it.copy(tempReminders = list.sortedBy { r -> r.dateTime }) }
            }
        }
    }


    private fun loadSettings() {
        // 始终使用手动模式
        loadManualSignRecords()
    }

    private fun loadCheckInterval() {
        viewModelScope.launch {
            settingsRepository.checkIntervalMinutes.collect { minutes ->
                val safeMinutes = minutes.coerceAtLeast(AppConstants.MIN_CHECK_INTERVAL_MINUTES)
                SettingsCache.updateCheckIntervalMinutes(safeMinutes)
                _uiState.update { it.copy(checkIntervalMinutes = safeMinutes) }
                DakaJobService.scheduleJob(context, safeMinutes)
            }
        }
    }

    fun saveCheckIntervalMinutes(minutes: Int) {
        viewModelScope.launch {
            val safeMinutes = minutes.coerceAtLeast(AppConstants.MIN_CHECK_INTERVAL_MINUTES)
            settingsRepository.saveCheckIntervalMinutes(safeMinutes)
            DakaJobService.scheduleJob(context, safeMinutes)
            DakaWorkerScheduler.schedulePeriodicWork(context, safeMinutes)
            ExactAlarmScheduler.rescheduleCurrentPeriodFollowUpForIntervalChange(context)
        }
    }

    fun checkUpdateOnStartupOnce() {
        if (startupUpdateChecked) return
        startupUpdateChecked = true
        viewModelScope.launch {
            appUpdateManager.checkForUpdate(silent = true)
        }
    }

    fun checkForUpdateManual() {
        viewModelScope.launch {
            appUpdateManager.checkForUpdate(silent = false)
        }
    }

    fun downloadAvailableUpdate() {
        val update = updateState.value.availableUpdate ?: return
        viewModelScope.launch {
            appUpdateManager.downloadUpdate(update)
        }
    }

    fun canInstallPackages(): Boolean = appUpdateManager.canInstallPackages()

    fun openInstallPermissionSettings() {
        appUpdateManager.openInstallPermissionSettings()
    }

    fun installAvailableUpdate(): AppUpdateManager.InstallLaunchResult {
        val update = updateState.value.availableUpdate
            ?: return AppUpdateManager.InstallLaunchResult.Failed("当前没有待安装的更新包")
        return appUpdateManager.installDownloadedUpdate(update)
    }

    fun dismissStartupUpdatePrompt() {
        appUpdateManager.markStartupPromptDismissed()
    }

    private fun loadGuardianSettings() {
        viewModelScope.launch {
            settingsRepository.guardianEnabled.collect { enabled ->
                SettingsCache.updateGuardianEnabled(enabled)
                _uiState.update { it.copy(guardianEnabled = enabled) }
            }
        }
        viewModelScope.launch {
            settingsRepository.guardianSendKey.collect { key ->
                _uiState.update { it.copy(guardianSendKey = key) }
            }
        }
        viewModelScope.launch {
            settingsRepository.guardianName.collect { name ->
                _uiState.update { it.copy(guardianName = name) }
            }
        }
        viewModelScope.launch {
            settingsRepository.lastGuardianPushSummary.collect { summary ->
                _uiState.update { it.copy(lastGuardianPushSummary = summary) }
            }
        }
    }

    private fun loadAlarmSoundSettings() {
        viewModelScope.launch {
            settingsRepository.alarmSoundUri.collect { uri ->
                _uiState.update { it.copy(alarmSoundUri = uri) }
            }
        }
        viewModelScope.launch {
            settingsRepository.alarmSoundName.collect { name ->
                _uiState.update { it.copy(alarmSoundName = name) }
            }
        }
    }

    fun setGuardianEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setGuardianEnabled(enabled)
            if (enabled) {
                ExactAlarmScheduler.rescheduleAlarms(context)
            }
        }
    }

    fun saveGuardianSendKey(key: String) {
        viewModelScope.launch {
            settingsRepository.saveGuardianSendKey(key.trim())
        }
    }

    fun saveGuardianName(name: String) {
        viewModelScope.launch {
            settingsRepository.saveGuardianName(name.trim())
        }
    }

    fun saveAlarmSound(uri: String, name: String) {
        viewModelScope.launch {
            settingsRepository.saveAlarmSound(uri, name.ifBlank { "自定义铃声" })
            _uiState.update { it.copy(errorMessage = "提醒铃声已设置为：${name.ifBlank { "自定义铃声" }}") }
        }
    }

    fun clearAlarmSound() {
        viewModelScope.launch {
            settingsRepository.clearAlarmSound()
            _uiState.update { it.copy(errorMessage = "已恢复默认提醒铃声") }
        }
    }

    /**
     * Bug #2 fix: accept sendKey and name directly from UI input fields
     * so we don't read stale values from _uiState before DataStore save completes.
     */
    fun testGuardianNotification(sendKey: String, name: String) {
        if (_uiState.value.isTestingGuardian) return
        viewModelScope.launch {
            val trimmedKey = sendKey.trim()
            val displayName = name.trim().ifBlank { "用户" }
            if (trimmedKey.isBlank()) {
                _uiState.update { it.copy(errorMessage = "请先填写 SendKey") }
                return@launch
            }
            _uiState.update { it.copy(isTestingGuardian = true) }
            val nowStr = java.time.LocalDateTime.now()
                .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
            try {
                val result = com.dakareminder.app.api.ServerChanApi.send(
                    sendKey = trimmedKey,
                    title = "测试通知：${displayName}的打卡提醒已启用",
                    desp = "这是一条测试消息，说明家属通知功能已配置成功。"
                )
                result.fold(
                    onSuccess = {
                        settingsRepository.saveLastGuardianPushSummary("$nowStr 测试发送成功")
                        _uiState.update { it.copy(errorMessage = "测试通知发送成功，请查看家属微信") }
                    },
                    onFailure = { e ->
                        settingsRepository.saveLastGuardianPushSummary("$nowStr 测试失败 · ${e.message}")
                        _uiState.update { it.copy(errorMessage = "发送失败: ${e.message}") }
                    }
                )
            } finally {
                _uiState.update { it.copy(isTestingGuardian = false) }
            }
        }
    }

    private fun loadManualSignRecords() {
        viewModelScope.launch {
            val records = manualSignManager.getTodayRecords()
            val history = manualSignManager.getHistoryEntries(limit = ManualSignManager.MAX_HISTORY_DAYS)
            _uiState.update { it.copy(manualSignRecords = records, signHistory = history) }
            println("[DakaViewModel] 加载打卡记录: ${records.count { it.completed }}/${records.size}")
        }
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    fun clearSaveResult() {
        _uiState.update { it.copy(saveResult = null) }
    }

    // ========== 手动打卡相关方法 ==========

    fun requestManualSign(periodIndex: Int) {
        viewModelScope.launch {
            val currentTime = LocalTime.now()
            val uiPeriods = _uiState.value.timePeriods
            val periodConfig = uiPeriods.firstOrNull { it.index == periodIndex }
            val period = if (periodConfig != null) {
                SignChecker.TimePeriod(
                    stableId = periodConfig.stableId,
                    name = periodConfig.name,
                    startHour = periodConfig.startHour,
                    startMinute = periodConfig.startMinute,
                    endHour = periodConfig.endHour,
                    endMinute = periodConfig.endMinute,
                    signIndex = periodConfig.index
                )
            } else {
                SignChecker.getAllPeriods(context).firstOrNull { it.signIndex == periodIndex }
            }

            if (period == null) {
                _uiState.update { it.copy(errorMessage = "无效的时段") }
                return@launch
            }
            val endTime = LocalTime.of(period.endHour, period.endMinute)
            if (currentTime.isAfter(endTime)) {
                _uiState.update { it.copy(
                    errorMessage = "${period.name}打卡时段已结束（${period.startHour}:${period.startMinute.toString().padStart(2, '0')}-${period.endHour}:${period.endMinute.toString().padStart(2, '0')}）"
                ) }
                return@launch
            }

            // 检查是否已打卡
            if (manualSignManager.isPeriodCompleted(periodIndex)) {
                _uiState.update { it.copy(
                    errorMessage = "该时段已经打过卡了"
                ) }
                return@launch
            }

            // 先显示温馨提示确认
            _uiState.update { it.copy(
                showPreSignConfirm = true,
                preSignPeriodIndex = periodIndex
            ) }
        }
    }

    fun confirmManualSign(periodIndex: Int) {
        viewModelScope.launch {
            if (_uiState.value.isSubmittingSign) return@launch
            _uiState.update { it.copy(isSubmittingSign = true) }

            // 执行打卡（验证码已在 CaptchaDialog 内部校验通过）
            val result = manualSignManager.recordSign(periodIndex)

            result.fold(
                onSuccess = { record ->
                    println("[DakaViewModel] 打卡成功: 时段=${record.periodIndex}, 总次数=${record.totalCount}")
                    SignCacheManager.saveSignCount(record.totalCount)
                    SignCacheManager.savePeriodCompleted(record.periodIndex)
                    println("[DakaViewModel] 手动打卡已写入缓存: signCount=${record.totalCount}, period=${record.periodIndex}")
                    ReminderStateRepository.markPeriodCompleted(context, record.periodIndex)
                    ExactAlarmScheduler.cancelFollowUpAlarm(context, record.periodIndex)
                    if (com.dakareminder.app.data.SignPlatformLaunchTracker.lastLaunch?.periodIndex == record.periodIndex) {
                        com.dakareminder.app.data.SignPlatformLaunchTracker.clear()
                    }
                    com.dakareminder.app.service.AlarmService.stopAlarm(context)
                    com.dakareminder.app.ui.AlarmActivity.finishIfShowing(context)

                    // 刷新记录
                    loadManualSignRecords()

                    _uiState.update { it.copy(
                        showCaptcha = false,
                        captchaPeriodIndex = -1,
                        errorMessage = null,
                        isSubmittingSign = false
                    ) }
                },
                onFailure = { e ->
                    println("[DakaViewModel] 打卡失败: ${e.message}")
                    _uiState.update { it.copy(
                        errorMessage = e.message ?: "打卡失败",
                        showCaptcha = false,
                        captchaPeriodIndex = -1,
                        isSubmittingSign = false
                    ) }
                }
            )
        }
    }

    fun cancelCaptcha() {
        _uiState.update { it.copy(
            showCaptcha = false,
            captchaPeriodIndex = -1,
            isSubmittingSign = false
        ) }
    }

    fun confirmPreSign() {
        val periodIndex = _uiState.value.preSignPeriodIndex
        if (periodIndex < 0) return
        _uiState.update { it.copy(
            showPreSignConfirm = false,
            preSignPeriodIndex = -1,
            showCaptcha = true,
            captchaPeriodIndex = periodIndex
        ) }
    }

    fun cancelPreSign() {
        _uiState.update { it.copy(
            showPreSignConfirm = false,
            preSignPeriodIndex = -1
        ) }
    }

    // ========== 时间段设置相关方法 ==========

    private fun loadTimePeriods() {
        viewModelScope.launch {
            val periods = timePeriodSettings.getAllPeriods()
            _uiState.update { it.copy(timePeriods = periods) }
            val summary = periods.joinToString { "${it.index}:${it.name} ${it.getTimeRange()}" }
            println("[DakaViewModel] 加载时间段配置: $summary")
        }
    }

    fun editPeriod(period: TimePeriodSettings.PeriodConfig) {
        _uiState.update { it.copy(editingPeriod = period) }
    }

    fun savePeriod(period: TimePeriodSettings.PeriodConfig) {
        viewModelScope.launch {
            val allPeriods = timePeriodSettings.getAllPeriods()
            val staticError = TimePeriodSettings.validatePeriodStatic(period)
            val overlapError = TimePeriodSettings.validateNoOverlap(period, allPeriods)
            if (staticError != null || overlapError != null) {
                _uiState.update { it.copy(
                    errorMessage = staticError ?: overlapError
                ) }
                return@launch
            }
            timePeriodSettings.savePeriod(period)
            loadTimePeriods()
            _uiState.update { it.copy(editingPeriod = null) }
            val updatedPeriods = timePeriodSettings.getAllPeriods()
            val updatedSummary = updatedPeriods.joinToString { "${it.index}:${it.getTimeRange()}" }
            println("[DakaViewModel] 保存后时段配置: $updatedSummary")
            ExactAlarmScheduler.rescheduleAlarms(context)
            loadManualSignRecords()
        }
    }

    fun cancelEditPeriod() {
        _uiState.update { it.copy(editingPeriod = null) }
    }

    fun resetPeriodsToDefault() {
        viewModelScope.launch {
            timePeriodSettings.resetToDefault()
            loadTimePeriods()
            val updatedPeriods = timePeriodSettings.getAllPeriods()
            val updatedSummary = updatedPeriods.joinToString { "${it.index}:${it.getTimeRange()}" }
            println("[DakaViewModel] 重置后时段配置: $updatedSummary")
            ExactAlarmScheduler.rescheduleAlarms(context)

            // 如果是手动模式，刷新记录
            manualSignManager.resetNow()
            SignCacheManager.clearForPeriodChange()
            loadManualSignRecords()
        }
    }

    fun addPeriod() {
        viewModelScope.launch {
            val count = timePeriodSettings.getPeriodCount()
            if (count >= TimePeriodSettings.MAX_PERIODS) {
                _uiState.update { it.copy(errorMessage = "最多只能添加${TimePeriodSettings.MAX_PERIODS}个时间段") }
                return@launch
            }
            val config = timePeriodSettings.createNewPeriodConfig()
            if (config == null) {
                _uiState.update { it.copy(errorMessage = "没有可用的时间段，请调整现有时间") }
                return@launch
            }
            timePeriodSettings.increasePeriodCount()
            timePeriodSettings.savePeriod(config)
            loadTimePeriods()
            _uiState.update { it.copy(editingPeriod = config) }
            SignCacheManager.clearForPeriodChange()
            loadManualSignRecords()
            ExactAlarmScheduler.rescheduleAlarms(context)
        }
    }

    fun deletePeriod(period: TimePeriodSettings.PeriodConfig) {
        viewModelScope.launch {
            timePeriodSettings.removePeriodAndReindex(period.index)
            loadTimePeriods()
            ExactAlarmScheduler.rescheduleAlarms(context)
            SignCacheManager.clearForPeriodChange()
            loadManualSignRecords()
        }
    }

    fun addTempReminder(
        title: String,
        content: String,
        location: String,
        dateTime: java.time.LocalDateTime,
        advanceMinutes: Int,
        repeatType: String,
        weeklyDays: List<Int>
    ) {
        viewModelScope.launch {
            tempReminderStore.addReminder(title, content, location, dateTime, advanceMinutes, repeatType, weeklyDays)
        }
    }

    fun updateTempReminder(reminder: TemporaryReminder) {
        viewModelScope.launch {
            tempReminderStore.updateReminder(reminder)
        }
    }


    fun completeTempReminder(id: String) {
        viewModelScope.launch {
            tempReminderStore.completeReminder(id)
        }
    }

    fun snoozeTempReminder(id: String, minutes: Int = 10) {
        viewModelScope.launch {
            tempReminderStore.snoozeReminder(id, minutes)
        }
    }

    fun deleteTempReminder(id: String) {
        viewModelScope.launch {
            tempReminderStore.deleteReminder(id)
        }
    }
}
