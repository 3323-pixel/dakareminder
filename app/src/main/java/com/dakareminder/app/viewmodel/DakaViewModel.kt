package com.dakareminder.app.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dakareminder.app.data.ManualSignManager
import com.dakareminder.app.data.SettingsCache
import com.dakareminder.app.data.SettingsRepository
import com.dakareminder.app.data.SpotCheckManager
import com.dakareminder.app.data.SpotCheckTask
import com.dakareminder.app.data.TimePeriodSettings
import com.dakareminder.app.data.TemporaryReminderStore
import com.dakareminder.app.data.TemporaryReminder
import com.dakareminder.app.util.ExactAlarmScheduler
import com.dakareminder.app.util.AppConstants
import com.dakareminder.app.util.SignCacheManager
import com.dakareminder.app.util.ReminderStateRepository
import com.dakareminder.app.util.SignChecker
import com.dakareminder.app.util.SpotCheckConfig
import com.dakareminder.app.util.SpotCheckSmsParser
import com.dakareminder.app.service.DakaJobService
import com.dakareminder.app.service.DakaWorkerScheduler
import com.dakareminder.app.update.AppUpdateManager
import com.dakareminder.app.update.UpdateUiState
import com.dakareminder.app.util.CheckInRuleConfig
import com.dakareminder.app.util.CheckInRuleEngine
import com.dakareminder.app.util.CheckInRuleMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalTime

data class CooldownGuardInfo(
    val slotIndex: Int,
    val slotName: String,
    val previousSlotIndex: Int,
    val previousSignMillis: Long,
    val unlockAtMillis: Long,
    val requiredMinutes: Int
)

