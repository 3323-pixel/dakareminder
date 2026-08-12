package com.dakareminder.app

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.app.NotificationManager
import android.provider.Settings
import android.provider.OpenableColumns
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.format.DateTimeFormatter
import androidx.lifecycle.viewmodel.compose.viewModel
import com.dakareminder.app.auth.DakaAccountHelper
import com.dakareminder.app.data.SettingsCache
import com.dakareminder.app.data.SettingsRepository
import com.dakareminder.app.data.TemporaryReminderStore
import com.dakareminder.app.data.TimePeriodCache
import com.dakareminder.app.service.DakaJobService
import com.dakareminder.app.service.KeepAliveService
import com.dakareminder.app.service.AlarmService
import com.dakareminder.app.service.DakaWorkerScheduler
import com.dakareminder.app.ui.screen.CaptchaDialog
import com.dakareminder.app.ui.screen.DiagnosticsCard
import com.dakareminder.app.ui.screen.EditPeriodDialog
import com.dakareminder.app.ui.screen.ManualSignSection
import com.dakareminder.app.ui.screen.ReminderRulesCard
import com.dakareminder.app.ui.screen.SettingsScreen
import com.dakareminder.app.ui.theme.DakaTheme
import com.dakareminder.app.viewmodel.DakaViewModel
import com.dakareminder.app.util.ExactAlarmScheduler
import com.dakareminder.app.util.DiagnosticsStore
import com.dakareminder.app.util.ReminderCapability
import com.dakareminder.app.util.SignChecker
import com.dakareminder.app.util.ReminderCountdown
import java.time.LocalTime
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        println("========================================")
        println("=== [MainActivity] App 启动 ===")
        println("========================================")
        enableEdgeToEdge()
        DiagnosticsStore.init(this)
        recordCapabilitySnapshot()

        // 请求通知权限
        requestNotificationPermission()
        // 检查全屏通知权限（Android 14+）
        requestFullScreenIntentPermission()

        // 启动前台保活服务
        startKeepAliveService()

        // 启动定时任务
        startPeriodicWork()

        // 启动账号同步
        setupAccountSync()

        // 调度精确闹钟
        scheduleExactAlarms()

        // 检查悬浮窗权限
        checkOverlayPermission()

        // 重调度临时日程提醒，形成启动闭环
        lifecycleScope.launch {
            TemporaryReminderStore(this@MainActivity).rescheduleAll()
            com.dakareminder.app.util.DiagnosticsStore.recordTempReminderSchedule("应用启动后已重调度临时提醒")
        }

        setContent {
            DakaTheme {
                // 设置状态栏图标为深色
                androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
                    .isAppearanceLightStatusBars = true

                val viewModel: DakaViewModel = viewModel()
                val uiState by viewModel.uiState.collectAsState()
                val context = LocalContext.current
                var selectedTab by remember { mutableIntStateOf(0) }
                var testCountdown by remember { mutableIntStateOf(0) }
                val alarmSoundLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.OpenDocument()
                ) { uri ->
                    if (uri != null) {
                        try {
                            context.contentResolver.takePersistableUriPermission(
                                uri,
                                Intent.FLAG_GRANT_READ_URI_PERMISSION
                            )
                        } catch (e: SecurityException) {
                            println("[MainActivity] 持久化铃声读取权限失败: ${e.message}")
                        }
                        viewModel.saveAlarmSound(
                            uri = uri.toString(),
                            name = getDisplayName(uri) ?: "自定义铃声"
                        )
                    }
                }

                // 测试提醒倒计时
                LaunchedEffect(testCountdown) {
                    if (testCountdown > 0) {
                        kotlinx.coroutines.delay(1000)
                        testCountdown--
                        if (testCountdown == 0) {
                            // 倒计时结束，触发提醒
                            AlarmService.startAlarm(context)
                        }
                    }
                }

                // 验证码对话框
                if (uiState.showCaptcha && uiState.captchaPeriodIndex >= 0) {
                    CaptchaDialog(
                        periodName = uiState.timePeriods
                            .firstOrNull { it.index == uiState.captchaPeriodIndex }?.name ?: "",
                        onConfirm = {
                            viewModel.confirmManualSign(uiState.captchaPeriodIndex)
                        },
                        onDismiss = { viewModel.cancelCaptcha() },
                        isSubmitting = uiState.isSubmittingSign
                    )
                }

                // 温馨提示确认对话框
                if (uiState.showPreSignConfirm && uiState.preSignPeriodIndex >= 0) {
                    AlertDialog(
                        onDismissRequest = { viewModel.cancelPreSign() },
                        title = { Text("温馨提示") },
                        text = { Text("确认去官方平台打卡了吗？") },
                        confirmButton = {
                            Button(onClick = { viewModel.confirmPreSign() }) {
                                Text("已经打卡")
                            }
                        },
                        dismissButton = {
                            OutlinedButton(onClick = { viewModel.cancelPreSign() }) {
                                Text("没有打卡")
                            }
                        }
                    )
                }

                // 编辑时间段对话框
                uiState.editingPeriod?.let { period ->
                    EditPeriodDialog(
                        period = period,
                        onConfirm = { newPeriod ->
                            viewModel.savePeriod(newPeriod)
                        },
                        onDismiss = { viewModel.cancelEditPeriod() }
                    )
                }

                // 错误弹窗
                if (uiState.errorMessage != null) {
                    AlertDialog(
                        onDismissRequest = { viewModel.clearError() },
                        title = { Text("提示") },
                        text = { Text(uiState.errorMessage ?: "未知错误") },
                        confirmButton = {
                            Button(onClick = { viewModel.clearError() }) {
                                Text("确定")
                            }
                        }
                    )
                }

                // 保存结果弹窗
                if (uiState.saveResult != null) {
                    val saveResult = uiState.saveResult!!
                    AlertDialog(
                        onDismissRequest = { viewModel.clearSaveResult() },
                        title = {
                            Text(
                                if (saveResult.isSuccess) "保存成功" else "保存失败"
                            )
                        },
                        text = {
                            Text(
                                if (saveResult.isSuccess) {
                                    "Curl 命令已保存到本地文件"
                                } else {
                                    saveResult.exceptionOrNull()?.message ?: "未知错误"
                                }
                            )
                        },
                        confirmButton = {
                            Button(onClick = { viewModel.clearSaveResult() }) {
                                Text("确定")
                            }
                        }
                    )
                }

                Scaffold(
                    modifier = Modifier.fillMaxSize(),
                    bottomBar = {
                        NavigationBar {
                            NavigationBarItem(
                                selected = selectedTab == 0,
                                onClick = { selectedTab = 0 },
                                icon = { Icon(Icons.Default.Home, contentDescription = "首页") },
                                label = { Text("首页") }
                            )
                            NavigationBarItem(
                                selected = selectedTab == 1,
                                onClick = { selectedTab = 1 },
                                icon = { Icon(Icons.Default.Settings, contentDescription = "设置") },
                                label = { Text("设置") }
                            )
                        }
                    }
                ) { innerPadding ->
                    when (selectedTab) {
                        0 -> {
                                val manualCompletedCount = uiState.manualSignRecords.count { it.completed }
                                var currentTime by remember { mutableStateOf(java.time.LocalTime.now()) }

                                // 每秒更新时间
                                LaunchedEffect(Unit) {
                                    while (true) {
                                        kotlinx.coroutines.delay(1000)
                                        currentTime = java.time.LocalTime.now()
                                    }
                                }

                                Column(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(innerPadding)
                                        .verticalScroll(rememberScrollState())
                                        .padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(16.dp)
                                ) {
                                    // 标题和时间
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column {
                                            Text(
                                                text = "打卡提醒",
                                                fontSize = 20.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                            Text(
                                                text = "备份提醒 · 每${uiState.checkIntervalMinutes}分钟检查",
                                                fontSize = 12.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }

                                        Column(
                                            horizontalAlignment = Alignment.End
                                        ) {
                                            Card(
                                                colors = CardDefaults.cardColors(
                                                    containerColor = MaterialTheme.colorScheme.primaryContainer
                                                )
                                            ) {
                                                Text(
                                                    text = currentTime.format(DateTimeFormatter.ofPattern("HH:mm:ss")),
                                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                                    fontSize = 16.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                                )
                                            }
                                            // 下次打卡提醒倒计时
                                            if (manualCompletedCount < uiState.timePeriods.size.coerceAtLeast(3)) {
                                                val displayPeriods = if (uiState.timePeriods.isNotEmpty()) {
                                                    uiState.timePeriods
                                                } else {
                                                    com.dakareminder.app.data.TimePeriodSettings.DEFAULT_PERIODS
                                                }
                                                val effectivePeriods = displayPeriods.map { config ->
                                                    SignChecker.TimePeriod(
                                                        stableId = config.stableId,
                                                        name = config.name,
                                                        startHour = config.startHour,
                                                        startMinute = config.startMinute,
                                                        endHour = config.endHour,
                                                        endMinute = config.endMinute,
                                                        signIndex = config.index
                                                    )
                                                }
                                                val maxIndex = effectivePeriods.maxOfOrNull { it.signIndex } ?: 0
                                                val completedFlags = BooleanArray(maxIndex + 1) { idx ->
                                                    uiState.manualSignRecords
                                                        .firstOrNull { it.periodIndex == idx }?.completed == true
                                                }
                                                val nextReminderTime = ReminderCountdown.calculateNextReminderText(
                                                    currentTime = currentTime,
                                                    allCount = effectivePeriods.size,
                                                    signCount = manualCompletedCount,
                                                    completed = completedFlags,
                                                    periods = effectivePeriods,
                                                    checkIntervalMinutes = uiState.checkIntervalMinutes
                                                )
                                                Text(
                                                    text = "下次提醒: $nextReminderTime",
                                                    fontSize = 10.sp,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.padding(top = 4.dp)
                                                )
                                            }
                                        }
                                    }

                                    HorizontalDivider()

                                    ManualSignSection(
                                        records = uiState.manualSignRecords,
                                        totalCount = manualCompletedCount,
                                        currentTime = currentTime,
                                        onSignRequest = { periodIndex ->
                                            viewModel.requestManualSign(periodIndex)
                                        }
                                    )

                                    DiagnosticsCard()

                                    // 提醒规则卡片
                                    ReminderRulesCard(
                                        currentTime = currentTime,
                                        signCount = manualCompletedCount,
                                        allCount = uiState.timePeriods.size,
                                        timePeriods = uiState.timePeriods
                                    )

                                    // 测试提醒按钮
                                    Button(
                                        onClick = {
                                            testCountdown = 10
                                        },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(56.dp),
                                        enabled = testCountdown == 0
                                    ) {
                                        Text(
                                            if (testCountdown > 0) "${testCountdown}秒后提醒" else "测试提醒",
                                            fontSize = 16.sp
                                        )
                                    }
                                }
                        }
                        1 -> SettingsScreen(
                            checkIntervalMinutes = uiState.checkIntervalMinutes,
                            onSaveCheckIntervalMinutes = { minutes ->
                                viewModel.saveCheckIntervalMinutes(minutes)
                            },
                            timePeriods = uiState.timePeriods,
                            onEditPeriod = { period ->
                                viewModel.editPeriod(period)
                            },
                            onResetPeriods = {
                                viewModel.resetPeriodsToDefault()
                            },
                            onAddPeriod = {
                                viewModel.addPeriod()
                            },
                            onDeletePeriod = { period ->
                                viewModel.deletePeriod(period)
                            },
                            tempReminders = uiState.tempReminders,
                            onAddTempReminder = { title, content, location, dateTime, advance, repeatType, weeklyDays ->
                                viewModel.addTempReminder(title, content, location, dateTime, advance, repeatType, weeklyDays)
                            },
                            onUpdateTempReminder = { reminder ->
                                viewModel.updateTempReminder(reminder)
                            },
                            onCompleteTempReminder = { id ->
                                viewModel.completeTempReminder(id)
                            },
                            onDeleteTempReminder = { id ->
                                viewModel.deleteTempReminder(id)
                            },
                            guardianEnabled = uiState.guardianEnabled,
                            guardianSendKey = uiState.guardianSendKey,
                            guardianName = uiState.guardianName,
                            alarmSoundName = uiState.alarmSoundName,
                            alarmSoundUri = uiState.alarmSoundUri,
                            onToggleGuardian = { viewModel.setGuardianEnabled(it) },
                            onSaveGuardianSendKey = { viewModel.saveGuardianSendKey(it) },
                            onSaveGuardianName = { viewModel.saveGuardianName(it) },
                            onTestGuardian = { key, name -> viewModel.testGuardianNotification(key, name) },
                            onChooseAlarmSound = { alarmSoundLauncher.launch(arrayOf("audio/mpeg", "audio/*")) },
                            onClearAlarmSound = { viewModel.clearAlarmSound() }
                        )
                    }
                }
            }
        }
    }

    private fun startPeriodicWork() {
        println("[MainActivity] 启动定时任务 (JobScheduler)")
        lifecycleScope.launch {
            val interval = SettingsRepository(this@MainActivity).checkIntervalMinutes.first()
            DakaJobService.scheduleJob(this@MainActivity, interval)
            DakaWorkerScheduler.schedulePeriodicWork(this@MainActivity, interval)
            println("[MainActivity] 定时任务已调度 interval=${interval}min")
        }
    }

    private fun startKeepAliveService() {
        println("[MainActivity] 启动前台服务")
        val serviceIntent = Intent(this, KeepAliveService::class.java).apply {
            action = KeepAliveService.ACTION_START
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(serviceIntent)
        } else {
            startService(serviceIntent)
        }
        println("[MainActivity] 前台服务已启动")
    }

    private fun requestNotificationPermission() {
        println("[MainActivity] 请求通知权限，SDK: ${Build.VERSION.SDK_INT}")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun requestFullScreenIntentPermission() {
        if (Build.VERSION.SDK_INT >= 34) {
            val notificationManager = getSystemService(NotificationManager::class.java)
            if (!notificationManager.canUseFullScreenIntent()) {
                DiagnosticsStore.recordFullScreenPermission("未授权")
                println("[MainActivity] 未开启全屏通知权限，跳转设置")
                val intent = Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT).apply {
                    data = Uri.parse("package:$packageName")
                }
                startActivity(intent)
            } else {
                DiagnosticsStore.recordFullScreenPermission("已授权")
                println("[MainActivity] 已开启全屏通知权限")
            }
        } else {
            DiagnosticsStore.recordFullScreenPermission("SDK<34：无需授权")
        }
    }

    private fun setupAccountSync() {
        println("[MainActivity] 设置账号同步")
        DakaAccountHelper.addAccount(this)
    }

    private fun scheduleExactAlarms() {
        println("[MainActivity] 调度精确闹钟")
        if (ExactAlarmScheduler.canScheduleExactAlarms(this)) {
            lifecycleScope.launch {
                TimePeriodCache.refresh(this@MainActivity)
                SettingsCache.refresh(this@MainActivity)
                ExactAlarmScheduler.scheduleAllAlarms(this@MainActivity)
                ExactAlarmScheduler.scheduleFollowUpForCurrentPeriodIfNeeded(this@MainActivity)
                println("[MainActivity] 精确闹钟已调度")
            }
        } else {
            println("[MainActivity] 没有精确闹钟权限，请用户授权")
            // 引导用户去设置页面授权
            ExactAlarmScheduler.getExactAlarmSettingsIntent(this)?.let { intent ->
                startActivity(intent)
            }
        }
    }

    private fun checkOverlayPermission() {
        println("[MainActivity] 检查悬浮窗权限")
        if (!AlarmService.canDrawOverlays(this)) {
            DiagnosticsStore.recordOverlayPermission("未授权")
            println("[MainActivity] 没有悬浮窗权限，请用户授权")
            // 引导用户去设置页面授权
            startActivity(AlarmService.getOverlayPermissionIntent(this))
        } else {
            DiagnosticsStore.recordOverlayPermission("已授权")
            println("[MainActivity] 已有悬浮窗权限")
        }
        recordCapabilitySnapshot()
    }

    private fun recordCapabilitySnapshot() {
        val snapshot = ReminderCapability.detect(this)
        DiagnosticsStore.recordCapabilityStatus(snapshot.summary)
    }

    private fun getDisplayName(uri: Uri): String? {
        return contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
            }
            ?: uri.lastPathSegment
    }
}
