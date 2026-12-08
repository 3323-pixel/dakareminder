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
import android.media.AudioManager
import android.os.PowerManager
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import androidx.lifecycle.viewmodel.compose.viewModel
import com.dakareminder.app.auth.DakaAccountHelper
import com.dakareminder.app.data.SettingsRepository
import com.dakareminder.app.data.SignPlatformLaunchTracker
import com.dakareminder.app.data.SpotCheckManager
import com.dakareminder.app.data.TemporaryReminder
import com.dakareminder.app.data.TemporaryReminderStore
import com.dakareminder.app.service.DakaJobService
import com.dakareminder.app.service.KeepAliveService
import com.dakareminder.app.service.AlarmService
import com.dakareminder.app.service.DakaWorkerScheduler
import com.dakareminder.app.service.SmsInboxObserver
import com.dakareminder.app.service.SpotCheckNotificationListenerService
import com.dakareminder.app.ui.screen.ActiveSpotCheckHomeCard
import com.dakareminder.app.ui.screen.CalibrateSignTimeDialog
import com.dakareminder.app.ui.screen.CaptchaDialog
import com.dakareminder.app.ui.screen.SpotCheckSetupBanner
import com.dakareminder.app.ui.screen.DiagnosticsCard
import com.dakareminder.app.ui.screen.EditPeriodDialog
import com.dakareminder.app.ui.screen.ManualSignSection
import com.dakareminder.app.ui.screen.SettingsScreen
import com.dakareminder.app.ui.theme.DakaTheme
import com.dakareminder.app.update.AppUpdateManager
import com.dakareminder.app.update.UpdatePhase
import com.dakareminder.app.viewmodel.DakaViewModel
import com.dakareminder.app.util.CheckInRuleEngine
import com.dakareminder.app.util.CheckInRuleMode
import com.dakareminder.app.util.ExactAlarmScheduler
import com.dakareminder.app.util.DiagnosticsStore
import com.dakareminder.app.util.ReminderCapability
import com.dakareminder.app.util.ReminderRuntime
import com.dakareminder.app.util.SignChecker
import com.dakareminder.app.util.ReminderCountdown
import java.time.LocalTime
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        recordCapabilitySnapshot()
        if (!granted) android.widget.Toast.makeText(this, "通知未授权，可在设置中稍后开启", android.widget.Toast.LENGTH_LONG).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        println("========================================")
        println("=== [MainActivity] App 启动 ===")
        println("========================================")
        enableEdgeToEdge()
        DiagnosticsStore.init(this)
        recordCapabilitySnapshot()

        if (ReminderRuntime.isEnabled(this)) {
            if (ReminderRuntime.isBackgroundEnhancementEnabled(this)) {
                startKeepAliveService()
                setupAccountSync()
            }
            startPeriodicWork()
            scheduleExactAlarms()
            SpotCheckNotificationListenerService.ensureReboundIfPermitted(this)
            SmsInboxObserver.ensureRegistered(this)
            lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                TemporaryReminderStore(this@MainActivity).rescheduleAll()
                SpotCheckManager.rescheduleActiveTaskIfNeeded(this@MainActivity)
                SpotCheckManager.scanRecentInboxSms(this@MainActivity, "启动收件箱扫描")
            }
        }

        setContent {
            DakaTheme {
                // 设置状态栏图标为深色
                androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
                    .isAppearanceLightStatusBars = true

                val viewModel: DakaViewModel = viewModel()
                val uiState by viewModel.uiState.collectAsState()
                val updateState by viewModel.updateState.collectAsState()
                val context = LocalContext.current

                // 启动后静默检查一次在线更新（无网或报错不打扰用户）
                LaunchedEffect(Unit) {
                    viewModel.checkUpdateOnStartupOnce()
                }

                fun handleInstallUpdate() {
                    when (val res = viewModel.installAvailableUpdate()) {
                        AppUpdateManager.InstallLaunchResult.Started -> {
                            android.widget.Toast.makeText(context, "正在打开系统安装器…", android.widget.Toast.LENGTH_SHORT).show()
                        }
                        AppUpdateManager.InstallLaunchResult.PermissionRequired -> {
                            viewModel.openInstallPermissionSettings()
                            android.widget.Toast.makeText(
                                context,
                                "请先开启“允许来自此来源”，返回后再次点击“安装更新”",
                                android.widget.Toast.LENGTH_LONG
                            ).show()
                        }
                        is AppUpdateManager.InstallLaunchResult.Failed -> {
                            android.widget.Toast.makeText(context, res.message, android.widget.Toast.LENGTH_LONG).show()
                        }
                    }
                }
                var selectedTab by remember { mutableIntStateOf(0) }
                var testCountdown by remember { mutableIntStateOf(0) }
                var showDiagnosticsDialog by remember { mutableStateOf(false) }
                var showHistoryDialog by remember { mutableStateOf(false) }
                var remindersEnabled by remember { mutableStateOf(ReminderRuntime.isEnabled(context)) }
                var backgroundEnhancementEnabled by remember { mutableStateOf(ReminderRuntime.isBackgroundEnhancementEnabled(context)) }
                var permissionSetupDismissed by remember { mutableStateOf(false) }
                var capabilitySnapshot by remember { mutableStateOf(ReminderCapability.detect(context)) }
                var missingPermissions by remember { mutableStateOf(ReminderCapability.missingPermissions(capabilitySnapshot)) }
                var permissionRequest by remember { mutableStateOf<String?>(null) }
                var capabilitySummary by remember { mutableStateOf(capabilitySnapshot.summary) }
                var alarmVolumePercent by remember { mutableIntStateOf(readAlarmVolumePercent(context)) }
                var isPowerSaveMode by remember { mutableStateOf(readPowerSaveMode(context)) }
                var externalLaunchCtx by remember { mutableStateOf(SignPlatformLaunchTracker.lastLaunch) }
                var spotCheckLaunchCtx by remember { mutableStateOf(SignPlatformLaunchTracker.lastSpotCheckLaunch) }
                var spotCheckListenerGranted by remember { mutableStateOf(SpotCheckManager.isNotificationListenerEnabled(context)) }
                var spotCheckSmsGranted by remember { mutableStateOf(SpotCheckManager.isSmsPermissionGranted(context)) }
                var xiaomiServiceSmsState by remember { mutableStateOf(SpotCheckManager.getXiaomiServiceSmsState(context)) }
                var spotSetupBannerDismissed by remember { mutableStateOf(false) }

                val smsPermissionLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestMultiplePermissions()
                ) { _ ->
                    spotCheckSmsGranted = SpotCheckManager.isSmsPermissionGranted(context)
                    xiaomiServiceSmsState = SpotCheckManager.getXiaomiServiceSmsState(context)
                    if (spotCheckSmsGranted) {
                        SmsInboxObserver.ensureRegistered(context)
                        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                            SpotCheckManager.scanRecentInboxSms(context, "授权后收件箱扫描")
                        }
                        if (SpotCheckManager.isXiaomiDevice() &&
                            xiaomiServiceSmsState != SpotCheckManager.XiaomiServiceSmsState.ALLOWED
                        ) {
                            android.widget.Toast.makeText(
                                context,
                                "基础短信权限已开启！请在接下来打开的小米权限页中将「通知类短信」也设为始终允许",
                                android.widget.Toast.LENGTH_LONG
                            ).show()
                            SpotCheckManager.openXiaomiPermissionEditor(context)
                        } else {
                            android.widget.Toast.makeText(
                                context,
                                "短信广播与收件箱监听已就绪！",
                                android.widget.Toast.LENGTH_SHORT
                            ).show()
                        }
                    } else {
                        android.widget.Toast.makeText(
                            context,
                            "请在权限页将「短信」和「通知类短信」设为允许（若提示受限设置请先在应用详情右上角允许）",
                            android.widget.Toast.LENGTH_LONG
                        ).show()
                        if (SpotCheckManager.isXiaomiDevice()) {
                            SpotCheckManager.openXiaomiPermissionEditor(context)
                        } else {
                            openPermissionSettings(
                                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
                            )
                        }
                    }
                }

                fun launchPlatformForSpotCheck(spotCheckId: String) {
                    val target = uiState.signAppTarget
                    if (SettingsRepository.isManualOnly(target)) {
                        SignPlatformLaunchTracker.recordSpotCheck(spotCheckId, "官方平台")
                        spotCheckLaunchCtx = SignPlatformLaunchTracker.lastSpotCheckLaunch
                        android.widget.Toast.makeText(context, "请自行前往目标平台完成打卡，完成后回本应用确认", android.widget.Toast.LENGTH_LONG).show()
                        return
                    }
                    val intent = SettingsRepository.createLaunchIntent(context, target)
                    if (intent != null) {
                        val name = SettingsRepository.resolveShortPlatformName(context, target)
                        SignPlatformLaunchTracker.recordSpotCheck(spotCheckId, name)
                        spotCheckLaunchCtx = SignPlatformLaunchTracker.lastSpotCheckLaunch
                        runCatching { context.startActivity(intent) }.onFailure {
                            android.widget.Toast.makeText(context, "无法打开所选平台，请在设置中重新选择", android.widget.Toast.LENGTH_LONG).show()
                        }
                    } else {
                        android.widget.Toast.makeText(context, "打卡平台未安装或无法打开，请在设置中重新选择", android.widget.Toast.LENGTH_LONG).show()
                    }
                }

                fun launchSelectedPlatform(periodIndex: Int) {
                    if (uiState.checkInRuleConfig.resolvedMode() != CheckInRuleMode.FIXED) {
                        val rec = uiState.manualSignRecords.firstOrNull { it.periodIndex == periodIndex }
                        val nowMs = System.currentTimeMillis()
                        if (rec != null && !rec.completed) {
                            val unlockAt = rec.earliestAllowedSignMillis
                            if ((unlockAt != null && nowMs < unlockAt) || rec.waitingPreviousName != null || rec.impossibleToday) {
                                viewModel.requestManualSign(periodIndex)
                                return
                            }
                            if (uiState.checkInRuleConfig.resolvedMode() == CheckInRuleMode.PERIOD_INTERVAL &&
                                periodIndex > 0 && uiState.checkInRuleConfig.effectiveMinIntervalMinutes() > 0
                            ) {
                                val baseStart = LocalTime.of(rec.baseStartHour, rec.baseStartMinute)
                                if (LocalTime.now().isBefore(baseStart)) {
                                    viewModel.requestManualSign(periodIndex)
                                    return
                                }
                            }
                        }
                    }
                    val target = uiState.signAppTarget
                    if (SettingsRepository.isManualOnly(target)) {
                        SignPlatformLaunchTracker.record(periodIndex, "官方平台")
                        externalLaunchCtx = SignPlatformLaunchTracker.lastLaunch
                        android.widget.Toast.makeText(context, "请自行前往当地官方平台打卡，完成后回本应用确认", android.widget.Toast.LENGTH_LONG).show()
                        return
                    }
                    val intent = SettingsRepository.createLaunchIntent(context, target)
                    if (intent != null) {
                        val name = SettingsRepository.resolveShortPlatformName(context, target)
                        SignPlatformLaunchTracker.record(periodIndex, name)
                        externalLaunchCtx = SignPlatformLaunchTracker.lastLaunch
                        runCatching { context.startActivity(intent) }.onFailure {
                            android.widget.Toast.makeText(context, "无法打开所选打卡平台，请在设置中重新选择", android.widget.Toast.LENGTH_LONG).show()
                        }
                    } else {
                        android.widget.Toast.makeText(context, "打卡平台未安装或无法打开，请在设置中重新选择", android.widget.Toast.LENGTH_LONG).show()
                    }
                }

                val lifecycleOwner = this@MainActivity
                DisposableEffect(lifecycleOwner) {
                    val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                        if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                            val snap = ReminderCapability.detect(context)
                            capabilitySnapshot = snap
                            capabilitySummary = snap.summary
                            missingPermissions = ReminderCapability.missingPermissions(snap)
                            remindersEnabled = ReminderRuntime.isEnabled(context)
                            backgroundEnhancementEnabled = ReminderRuntime.isBackgroundEnhancementEnabled(context)
                            alarmVolumePercent = readAlarmVolumePercent(context)
                            isPowerSaveMode = readPowerSaveMode(context)
                            externalLaunchCtx = SignPlatformLaunchTracker.lastLaunch
                            spotCheckLaunchCtx = SignPlatformLaunchTracker.lastSpotCheckLaunch
                            spotCheckListenerGranted = SpotCheckManager.isNotificationListenerEnabled(context)
                            spotCheckSmsGranted = SpotCheckManager.isSmsPermissionGranted(context)
                            xiaomiServiceSmsState = SpotCheckManager.getXiaomiServiceSmsState(context)
                            viewModel.refreshOnResume()
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                }
                if (remindersEnabled && missingPermissions.isNotEmpty() && !permissionSetupDismissed && permissionRequest == null) {
                    AlertDialog(
                        onDismissRequest = { permissionSetupDismissed = true },
                        title = { Text("到点弹窗尚未配置完成") },
                        text = { Column {
                            Text("以下权限或电池设置尚未完成，到时间可能无法弹窗。请逐项设置，返回后会自动检查并恢复调度。")
                            missingPermissions.forEach { permission ->
                                TextButton(onClick = { permissionRequest = permission }) { Text("开启$permission") }
                            }
                        } },
                        confirmButton = { TextButton(onClick = { permissionSetupDismissed = true }) { Text("稍后配置") } }
                    )
                }
                permissionRequest?.let { permission ->
                    val explanation = when (permission) {
                        "通知" -> "允许显示提醒通知和停止按钮。拒绝后通知可能不可见。"
                        "精确闹钟" -> "用于按设定时间提醒；未开启时定时提醒可能延迟。"
                        "全屏提醒" -> "允许锁屏时显示提醒页面，仍受系统后台限制。"
                        "悬浮窗" -> "提醒页面无法打开时显示小窗，可在小窗停止响铃。"
                        "电池优化" -> "在电池优化列表中切换为全部应用，找到打卡提醒并选择不优化。也可在应用信息 → 电池中选择不受限制。三星手机还需确认本应用不在休眠或深度休眠应用列表中。否则息屏时闹钟可能被拦截；解除限制会增加后台耗电。"
                        else -> "启用后台保活和系统账号同步，会增加后台运行与耗电；这是可选功能。"
                    }
                    AlertDialog(
                        onDismissRequest = { permissionRequest = null },
                        title = { Text(if (permission == "电池优化") "关闭电池优化限制" else "开启$permission") },
                        text = { Text(explanation) },
                        confirmButton = { TextButton(onClick = {
                            permissionRequest = null
                            when (permission) {
                                "通知" -> requestNotificationPermission()
                                "精确闹钟" -> ExactAlarmScheduler.getExactAlarmSettingsIntent(context)?.let { openPermissionSettings(it) }
                                "全屏提醒" -> requestFullScreenIntentPermission()
                                "悬浮窗" -> openPermissionSettings(AlarmService.getOverlayPermissionIntent(context))
                                "电池优化" -> openPermissionSettings(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                                else -> {
                                    ReminderRuntime.setBackgroundEnhancementEnabled(context, true)
                                    backgroundEnhancementEnabled = true
                                    startKeepAliveService()
                                    setupAccountSync()
                                }
                            }
                        }) { Text(if (permission == "电池优化") "去设置" else "开启") } },
                        dismissButton = { TextButton(onClick = { permissionRequest = null }) { Text(if (permission == "电池优化") "稍后设置" else "暂不开启") } }
                    )
                }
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
                        if (testCountdown == 0 && ReminderRuntime.isEnabled(context)) {
                            // 倒计时结束，触发提醒
                            AlarmService.startAlarm(context)
                        }
                    }
                }

                // 验证码对话框
                if (uiState.showCaptcha && uiState.captchaPeriodIndex >= 0) {
                    val resolvedName = uiState.manualSignRecords
                        .firstOrNull { it.periodIndex == uiState.captchaPeriodIndex }?.periodName
                        ?: uiState.timePeriods.firstOrNull { it.index == uiState.captchaPeriodIndex }?.name
                        ?: ""
                    val isIntervalMode = uiState.checkInRuleConfig.resolvedMode() != CheckInRuleMode.FIXED
                    CaptchaDialog(
                        periodName = resolvedName,
                        enableActualTimePicker = isIntervalMode,
                        backdateBeforeMillis = uiState.captchaBackdateBeforeMillis,
                        onConfirm = {
                            viewModel.confirmManualSign(uiState.captchaPeriodIndex)
                        },
                        onConfirmWithTime = { _, customTs ->
                            viewModel.confirmManualSign(uiState.captchaPeriodIndex, customTs)
                        },
                        onDismiss = { viewModel.cancelCaptcha() },
                        isSubmitting = uiState.isSubmittingSign
                    )
                }

                // 温馨提示确认对话框（若还没打可直接跳去所选官方打卡平台）
                if (uiState.showPreSignConfirm && uiState.preSignPeriodIndex >= 0) {
                    val idx = uiState.preSignPeriodIndex
                    val target = uiState.signAppTarget
                    val isManualOnly = SettingsRepository.isManualOnly(target)
                    val isIntervalMode = uiState.checkInRuleConfig.resolvedMode() != CheckInRuleMode.FIXED
                    AlertDialog(
                        onDismissRequest = { viewModel.cancelPreSign() },
                        title = { Text("温馨提示") },
                        text = {
                            Text(
                                if (isIntervalMode) {
                                    "确认已经去当地官方平台完成真实打卡了吗？\n（下一步可选填实际刷脸时间，系统将据此精准起算下次间隔）"
                                } else {
                                    "确认已经去当地官方平台完成真实打卡了吗？"
                                }
                            )
                        },
                        confirmButton = {
                            Button(onClick = { viewModel.confirmPreSign() }) {
                                Text("已经打卡")
                            }
                        },
                        dismissButton = {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (!isManualOnly) {
                                    TextButton(onClick = {
                                        viewModel.cancelPreSign()
                                        launchSelectedPlatform(idx)
                                    }) {
                                        Text("去打卡")
                                    }
                                }
                                OutlinedButton(onClick = { viewModel.cancelPreSign() }) {
                                    Text("没有打卡")
                                }
                            }
                        }
                    )
                }

                // 未满最短间隔防误打拦截弹窗
                uiState.cooldownGuardInfo?.let { info ->
                    val gapText = CheckInRuleEngine.formatDurationShort(info.requiredMinutes)
                    val prevTimeText = CheckInRuleEngine.formatMillisHm(info.previousSignMillis)
                    val unlockTimeText = CheckInRuleEngine.formatMillisHm(info.unlockAtMillis)
                    val remainMinutes = ((info.unlockAtMillis - System.currentTimeMillis() + 59_999L) / 60_000L)
                        .coerceAtLeast(1L).toInt()
                    val remainText = CheckInRuleEngine.formatDurationShort(remainMinutes)
                    AlertDialog(
                        onDismissRequest = { viewModel.dismissCooldownGuard() },
                        title = { Text("未满 $gapText 间隔，请勿早打") },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = "上次打卡记录：$prevTimeText\n「${info.slotName}」最早可打：$unlockTimeText（还需约 $remainText）",
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = "未满规定间隔提前在官方平台打卡可能被判定无效。系统将在 $unlockTimeText 准时响铃提醒您。",
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = "💡 若上次在官方平台实际刷脸时间比 $prevTimeText 更早，可点下方「校准上次时间」修正。",
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        },
                        confirmButton = {
                            Button(onClick = { viewModel.dismissCooldownGuard() }) {
                                Text("知道了，到点提醒我")
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { viewModel.openCalibrateSignTime(info.previousSlotIndex) }) {
                                Text("校准上次时间")
                            }
                        }
                    )
                }

                // 限时打卡完成二次确认 + 算术验证码弹窗（保持低调中性文案，不外露敏感字样）
                if (uiState.showSpotCheckPreConfirm && uiState.activeSpotCheck != null) {
                    val activeSpot = uiState.activeSpotCheck!!
                    val target = uiState.signAppTarget
                    val isManualOnly = SettingsRepository.isManualOnly(target)
                    AlertDialog(
                        onDismissRequest = { viewModel.cancelSpotCheckConfirm() },
                        title = { Text("确认已完成本次打卡？") },
                        text = {
                            Text("请确认您已在目标平台完成本次限时打卡。确认后将停止本次后续重复提醒。")
                        },
                        confirmButton = {
                            Button(onClick = { viewModel.proceedSpotCheckToCaptcha() }) {
                                Text("已完成")
                            }
                        },
                        dismissButton = {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (!isManualOnly) {
                                    TextButton(onClick = {
                                        viewModel.cancelSpotCheckConfirm()
                                        launchPlatformForSpotCheck(activeSpot.id)
                                    }) {
                                        Text("去打卡")
                                    }
                                }
                                OutlinedButton(onClick = { viewModel.cancelSpotCheckConfirm() }) {
                                    Text("还没做")
                                }
                            }
                        }
                    )
                }

                if (uiState.showSpotCheckCaptcha && uiState.activeSpotCheck != null) {
                    CaptchaDialog(
                        periodName = "限时打卡",
                        enableActualTimePicker = false,
                        onConfirm = {
                            viewModel.confirmSpotCheckCompleted()
                            spotCheckLaunchCtx = null
                            android.widget.Toast.makeText(context, "已确认完成，后续提醒已解除", android.widget.Toast.LENGTH_SHORT).show()
                        },
                        onConfirmWithTime = { _, _ ->
                            viewModel.confirmSpotCheckCompleted()
                            spotCheckLaunchCtx = null
                            android.widget.Toast.makeText(context, "已确认完成，后续提醒已解除", android.widget.Toast.LENGTH_SHORT).show()
                        },
                        onDismiss = { viewModel.cancelSpotCheckConfirm() },
                        isSubmitting = false
                    )
                }

                // 校准已完成打卡时间弹窗
                uiState.calibratingRecord?.let { rec ->
                    CalibrateSignTimeDialog(
                        record = rec,
                        onConfirm = { newMillis ->
                            viewModel.confirmCalibrateSignTime(rec.periodIndex, newMillis)
                        },
                        onDismiss = { viewModel.dismissCalibrateSignTime() }
                    )
                }

                // 编辑时间段对话框（带冲突校验）
                uiState.editingPeriod?.let { period ->
                    EditPeriodDialog(
                        period = period,
                        allPeriods = uiState.timePeriods,
                        onConfirm = { newPeriod ->
                            viewModel.savePeriod(newPeriod)
                        },
                        onDismiss = { viewModel.cancelEditPeriod() }
                    )
                }

                // 防漏体检与 10 秒响铃自测弹窗
                if (showDiagnosticsDialog) {
                    AlertDialog(
                        onDismissRequest = { showDiagnosticsDialog = false },
                        title = { Text("防漏体检与诊断自测") },
                        text = {
                            Column(
                                modifier = Modifier
                                    .heightIn(max = 500.dp)
                                    .verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Button(
                                    onClick = {
                                        testCountdown = if (testCountdown > 0) 0 else 10
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                    enabled = remindersEnabled
                                ) {
                                    Text(if (testCountdown > 0) "${testCountdown}秒后提醒（点击取消）" else "开始 10 秒测试提醒")
                                }
                                DiagnosticsCard()
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = { showDiagnosticsDialog = false }) { Text("关闭") }
                        }
                    )
                }

                // 纯本地近 30 天打卡记录弹窗
                if (showHistoryDialog) {
                    val todayStr = LocalDate.now().toString()
                    AlertDialog(
                        onDismissRequest = { showHistoryDialog = false },
                        title = { Text("近 30 天打卡记录") },
                        text = {
                            Column(
                                modifier = Modifier
                                    .heightIn(max = 480.dp)
                                    .verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    "仅保存在本机最近 30 天，不上传任何服务器，方便随时自查核对。",
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (uiState.signHistory.isEmpty()) {
                                    Text("暂无打卡记录", fontSize = 13.sp)
                                } else {
                                    uiState.signHistory.forEach { day ->
                                        Card(
                                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Column(
                                                modifier = Modifier.padding(12.dp),
                                                verticalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Text(
                                                        if (day.date == todayStr) "${day.date}（今天）" else day.date,
                                                        fontWeight = FontWeight.Bold,
                                                        fontSize = 14.sp
                                                    )
                                                    Text(
                                                        "${day.completedCount}/${day.totalCount}",
                                                        fontWeight = FontWeight.Bold,
                                                        fontSize = 13.sp,
                                                        color = if (day.isAllCompleted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                                                    )
                                                }
                                                HorizontalDivider()
                                                day.items.forEach { item ->
                                                    Row(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        horizontalArrangement = Arrangement.SpaceBetween
                                                    ) {
                                                        Text("${item.periodName} (${item.timeRange})", fontSize = 12.sp)
                                                        if (item.completed && item.signTime != null) {
                                                            val tStr = java.time.Instant.ofEpochMilli(item.signTime)
                                                                .atZone(java.time.ZoneId.systemDefault())
                                                                .toLocalTime()
                                                                .format(DateTimeFormatter.ofPattern("HH:mm:ss"))
                                                            Text("✓ $tStr", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                                                        } else {
                                                            Text(
                                                                if (day.date == todayStr) "待确认" else "未记录",
                                                                fontSize = 12.sp,
                                                                color = if (day.date == todayStr) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = { showHistoryDialog = false }) { Text("关闭") }
                        }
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

                // 启动发现新版本在线更新弹窗（对齐笔记 App 体验）
                val startupUpdate = updateState.availableUpdate
                if (updateState.showStartupPrompt && startupUpdate != null) {
                    AlertDialog(
                        onDismissRequest = {
                            if (!startupUpdate.mandatory) viewModel.dismissStartupUpdatePrompt()
                        },
                        title = { Text("发现新版本 v${startupUpdate.versionName}") },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(
                                    text = startupUpdate.notes.ifBlank { "新版本已准备就绪，建议更新以获取最新防漏提醒能力。" },
                                    fontSize = 13.sp,
                                    lineHeight = 20.sp
                                )
                                Text(
                                    text = "版本号 Build ${startupUpdate.versionCode} · 大小 ${AppUpdateManager.formatBytes(startupUpdate.sizeBytes)}",
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (updateState.phase == UpdatePhase.DOWNLOADING || updateState.phase == UpdatePhase.VERIFYING) {
                                    val p = updateState.progress
                                    if (p != null && updateState.phase == UpdatePhase.DOWNLOADING) {
                                        LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                                    } else {
                                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                    }
                                    Text(
                                        text = updateState.statusMessage,
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                } else if (updateState.phase == UpdatePhase.READY_TO_INSTALL) {
                                    Text(
                                        text = "已下载并校验 SHA-256 与签名，点击“立即安装”即可覆盖升级。",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                } else if (updateState.phase == UpdatePhase.ERROR && !updateState.errorMessage.isNullOrBlank()) {
                                    Text(
                                        text = updateState.errorMessage!!,
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        },
                        dismissButton = {
                            if (!startupUpdate.mandatory) {
                                TextButton(onClick = { viewModel.dismissStartupUpdatePrompt() }) {
                                    Text(
                                        if (updateState.phase == UpdatePhase.DOWNLOADING || updateState.phase == UpdatePhase.VERIFYING) {
                                            "后台下载"
                                        } else {
                                            "稍后"
                                        }
                                    )
                                }
                            }
                        },
                        confirmButton = {
                            when (updateState.phase) {
                                UpdatePhase.READY_TO_INSTALL -> {
                                    Button(onClick = { handleInstallUpdate() }) {
                                        Text("立即安装")
                                    }
                                }
                                UpdatePhase.DOWNLOADING, UpdatePhase.VERIFYING -> {
                                    Button(onClick = {}, enabled = false) {
                                        Text(if (updateState.phase == UpdatePhase.VERIFYING) "校验中…" else "下载中…")
                                    }
                                }
                                else -> {
                                    Button(onClick = { viewModel.downloadAvailableUpdate() }) {
                                        Text(if (updateState.phase == UpdatePhase.ERROR) "重试下载" else "下载更新")
                                    }
                                }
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
                                icon = {
                                    BadgedBox(
                                        badge = {
                                            if (updateState.availableUpdate != null) {
                                                Badge()
                                            }
                                        }
                                    ) {
                                        Icon(Icons.Default.Settings, contentDescription = "设置")
                                    }
                                },
                                label = { Text("设置") }
                            )
                        }
                    }
                ) { innerPadding ->
                    when (selectedTab) {
                        0 -> {
                            val manualCompletedCount = uiState.manualSignRecords.count { it.completed }
                            val displayPeriods = if (uiState.timePeriods.isNotEmpty()) {
                                uiState.timePeriods
                            } else {
                                com.dakareminder.app.data.TimePeriodSettings.DEFAULT_PERIODS
                            }
                            val totalTargetCount = if (uiState.manualSignRecords.isNotEmpty()) {
                                uiState.manualSignRecords.size
                            } else {
                                CheckInRuleEngine.getBaseSlots(uiState.checkInRuleConfig, displayPeriods).size
                            }
                            val allCompletedToday = totalTargetCount > 0 && manualCompletedCount >= totalTargetCount
                            var currentTime by remember { mutableStateOf(LocalTime.now()) }
                            var currentDayStr by remember { mutableStateOf(LocalDate.now().toString()) }
                            var nowEpochMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }

                            // 每秒更新时间，并在整分切换（如 12:00:00 极限截止 / 满间隔解锁）及跨午夜时即时刷新槽位状态
                            LaunchedEffect(Unit) {
                                var lastMinuteKey = currentTime.hour * 60 + currentTime.minute
                                while (true) {
                                    kotlinx.coroutines.delay(1000)
                                    nowEpochMillis = System.currentTimeMillis()
                                    val nowLocal = LocalTime.now()
                                    currentTime = nowLocal
                                    val todayNow = LocalDate.now().toString()
                                    val minuteKey = nowLocal.hour * 60 + nowLocal.minute
                                    if (todayNow != currentDayStr) {
                                        currentDayStr = todayNow
                                        lastMinuteKey = minuteKey
                                        viewModel.refreshOnResume()
                                    } else if (minuteKey != lastMinuteKey) {
                                        lastMinuteKey = minuteKey
                                        viewModel.refreshOnResume()
                                    }
                                }
                            }

                            val nowDt = LocalDateTime.now()
                            val upcomingSchedules = remember(uiState.tempReminders, currentDayStr) {
                                val horizon = nowDt.plusDays(7)
                                uiState.tempReminders.filter { rem ->
                                    if (rem.state == TemporaryReminder.STATE_COMPLETED || rem.state == TemporaryReminder.STATE_MISSED) {
                                        return@filter false
                                    }
                                    if (rem.isAlerting() || rem.isSnoozed()) return@filter true
                                    val evt = runCatching { LocalDateTime.parse(rem.dateTime) }.getOrNull() ?: return@filter false
                                    !evt.isBefore(nowDt.minusHours(1)) && !evt.isAfter(horizon)
                                }.sortedBy { it.dateTime }
                            }

                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(innerPadding)
                                    .verticalScroll(rememberScrollState())
                                    .padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                // 1. 顶部标题与时钟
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
                                            text = "每${uiState.checkIntervalMinutes}分钟防漏检查 · 纯本地存储",
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }

                                    Column(horizontalAlignment = Alignment.End) {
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
                                        if (!allCompletedToday) {
                                            val signMap = uiState.manualSignRecords
                                                .filter { it.completed && it.signTime != null }
                                                .associate { it.periodStableId to it.signTime!! }
                                            val resolvedSlots = CheckInRuleEngine.resolveTodaySlots(
                                                config = uiState.checkInRuleConfig,
                                                configuredPeriods = displayPeriods,
                                                completedSignTimesByStableId = signMap,
                                                today = LocalDate.now(),
                                                nowMillis = System.currentTimeMillis()
                                            )
                                            val effectivePeriods = resolvedSlots
                                                .filter { !it.impossibleToday && !it.missedWindow }
                                                .map { slot ->
                                                    SignChecker.TimePeriod(
                                                        stableId = slot.stableId,
                                                        name = slot.name,
                                                        startHour = slot.effectiveStartHour,
                                                        startMinute = slot.effectiveStartMinute,
                                                        endHour = slot.effectiveEndHour,
                                                        endMinute = slot.effectiveEndMinute,
                                                        signIndex = slot.index,
                                                        exactStartTriggerMillis = slot.exactStartTriggerMillis,
                                                        latestDeadlineMillis = slot.latestDeadlineMillis,
                                                        fullTargetSurvivalMillis = slot.fullTargetSurvivalMillis,
                                                        survivalDeadlineMillis = slot.survivalDeadlineMillis,
                                                        earliestAllowedSignMillis = slot.earliestAllowedSignMillis,
                                                        missedWindow = slot.missedWindow,
                                                        waitingPreviousSlotName = slot.waitingPreviousSlotName
                                                    )
                                                }
                                            val maxIndex = (effectivePeriods.maxOfOrNull { it.signIndex } ?: 0).coerceAtLeast(0)
                                            val completedFlags = BooleanArray(maxIndex + 1) { idx ->
                                                uiState.manualSignRecords
                                                    .firstOrNull { it.periodIndex == idx }?.completed == true
                                            }
                                            val nextReminderTime = ReminderCountdown.calculateNextReminderText(
                                                currentTime = currentTime,
                                                allCount = totalTargetCount,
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

                                // 快捷状态行：防漏体检状态徽标 + 近30天打卡记录
                                val hasRisk = !remindersEnabled || missingPermissions.isNotEmpty() || alarmVolumePercent < 15 || isPowerSaveMode
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    AssistChip(
                                        onClick = { showDiagnosticsDialog = true },
                                        label = {
                                            Text(
                                                when {
                                                    !remindersEnabled -> "提醒已关闭"
                                                    hasRisk -> "防漏 ${capabilitySnapshot.level} · 有风险"
                                                    else -> "防漏 ${capabilitySnapshot.level} · 守护中"
                                                },
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = if (hasRisk) Icons.Default.Warning else Icons.Default.CheckCircle,
                                                contentDescription = null,
                                                tint = if (hasRisk) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    )
                                    AssistChip(
                                        onClick = { showHistoryDialog = true },
                                        label = { Text("近30天记录", fontSize = 12.sp, fontWeight = FontWeight.SemiBold) },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = Icons.Default.DateRange,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    )
                                }

                                // 2a. 置顶最高优先级：突击核查短信待办倒计时卡（收到 1068 核查短信未确认前始终醒目置顶）
                                val spotRet = spotCheckLaunchCtx
                                val activeSpot = uiState.activeSpotCheck
                                if (spotRet != null &&
                                    activeSpot != null &&
                                    activeSpot.id == spotRet.spotCheckId &&
                                    (nowEpochMillis - spotRet.launchedAtMillis) <= 1800_000L
                                ) {
                                    val isDarkBanner = androidx.compose.foundation.isSystemInDarkTheme()
                                    val bannerBg = if (isDarkBanner) androidx.compose.ui.graphics.Color(0xFF3B2106) else androidx.compose.ui.graphics.Color(0xFFFEF3C7)
                                    val bannerText = if (isDarkBanner) androidx.compose.ui.graphics.Color(0xFFFEF3C7) else androidx.compose.ui.graphics.Color(0xFF78350F)
                                    Card(
                                        colors = CardDefaults.cardColors(containerColor = bannerBg),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text("刚从「${spotRet.platformName}」返回", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = bannerText)
                                                Text("已完成本次限时打卡？确认后停止后续提醒", fontSize = 11.sp, color = bannerText.copy(alpha = 0.88f))
                                            }
                                            Button(
                                                onClick = { viewModel.requestCompleteSpotCheck() },
                                                colors = ButtonDefaults.buttonColors(
                                                    containerColor = androidx.compose.ui.graphics.Color(0xFFD97706),
                                                    contentColor = androidx.compose.ui.graphics.Color.White
                                                )
                                            ) {
                                                Text("确认完成", fontSize = 12.sp)
                                            }
                                            IconButton(onClick = {
                                                SignPlatformLaunchTracker.clearSpotCheck()
                                                spotCheckLaunchCtx = null
                                            }) {
                                                Icon(Icons.Default.Close, contentDescription = "关闭", tint = bannerText, modifier = Modifier.size(16.dp))
                                            }
                                        }
                                    }
                                }

                                if (activeSpot != null) {
                                    ActiveSpotCheckHomeCard(
                                        task = activeSpot,
                                        nowMillis = nowEpochMillis,
                                        signAppTarget = uiState.signAppTarget,
                                        chaseIntervalMinutes = uiState.spotCheckConfig.chaseIntervalMinutes,
                                        onLaunchPlatform = { launchPlatformForSpotCheck(activeSpot.id) },
                                        onConfirmComplete = { viewModel.requestCompleteSpotCheck() },
                                        onDismissTestOrExpired = {
                                            viewModel.dismissSpotCheckTask()
                                            spotCheckLaunchCtx = null
                                        }
                                    )
                                } else if (remindersEnabled && uiState.spotCheckConfig.enabled && !spotSetupBannerDismissed) {
                                    SpotCheckSetupBanner(
                                        notificationListenerGranted = spotCheckListenerGranted,
                                        smsPermissionGranted = spotCheckSmsGranted,
                                        xiaomiServiceSmsState = xiaomiServiceSmsState,
                                        onRequestNotificationListener = {
                                            openPermissionSettings(SpotCheckManager.createNotificationListenerSettingsIntent(context))
                                        },
                                        onRequestSmsPermission = {
                                            smsPermissionLauncher.launch(
                                                arrayOf(
                                                    android.Manifest.permission.RECEIVE_SMS,
                                                    android.Manifest.permission.READ_SMS
                                                )
                                            )
                                        },
                                        onOpenXiaomiServiceSms = {
                                            SpotCheckManager.openXiaomiPermissionEditor(context)
                                        },
                                        onDismissSession = { spotSetupBannerDismissed = true }
                                    )
                                }

                                // 2b. 外部平台返回确认承接条（10 分钟内切回且未完成时显示）
                                val retCtx = externalLaunchCtx
                                if (retCtx != null &&
                                    (System.currentTimeMillis() - retCtx.launchedAtMillis) <= 600_000L &&
                                    uiState.manualSignRecords.firstOrNull { it.periodIndex == retCtx.periodIndex }?.completed != true
                                ) {
                                    val periodName = uiState.manualSignRecords
                                        .firstOrNull { it.periodIndex == retCtx.periodIndex }?.periodName
                                        ?: displayPeriods.firstOrNull { it.index == retCtx.periodIndex }?.name
                                        ?: "当前时段"
                                    Card(
                                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text("刚从「${retCtx.platformName}」返回", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                                Text("已完成「$periodName」官方打卡？立即验证确认", fontSize = 11.sp)
                                            }
                                            Button(onClick = { viewModel.requestManualSign(retCtx.periodIndex) }) {
                                                Text("去确认", fontSize = 12.sp)
                                            }
                                            IconButton(onClick = {
                                                SignPlatformLaunchTracker.clear()
                                                externalLaunchCtx = null
                                            }) {
                                                Icon(Icons.Default.Close, contentDescription = "关闭", modifier = Modifier.size(16.dp))
                                            }
                                        }
                                    }
                                }

                                // 3. 动态真机风险预警区（全正常时隐藏）
                                if (remindersEnabled && alarmVolumePercent < 15) {
                                    Card(
                                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(Modifier.padding(12.dp)) {
                                            Text(
                                                "闹钟音量过低（当前 ${alarmVolumePercent}%）",
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.onErrorContainer
                                            )
                                            Text(
                                                "请调高手机「闹钟音量」，避免到点听不到强提醒铃声。",
                                                fontSize = 11.sp,
                                                color = MaterialTheme.colorScheme.onErrorContainer
                                            )
                                        }
                                    }
                                }

                                if (remindersEnabled && isPowerSaveMode) {
                                    Card(
                                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(Modifier.padding(12.dp)) {
                                            Text(
                                                "已开启系统「省电模式」",
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.onTertiaryContainer
                                            )
                                            Text(
                                                "省电模式可能限制后台保活与家属通知发送，建议关闭。",
                                                fontSize = 11.sp,
                                                color = MaterialTheme.colorScheme.onTertiaryContainer
                                            )
                                        }
                                    }
                                }

                                if (remindersEnabled && missingPermissions.isNotEmpty()) {
                                    Card(
                                        onClick = { permissionSetupDismissed = false },
                                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    "防漏权限待完善：${missingPermissions.joinToString("、")}",
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = MaterialTheme.colorScheme.onErrorContainer
                                                )
                                                Text(
                                                    "点击立即配置，保障锁屏与后台准时弹窗",
                                                    fontSize = 11.sp,
                                                    color = MaterialTheme.colorScheme.onErrorContainer
                                                )
                                            }
                                            Icon(Icons.Default.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer)
                                        }
                                    }
                                }

                                if (allCompletedToday) {
                                    Card(
                                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                                        ) {
                                            Icon(
                                                Icons.Default.CheckCircle,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(28.dp)
                                            )
                                            Column {
                                                val tomorrowFirstStart = CheckInRuleEngine.getBaseSlots(uiState.checkInRuleConfig, displayPeriods)
                                                    .firstOrNull()
                                                    ?.let { String.format("%02d:%02d", it.baseStartHour, it.baseStartMinute) }
                                                    ?: displayPeriods.first().getStartTime()
                                                Text(
                                                    "今日 $manualCompletedCount/$totalTargetCount 次打卡已全部确认",
                                                    fontSize = 15.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                                )
                                                Text(
                                                    "明日 $tomorrowFirstStart 继续准时守护，放心休息",
                                                    fontSize = 12.sp,
                                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                                )
                                            }
                                        }
                                    }
                                }

                                // 4. 今日打卡主卡（去掉重复的 ReminderRulesCard，合并直达平台与确认）
                                ManualSignSection(
                                    records = uiState.manualSignRecords,
                                    totalCount = manualCompletedCount,
                                    currentTime = currentTime,
                                    signAppTarget = uiState.signAppTarget,
                                    ruleConfig = uiState.checkInRuleConfig,
                                    onSignRequest = { periodIndex ->
                                        viewModel.requestManualSign(periodIndex)
                                    },
                                    onLaunchPlatform = { periodIndex ->
                                        launchSelectedPlatform(periodIndex)
                                    },
                                    onCalibrateTime = { periodIndex ->
                                        viewModel.openCalibrateSignTime(periodIndex)
                                    }
                                )

                                // 5. 近期日程卡片（首页直接露出 7 天内的电话报告/实地报到等高后果日程）
                                Card(modifier = Modifier.fillMaxWidth()) {
                                    Column(
                                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text("近期日程（7天内）", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                                            TextButton(
                                                onClick = { selectedTab = 1 },
                                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                                            ) {
                                                Text("管理全部", fontSize = 12.sp)
                                            }
                                        }
                                        if (upcomingSchedules.isEmpty()) {
                                            Text(
                                                "未来 7 天暂无待办日程（如电话报告、实地报到），可在设置中新增。",
                                                fontSize = 12.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        } else {
                                            upcomingSchedules.take(4).forEach { item ->
                                                val evt = runCatching { LocalDateTime.parse(item.dateTime) }.getOrNull()
                                                val isTodayItem = evt?.toLocalDate()?.toString() == currentDayStr
                                                Card(
                                                    colors = CardDefaults.cardColors(
                                                        containerColor = if (isTodayItem || item.isAlerting())
                                                            MaterialTheme.colorScheme.tertiaryContainer
                                                        else MaterialTheme.colorScheme.surfaceVariant
                                                    ),
                                                    modifier = Modifier.fillMaxWidth()
                                                ) {
                                                    Row(
                                                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                                    ) {
                                                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                            Text(
                                                                if (isTodayItem) "${item.title}（今天）" else item.title,
                                                                fontSize = 14.sp,
                                                                fontWeight = FontWeight.Bold
                                                            )
                                                            if (evt != null) {
                                                                Text(
                                                                    "${evt.format(DateTimeFormatter.ofPattern("MM-dd HH:mm"))} · ${item.getDisplayRepeatText()} · 提前${item.advanceMinutes}分",
                                                                    fontSize = 11.sp,
                                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                                )
                                                            }
                                                            if (item.location.isNotBlank()) {
                                                                Text("地点：${item.location}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                            }
                                                        }
                                                        OutlinedButton(onClick = { viewModel.completeTempReminder(item.id) }) {
                                                            Text(if (item.isWeekly()) "完成本次" else "完成", fontSize = 12.sp)
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }

                                // 6. 若正在进行 10 秒测试，首页直接显示可取消倒计时条
                                if (testCountdown > 0) {
                                    Button(
                                        onClick = { testCountdown = 0 },
                                        modifier = Modifier.fillMaxWidth().height(50.dp),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                            contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                                        )
                                    ) {
                                        Text("${testCountdown}秒后提醒（点击取消测试）", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                }

                                // 7. 底部轻量防漏体检与 10 秒测试入口（点开可看完整 27 项诊断 + 6 项自测）
                                Card(
                                    onClick = { showDiagnosticsDialog = true },
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            Icons.Default.Notifications,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(20.dp)
                                        )
                                        Spacer(modifier = Modifier.padding(horizontal = 5.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text("防漏体检与 10 秒响铃测试", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                            Text("查看 27 项运行诊断、精确闹钟队列与强提醒自测", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        Icon(Icons.Default.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                        1 -> SettingsScreen(
                            backgroundEnhancementEnabled = backgroundEnhancementEnabled,
                            onToggleBackgroundEnhancement = { enabled ->
                                if (enabled) permissionRequest = "后台增强" else {
                                    ReminderRuntime.setBackgroundEnhancementEnabled(context, false)
                                    backgroundEnhancementEnabled = false
                                }
                            },
                            remindersEnabled = remindersEnabled,
                            capabilitySummary = capabilitySummary,
                            capabilitySnapshot = capabilitySnapshot,
                            onToggleReminders = { enabled ->
                                remindersEnabled = enabled
                                if (enabled) {
                                    ReminderRuntime.setEnabled(context, true)
                                    if (ReminderRuntime.isBackgroundEnhancementEnabled(context)) {
                                        startKeepAliveService()
                                        setupAccountSync()
                                    }
                                    startPeriodicWork()
                                    scheduleExactAlarms()
                                    lifecycleScope.launch { TemporaryReminderStore(context).rescheduleAll() }
                                } else {
                                    testCountdown = 0
                                    ReminderRuntime.stop(context)
                                    backgroundEnhancementEnabled = ReminderRuntime.isBackgroundEnhancementEnabled(context)
                                }
                            },
                            onRequestPermission = { permissionRequest = it },
                            checkIntervalMinutes = uiState.checkIntervalMinutes,
                            onSaveCheckIntervalMinutes = { minutes ->
                                viewModel.saveCheckIntervalMinutes(minutes)
                            },
                            checkInRuleConfig = uiState.checkInRuleConfig,
                            onSaveCheckInRuleConfig = { cfg, autoWide ->
                                viewModel.saveCheckInRuleConfig(cfg, autoWide)
                            },
                            onApplyWidePeriodsPreset = {
                                viewModel.applyWideThreePeriodsPreset()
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
                            lastGuardianPushSummary = uiState.lastGuardianPushSummary,
                            isTestingGuardian = uiState.isTestingGuardian,
                            alarmSoundName = uiState.alarmSoundName,
                            alarmSoundUri = uiState.alarmSoundUri,
                            onToggleGuardian = { viewModel.setGuardianEnabled(it) },
                            onSaveGuardianSendKey = { viewModel.saveGuardianSendKey(it) },
                            onSaveGuardianName = { viewModel.saveGuardianName(it) },
                            onTestGuardian = { key, name -> viewModel.testGuardianNotification(key, name) },
                            onChooseAlarmSound = { alarmSoundLauncher.launch(arrayOf("audio/mpeg", "audio/*")) },
                            onClearAlarmSound = { viewModel.clearAlarmSound() },
                            spotCheckConfig = uiState.spotCheckConfig,
                            spotCheckNotificationListenerGranted = spotCheckListenerGranted,
                            spotCheckSmsGranted = spotCheckSmsGranted,
                            lastSpotCheckSummary = uiState.lastSpotCheckSummary,
                            onSaveSpotCheckConfig = { cfg -> viewModel.saveSpotCheckConfig(cfg) },
                            onRequestSpotCheckNotificationListener = {
                                openPermissionSettings(SpotCheckManager.createNotificationListenerSettingsIntent(context))
                            },
                            onRequestSpotCheckSmsPermission = {
                                if (SpotCheckManager.isSmsPermissionGranted(context)) {
                                    if (SpotCheckManager.isXiaomiDevice()) {
                                        SpotCheckManager.openXiaomiPermissionEditor(context)
                                    } else {
                                        openPermissionSettings(
                                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
                                        )
                                    }
                                } else {
                                    smsPermissionLauncher.launch(
                                        arrayOf(
                                            android.Manifest.permission.RECEIVE_SMS,
                                            android.Manifest.permission.READ_SMS
                                        )
                                    )
                                }
                            },
                            onSimulateSpotCheck = {
                                selectedTab = 0
                                viewModel.triggerSimulatedSpotCheck()
                            },
                            updateState = updateState,
                            onCheckUpdate = { viewModel.checkForUpdateManual() },
                            onDownloadUpdate = { viewModel.downloadAvailableUpdate() },
                            onInstallUpdate = { handleInstallUpdate() }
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
            runCatching { startForegroundService(serviceIntent) }.onFailure {
                DiagnosticsStore.recordAlarmDecision("后台增强启动失败: ${it.message}")
            }
        } else {
            startService(serviceIntent)
        }
        println("[MainActivity] 前台服务已启动")
    }

    private fun requestNotificationPermission() {
        println("[MainActivity] 请求通知权限，SDK: ${Build.VERSION.SDK_INT}")
        if (Build.VERSION.SDK_INT >= 33 && androidx.core.content.ContextCompat.checkSelfPermission(
                this, android.Manifest.permission.POST_NOTIFICATIONS
            ) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        } else {
            openPermissionSettings(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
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
                openPermissionSettings(intent)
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
                ExactAlarmScheduler.rescheduleAlarms(this@MainActivity)
                println("[MainActivity] 精确闹钟已调度")
            }
        }
    }

    override fun onResume() {
        super.onResume()
        recordCapabilitySnapshot()
        if (ReminderRuntime.isEnabled(this)) {
            scheduleExactAlarms()
            SpotCheckNotificationListenerService.ensureReboundIfPermitted(this)
            SmsInboxObserver.ensureRegistered(this)
            lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                TemporaryReminderStore(this@MainActivity).rescheduleAll()
                SpotCheckManager.rescheduleActiveTaskIfNeeded(this@MainActivity)
                SpotCheckManager.scanRecentInboxSms(this@MainActivity, "返回前台收件箱扫描")
            }
        }
    }

    private fun openPermissionSettings(intent: Intent) {
        runCatching { startActivity(intent) }.onFailure {
            android.widget.Toast.makeText(this, "无法打开系统设置，请在系统设置中手动授权", android.widget.Toast.LENGTH_LONG).show()
        }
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

    private fun readAlarmVolumePercent(context: android.content.Context): Int {
        val am = context.getSystemService(AudioManager::class.java) ?: return 100
        val max = am.getStreamMaxVolume(AudioManager.STREAM_ALARM).coerceAtLeast(1)
        val cur = am.getStreamVolume(AudioManager.STREAM_ALARM)
        return ((cur.toFloat() / max.toFloat()) * 100f).toInt().coerceIn(0, 100)
    }

    private fun readPowerSaveMode(context: android.content.Context): Boolean {
        val pm = context.getSystemService(PowerManager::class.java) ?: return false
        return pm.isPowerSaveMode
    }
}