data class DakaUiState(
    val isLoading: Boolean = false,
    val saveResult: Result<Unit>? = null,
    val errorMessage: String? = null,
    val manualSignRecords: List<ManualSignManager.PeriodRecord> = emptyList(),
    val signHistory: List<ManualSignManager.DailyHistoryEntry> = emptyList(),
    val showCaptcha: Boolean = false,
    val captchaPeriodIndex: Int = -1,
    val captchaBackdateBeforeMillis: Long? = null,
    val isSubmittingSign: Boolean = false,
    val showPreSignConfirm: Boolean = false,
    val preSignPeriodIndex: Int = -1,
    val timePeriods: List<TimePeriodSettings.PeriodConfig> = emptyList(),
    val checkInRuleConfig: CheckInRuleConfig = CheckInRuleConfig(),
    val calibratingRecord: ManualSignManager.PeriodRecord? = null,
    val cooldownGuardInfo: CooldownGuardInfo? = null,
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
    val alarmSoundName: String = "",
    val spotCheckConfig: SpotCheckConfig = SpotCheckConfig(),
    val activeSpotCheck: SpotCheckTask? = null,
    val lastSpotCheckSummary: String = "",
    val showSpotCheckPreConfirm: Boolean = false,
    val showSpotCheckCaptcha: Boolean = false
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
        loadCheckInRuleConfig()
        loadSignAppTarget()
        loadCheckInterval()
        loadTimePeriods()
        loadTempReminders()
        loadGuardianSettings()
        loadAlarmSoundSettings()
        loadSpotCheckState()
    }

    private fun loadSpotCheckState() {
        viewModelScope.launch {
            settingsRepository.spotCheckConfig.collect { cfg ->
                _uiState.update { it.copy(spotCheckConfig = cfg) }
            }
        }
        viewModelScope.launch {
            SpotCheckManager.observeActiveTask(context).collect { task ->
                _uiState.update { it.copy(activeSpotCheck = task) }
            }
        }
        viewModelScope.launch {
            SpotCheckManager.observeLastSummary(context).collect { summary ->
                _uiState.update { it.copy(lastSpotCheckSummary = summary) }
            }
        }
    }

    fun saveSpotCheckConfig(newConfig: SpotCheckConfig) {
        viewModelScope.launch {
            val clean = newConfig.sanitized()
            settingsRepository.saveSpotCheckConfig(clean)
            _uiState.update { it.copy(spotCheckConfig = clean) }
            SpotCheckManager.rescheduleActiveTaskIfNeeded(context)
        }
    }

    fun triggerSimulatedSpotCheck() {
        viewModelScope.launch {
            val sampleSms = SpotCheckSmsParser.buildSimulatedSmsBody()
            SpotCheckManager.ingestCandidateMessage(
                context = context,
                sender = "106847962888",
                rawBody = sampleSms,
                sourceChannel = "模拟测试",
                isSimulatedTest = true
            )
        }
    }

    fun requestCompleteSpotCheck() {
        if (_uiState.value.activeSpotCheck != null) {
            _uiState.update { it.copy(showSpotCheckPreConfirm = true) }
        }
    }

    fun proceedSpotCheckToCaptcha() {
        _uiState.update {
            it.copy(
                showSpotCheckPreConfirm = false,
                showSpotCheckCaptcha = true
            )
        }
    }

    fun cancelSpotCheckConfirm() {
        _uiState.update {
            it.copy(
                showSpotCheckPreConfirm = false,
                showSpotCheckCaptcha = false
            )
        }
    }

    fun confirmSpotCheckCompleted() {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    showSpotCheckPreConfirm = false,
                    showSpotCheckCaptcha = false
                )
            }
            SpotCheckManager.completeActiveTask(context)
        }
    }

    fun dismissSpotCheckTask() {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    showSpotCheckPreConfirm = false,
                    showSpotCheckCaptcha = false
                )
            }
            SpotCheckManager.dismissActiveTask(context)
        }
    }

    private fun loadCheckInRuleConfig() {
        viewModelScope.launch {
            settingsRepository.checkInRuleConfig.collect { cfg ->
                SettingsCache.updateCheckInRuleConfig(cfg)
                if (cfg.resolvedMode() == CheckInRuleMode.PERIOD_INTERVAL) {
                    val current = timePeriodSettings.getAllPeriods()
                    if (current == CheckInRuleConfig.LEGACY_V113_WIDE_THREE_PERIODS) {
                        timePeriodSettings.replaceAllPeriods(CheckInRuleConfig.WIDE_THREE_PERIODS)
                        loadTimePeriods()
                    }
                }
                _uiState.update { it.copy(checkInRuleConfig = cfg) }
                loadManualSignRecords()
            }
        }
    }

    fun saveCheckInRuleConfig(newConfig: CheckInRuleConfig, autoWidePeriodsIfDefault: Boolean = false) {
        viewModelScope.launch {
            val clean = newConfig.sanitized()
            if (autoWidePeriodsIfDefault && clean.resolvedMode() == CheckInRuleMode.PERIOD_INTERVAL) {
                val current = timePeriodSettings.getAllPeriods()
                if (CheckInRuleConfig.isDefaultOrLegacyWidePeriods(current)) {
                    timePeriodSettings.replaceAllPeriods(CheckInRuleConfig.WIDE_THREE_PERIODS)
                    loadTimePeriods()
                }
            }
            settingsRepository.saveCheckInRuleConfig(clean)
            _uiState.update { it.copy(checkInRuleConfig = clean) }
            manualSignManager.refreshRuntimeCache()
            loadManualSignRecords()
            ExactAlarmScheduler.rescheduleAlarms(context)
        }
    }

    fun applyWideThreePeriodsPreset() {
        viewModelScope.launch {
            timePeriodSettings.replaceAllPeriods(CheckInRuleConfig.WIDE_THREE_PERIODS)
            loadTimePeriods()
            manualSignManager.refreshRuntimeCache()
            loadManualSignRecords()
            ExactAlarmScheduler.rescheduleAlarms(context)
        }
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
            if (manualSignManager.isPeriodCompleted(periodIndex)) {
                _uiState.update { it.copy(errorMessage = "该项已经打过卡了") }
                return@launch
            }

            val ruleConfig = settingsRepository.getCheckInRuleConfigOnce()
            val periods = timePeriodSettings.getAllPeriods()
            val records = manualSignManager.getTodayRecords()
            val signMap = records.filter { it.completed && it.signTime != null }
                .associate { it.periodStableId to it.signTime!! }
            val nowMillis = System.currentTimeMillis()
            val resolvedSlots = CheckInRuleEngine.resolveTodaySlots(
                config = ruleConfig,
                configuredPeriods = periods,
                completedSignTimesByStableId = signMap,
                today = LocalDate.now(),
                nowMillis = nowMillis
            )
            val targetSlot = resolvedSlots.firstOrNull { it.index == periodIndex }
            if (targetSlot == null) {
                _uiState.update { it.copy(errorMessage = "无效的打卡项") }
                return@launch
            }

            when (val eligibility = CheckInRuleEngine.evaluateSignEligibility(targetSlot, ruleConfig, nowMillis)) {
                is CheckInRuleEngine.SignEligibility.Allowed -> {
                    _uiState.update {
                        it.copy(
                            showPreSignConfirm = true,
                            preSignPeriodIndex = periodIndex
                        )
                    }
                }
                is CheckInRuleEngine.SignEligibility.CooldownLocked -> {
                    val prevIdx = records
                        .filter { it.completed && it.periodIndex < periodIndex }
                        .maxByOrNull { it.signTime ?: 0L }
                        ?.periodIndex ?: (periodIndex - 1).coerceAtLeast(0)
                    _uiState.update {
                        it.copy(
                            cooldownGuardInfo = CooldownGuardInfo(
                                slotIndex = periodIndex,
                                slotName = targetSlot.name,
                                previousSlotIndex = prevIdx,
                                previousSignMillis = eligibility.previousSignMillis,
                                unlockAtMillis = eligibility.unlockAtMillis,
                                requiredMinutes = eligibility.requiredMinutes
                            )
                        )
                    }
                }
                is CheckInRuleEngine.SignEligibility.WaitingPreviousSlot -> {
                    _uiState.update {
                        it.copy(errorMessage = "请先完成「${eligibility.previousSlotName}」打卡确认，再记录下一项")
                    }
                }
                is CheckInRuleEngine.SignEligibility.WaitingPeriodStart -> {
                    _uiState.update {
                        it.copy(
                            errorMessage = "已满足间隔，但尚未进入「${eligibility.periodName}」时段（${eligibility.startText} 开始），请到点后再去官方平台打卡"
                        )
                    }
                }
                is CheckInRuleEngine.SignEligibility.PastWindow -> {
                    if (ruleConfig.resolvedMode() == CheckInRuleMode.PERIOD_INTERVAL) {
                        _uiState.update {
                            it.copy(
                                showCaptcha = true,
                                captchaPeriodIndex = periodIndex,
                                captchaBackdateBeforeMillis = targetSlot.latestDeadlineMillis
                            )
                        }
                    } else {
                        _uiState.update {
                            it.copy(errorMessage = "「${eligibility.periodName}」已超过最晚极限时间（有效时段 ${eligibility.rangeText}），本次已无法打卡")
                        }
                    }
                }
                is CheckInRuleEngine.SignEligibility.ImpossibleToday -> {
                    val prevText = CheckInRuleEngine.formatMillisHm(eligibility.previousSignMillis)
                    val gapText = CheckInRuleEngine.formatDurationShort(eligibility.requiredMinutes)
                    _uiState.update {
                        it.copy(
                            errorMessage = "距上次记录（$prevText）满 $gapText 已跨过今日 24:00。若您实际在官方平台打卡时间更早，请点击上一条已完成记录右侧的「校准时间」修正。"
                        )
                    }
                }
            }
        }
    }

    fun dismissCooldownGuard() {
        _uiState.update { it.copy(cooldownGuardInfo = null) }
    }

    fun openCalibrateSignTime(periodIndex: Int) {
        val target = _uiState.value.manualSignRecords.firstOrNull { it.periodIndex == periodIndex && it.completed }
        _uiState.update {
            it.copy(
                cooldownGuardInfo = null,
                calibratingRecord = target
            )
        }
    }

    fun dismissCalibrateSignTime() {
        _uiState.update { it.copy(calibratingRecord = null) }
    }

    fun confirmCalibrateSignTime(periodIndex: Int, newSignTimeMillis: Long) {
        viewModelScope.launch {
            val result = manualSignManager.updateCompletedSignTime(periodIndex, newSignTimeMillis)
            result.fold(
                onSuccess = {
                    ExactAlarmScheduler.rescheduleAlarms(context)
                    loadManualSignRecords()
                    _uiState.update { it.copy(calibratingRecord = null, errorMessage = null) }
                },
                onFailure = { e ->
                    _uiState.update { it.copy(errorMessage = e.message ?: "校准时间失败") }
                }
            )
        }
    }

    fun confirmManualSign(periodIndex: Int, customSignTimeMillis: Long? = null) {
        viewModelScope.launch {
            if (_uiState.value.isSubmittingSign) return@launch
            _uiState.update { it.copy(isSubmittingSign = true) }

            val result = manualSignManager.recordSign(periodIndex, customSignTimeMillis)

            result.fold(
                onSuccess = { record ->
                    println("[DakaViewModel] 打卡成功: 时段=${record.periodIndex}, 总次数=${record.totalCount}")
                    SignCacheManager.saveSignCount(record.totalCount)
                    SignCacheManager.savePeriodCompleted(record.periodIndex)
                    ReminderStateRepository.markPeriodCompleted(context, record.periodIndex)
                    ExactAlarmScheduler.cancelFollowUpAlarm(context, record.periodIndex)
                    // 立即按实际打卡时间重算并重排后续槽位精确闹钟（如 +4小时解锁闹钟）
                    ExactAlarmScheduler.rescheduleAlarms(context)
                    if (com.dakareminder.app.data.SignPlatformLaunchTracker.lastLaunch?.periodIndex == record.periodIndex) {
                        com.dakareminder.app.data.SignPlatformLaunchTracker.clear()
                    }
                    com.dakareminder.app.service.AlarmService.stopAlarm(context)
                    com.dakareminder.app.ui.AlarmActivity.finishIfShowing(context)

                    loadManualSignRecords()

                    _uiState.update { it.copy(
                        showCaptcha = false,
                        captchaPeriodIndex = -1,
                        captchaBackdateBeforeMillis = null,
                        errorMessage = null,
                        isSubmittingSign = false
                    ) }
                },
                onFailure = { e ->
                    println("[DakaViewModel] 打卡失败: ${e.message}")
                    _uiState.update { it.copy(
                        errorMessage = e.message ?: "打卡失败",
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
            captchaBackdateBeforeMillis = null,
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
            captchaPeriodIndex = periodIndex,
            captchaBackdateBeforeMillis = null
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
