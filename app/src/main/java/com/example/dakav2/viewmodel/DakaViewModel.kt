package com.example.dakav2.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.dakav2.data.ManualSignManager
import com.example.dakav2.data.SettingsCache
import com.example.dakav2.data.SettingsRepository
import com.example.dakav2.data.TimePeriodSettings
import com.example.dakav2.data.TemporaryReminderStore
import com.example.dakav2.data.TemporaryReminder
import com.example.dakav2.model.SignStatus
import com.example.dakav2.util.CurlParser
import com.example.dakav2.util.ExactAlarmScheduler
import com.example.dakav2.util.AppConstants
import com.example.dakav2.util.SignCacheManager
import com.example.dakav2.util.ReminderStateRepository
import com.example.dakav2.util.SignChecker
import com.example.dakav2.service.DakaJobService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalTime

data class DakaUiState(
    val isLoading: Boolean = false,
    val signStatus: SignStatus? = null,
    val curlCommand: String = "",
    val saveResult: Result<Unit>? = null,
    val errorMessage: String? = null,
    val isManualMode: Boolean = true,
    val manualSignRecords: List<ManualSignManager.PeriodRecord> = emptyList(),
    val showCaptcha: Boolean = false,
    val captchaPeriodIndex: Int = -1,
    val isSubmittingSign: Boolean = false,
    val showPreSignConfirm: Boolean = false,
    val preSignPeriodIndex: Int = -1,
    val timePeriods: List<TimePeriodSettings.PeriodConfig> = emptyList(),
    val editingPeriod: TimePeriodSettings.PeriodConfig? = null,
    val checkIntervalMinutes: Int = AppConstants.CHECK_INTERVAL_MINUTES,
    val tempReminders: List<TemporaryReminder> = emptyList(),
    val guardianEnabled: Boolean = false,
    val guardianSendKey: String = "",
    val guardianName: String = ""
)

class DakaViewModel(application: Application) : AndroidViewModel(application) {

    private val context = application
    private val settingsRepository = SettingsRepository(context)
    private val manualSignManager = ManualSignManager(context)
    private val timePeriodSettings = TimePeriodSettings(context)
    private val tempReminderStore = TemporaryReminderStore(context)

    private val _uiState = MutableStateFlow(DakaUiState())
    val uiState: StateFlow<DakaUiState> = _uiState.asStateFlow()

    init {
        println("=== [DakaViewModel] ViewModel 初始化 ===")
        // 初始化缓存管理器
        SignCacheManager.init(context)
        // 检查是否是新的一天
        SignCacheManager.isNewDay()
        loadCurlCommand()
        loadSettings()
        loadCheckInterval()
        loadTimePeriods()
        loadTempReminders()
        loadGuardianSettings()
    }

    private fun loadTempReminders() {
        viewModelScope.launch {
            tempReminderStore.observeReminders().collect { list ->
                _uiState.update { it.copy(tempReminders = list.sortedBy { r -> r.dateTime }) }
            }
        }
    }

    private fun loadCurlCommand() {
        val curlCommand = CurlParser.readCurl(context)
        val status = if (curlCommand.isNullOrEmpty()) "未配置" else "已配置"
        println("[DakaViewModel] Curl 命令状态: $status")
        _uiState.update { it.copy(curlCommand = curlCommand ?: "") }
    }

    private fun loadSettings() {
        // 始终使用手动模式
        loadManualSignRecords()
    }

    private fun loadCheckInterval() {
        viewModelScope.launch {
            settingsRepository.checkIntervalMinutes.collect { minutes ->
                val safeMinutes = if (minutes < AppConstants.CHECK_INTERVAL_MINUTES) {
                    AppConstants.CHECK_INTERVAL_MINUTES
                } else {
                    minutes
                }
                SettingsCache.updateCheckIntervalMinutes(safeMinutes)
                _uiState.update { it.copy(checkIntervalMinutes = safeMinutes) }
                DakaJobService.scheduleJob(context, safeMinutes)
            }
        }
    }

    fun saveCheckIntervalMinutes(minutes: Int) {
        viewModelScope.launch {
            val safeMinutes = if (minutes < AppConstants.CHECK_INTERVAL_MINUTES) {
                AppConstants.CHECK_INTERVAL_MINUTES
            } else {
                minutes
            }
            settingsRepository.saveCheckIntervalMinutes(safeMinutes)
            DakaJobService.scheduleJob(context, safeMinutes)
        }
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
    }

    fun setGuardianEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setGuardianEnabled(enabled)
            if (enabled) {
                ExactAlarmScheduler.scheduleAllAlarms(context)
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

    /**
     * Bug #2 fix: accept sendKey and name directly from UI input fields
     * so we don't read stale values from _uiState before DataStore save completes.
     */
    fun testGuardianNotification(sendKey: String, name: String) {
        viewModelScope.launch {
            val trimmedKey = sendKey.trim()
            val displayName = name.trim().ifBlank { "用户" }
            if (trimmedKey.isBlank()) {
                _uiState.update { it.copy(errorMessage = "请先填写 SendKey") }
                return@launch
            }
            val result = com.example.dakav2.api.ServerChanApi.send(
                sendKey = trimmedKey,
                title = "测试通知：${displayName}的打卡提醒已启用",
                desp = "这是一条测试消息，说明家属通知功能已配置成功。"
            )
            result.fold(
                onSuccess = {
                    _uiState.update { it.copy(errorMessage = "测试通知发送成功") }
                },
                onFailure = { e ->
                    _uiState.update { it.copy(errorMessage = "发送失败: ${e.message}") }
                }
            )
        }
    }

    private fun loadManualSignRecords() {
        viewModelScope.launch {
            val records = manualSignManager.getTodayRecords()
            val signCount = manualSignManager.getTodaySignCount()

            // 创建一个临时的 SignStatus 用于显示
            val recordMap = records.associateBy { it.periodIndex }
            val signStatus = SignStatus(
                code = 0,
                data = com.example.dakav2.model.SignData(
                    signCount = signCount,
                    allCount = records.size,
                    derateCount = 0,
                    index0Submit = recordMap[0]?.completed == true,
                    index0OutTime = false,
                    index0OutCity = false,
                    index1Submit = recordMap[1]?.completed == true,
                    index1OutTime = false,
                    index1OutCity = false,
                    index2Submit = recordMap[2]?.completed == true,
                    index2OutTime = false,
                    index2OutCity = false
                )
            )

            _uiState.update { it.copy(
                signStatus = signStatus,
                manualSignRecords = records
            ) }
            println("[DakaViewModel] 手动模式加载记录: signCount=$signCount")
        }
    }

    fun saveCurlCommand(curl: String) {
        viewModelScope.launch {
            println("=== [DakaViewModel] 保存 Curl 命令 ===")
            println("Curl 长度: ${curl.length}")
            println("Curl 前100字符: ${curl.take(100)}...")

            try {
                // 验证 curl 有效性
                if (!CurlParser.isValidCurl(curl)) {
                    println("[DakaViewModel] Curl 命令无效")
                    _uiState.update { it.copy(
                        saveResult = Result.failure(Exception("Curl 命令无效，请确保以 'curl' 开头且包含 Authorization"))
                    ) }
                    return@launch
                }

                // 保存到本地文件
                CurlParser.saveCurl(context, curl)

                // 解析并验证
                val auth = CurlParser.parseAuthorization(curl)
                if (auth != null) {
                    println("[DakaViewModel] 保存成功，Authorization: ${auth.take(20)}...")
                    _uiState.update { it.copy(
                        curlCommand = curl,
                        saveResult = Result.success(Unit),
                        errorMessage = null
                    ) }
                } else {
                    println("[DakaViewModel] 保存失败，未找到 Authorization")
                    _uiState.update { it.copy(
                        saveResult = Result.failure(Exception("Curl 命令中未找到 Authorization"))
                    ) }
                }
            } catch (e: Exception) {
                println("[DakaViewModel] 保存异常: ${e.message}")
                e.printStackTrace()
                _uiState.update { it.copy(
                    saveResult = Result.failure(e)
                ) }
            }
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
            // 检查是否在正确的时段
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
            if (!period.isActive(currentTime)) {
                _uiState.update { it.copy(
                    errorMessage = "当前不在${period.name}打卡时段内（${period.startHour}:${period.startMinute.toString().padStart(2, '0')}-${period.endHour}:${period.endMinute.toString().padStart(2, '0')}）"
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
            ExactAlarmScheduler.scheduleAllAlarms(context)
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
            ExactAlarmScheduler.scheduleAllAlarms(context)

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
        }
    }

    fun deletePeriod(period: TimePeriodSettings.PeriodConfig) {
        viewModelScope.launch {
            timePeriodSettings.removePeriodAndReindex(period.index)
            loadTimePeriods()
            ExactAlarmScheduler.scheduleAllAlarms(context)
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
