package com.dakareminder.app.ui.screen

import android.content.ClipData
import android.content.ClipboardManager
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dakareminder.app.BuildConfig
import com.dakareminder.app.data.TemporaryReminder
import com.dakareminder.app.data.TimePeriodSettings
import com.dakareminder.app.update.AppUpdateManager
import com.dakareminder.app.update.UpdatePhase
import com.dakareminder.app.update.UpdateUiState
import com.dakareminder.app.util.AppConstants
import com.dakareminder.app.util.CheckInRuleConfig
import com.dakareminder.app.util.ReminderCapability
import com.dakareminder.app.util.SpotCheckConfig
import java.time.format.DateTimeFormatter

@Composable
fun SettingsScreen(
    backgroundEnhancementEnabled: Boolean = false,
    onToggleBackgroundEnhancement: (Boolean) -> Unit = {},
    remindersEnabled: Boolean = true,
    capabilitySummary: String = "",
    capabilitySnapshot: ReminderCapability.Snapshot? = null,
    onToggleReminders: (Boolean) -> Unit = {},
    onRequestPermission: (String) -> Unit = {},
    checkIntervalMinutes: Int = AppConstants.DEFAULT_CHECK_INTERVAL_MINUTES,
    onSaveCheckIntervalMinutes: (Int) -> Unit = {},
    checkInRuleConfig: CheckInRuleConfig = CheckInRuleConfig(),
    onSaveCheckInRuleConfig: (CheckInRuleConfig, Boolean) -> Unit = { _, _ -> },
    onApplyWidePeriodsPreset: () -> Unit = {},
    timePeriods: List<TimePeriodSettings.PeriodConfig> = emptyList(),
    onEditPeriod: (TimePeriodSettings.PeriodConfig) -> Unit = {},
    onResetPeriods: () -> Unit = {},
    onAddPeriod: () -> Unit = {},
    onDeletePeriod: (TimePeriodSettings.PeriodConfig) -> Unit = {},
    tempReminders: List<TemporaryReminder> = emptyList(),
    onAddTempReminder: (String, String, String, java.time.LocalDateTime, Int, String, List<Int>) -> Unit = { _, _, _, _, _, _, _ -> },
    onUpdateTempReminder: (TemporaryReminder) -> Unit = {},
    onCompleteTempReminder: (String) -> Unit = {},
    onDeleteTempReminder: (String) -> Unit = {},
    guardianEnabled: Boolean = false,
    guardianSendKey: String = "",
    guardianName: String = "",
    lastGuardianPushSummary: String = "",
    isTestingGuardian: Boolean = false,
    alarmSoundName: String = "",
    alarmSoundUri: String = "",
    onToggleGuardian: (Boolean) -> Unit = {},
    onSaveGuardianSendKey: (String) -> Unit = {},
    onSaveGuardianName: (String) -> Unit = {},
    onTestGuardian: (String, String) -> Unit = { _, _ -> },
    onChooseAlarmSound: () -> Unit = {},
    onClearAlarmSound: () -> Unit = {},
    spotCheckConfig: SpotCheckConfig = SpotCheckConfig(),
    spotCheckNotificationListenerGranted: Boolean = false,
    spotCheckSmsGranted: Boolean = false,
    lastSpotCheckSummary: String = "",
    onSaveSpotCheckConfig: (SpotCheckConfig) -> Unit = {},
    onRequestSpotCheckNotificationListener: () -> Unit = {},
    onRequestSpotCheckSmsPermission: () -> Unit = {},
    onSimulateSpotCheck: () -> Unit = {},
    updateState: UpdateUiState = UpdateUiState(),
    onCheckUpdate: () -> Unit = {},
    onDownloadUpdate: () -> Unit = {},
    onInstallUpdate: () -> Unit = {}
) {
    val context = LocalContext.current
    var intervalText by remember { mutableStateOf(checkIntervalMinutes.toString()) }
    var intervalError by remember { mutableStateOf<String?>(null) }
    var showAllPermissions by remember { mutableStateOf(false) }
    var showCalendarSection by remember { mutableStateOf(false) }
    var pendingRemindersToggle by remember { mutableStateOf<Boolean?>(null) }

    // 铃声试听播放器（随设置页销毁自动释放）
    var previewPlayer by remember { mutableStateOf<MediaPlayer?>(null) }
    var isPreviewingSound by remember { mutableStateOf(false) }

    fun stopPreviewSound() {
        runCatching {
            previewPlayer?.stop()
            previewPlayer?.release()
        }
        previewPlayer = null
        isPreviewingSound = false
    }

    fun togglePreviewSound() {
        if (isPreviewingSound) {
            stopPreviewSound()
            return
        }
        stopPreviewSound()
        val player = MediaPlayer()
        try {
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            var prepared = false
            if (alarmSoundUri.isNotBlank()) {
                prepared = runCatching {
                    player.setDataSource(context, Uri.parse(alarmSoundUri))
                    player.prepare()
                    true
                }.getOrDefault(false)
            }
            if (!prepared) {
                player.reset()
                player.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                context.assets.openFd("alarm.mp3").use { afd ->
                    player.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                }
                player.prepare()
            }
            player.setOnCompletionListener { stopPreviewSound() }
            player.start()
            previewPlayer = player
            isPreviewingSound = true
        } catch (e: Exception) {
            runCatching { player.release() }
            Toast.makeText(context, "试听失败：${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    DisposableEffect(Unit) {
        onDispose { stopPreviewSound() }
    }

    LaunchedEffect(checkIntervalMinutes) {
        intervalText = checkIntervalMinutes.toString()
    }

    val snap = capabilitySnapshot
    val permissionItems = listOf(
        Triple("通知权限", snap?.notificationsEnabled == true, "通知"),
        Triple("精确闹钟", snap?.exactAlarmGranted == true, "精确闹钟"),
        Triple("全屏锁屏提醒", snap?.fullScreenGranted == true, "全屏提醒"),
        Triple("悬浮窗兜底", snap?.overlayGranted == true, "悬浮窗"),
        Triple("关闭电池优化", snap?.batteryOptimizationExempt == true, "电池优化")
    )
    val readyCount = permissionItems.count { it.second }
    val missingItems = permissionItems.filter { !it.second }
    val allPermissionsReady = snap != null && missingItems.isEmpty()

    val pendingTempReminders = remember(tempReminders) {
        tempReminders
            .filter { it.state != TemporaryReminder.STATE_COMPLETED }
            .sortedBy { it.dateTime }
    }

    val scrollState = rememberScrollState()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .padding(bottom = 84.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 顶部标题与版本徽标
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "设置",
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold
            )
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = if (updateState.availableUpdate != null) {
                    MaterialTheme.colorScheme.errorContainer
                } else {
                    MaterialTheme.colorScheme.surfaceVariant
                }
            ) {
                Text(
                    text = if (updateState.availableUpdate != null) {
                        "有新版本 v${updateState.availableUpdate.versionName}"
                    } else {
                        "v${BuildConfig.VERSION_NAME}"
                    },
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (updateState.availableUpdate != null) {
                        MaterialTheme.colorScheme.onErrorContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
        }

        // ============================================================
        // 置顶高亮：守护总开关 & 缺失权限直达
        // ============================================================
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(
                containerColor = when {
                    !remindersEnabled -> MaterialTheme.colorScheme.surfaceVariant
                    !allPermissionsReady -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f)
                    else -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
                }
            )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = if (remindersEnabled) "防漏提醒守护中" else "提醒已暂停",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = when {
                                !remindersEnabled -> "关闭期间不响铃、不调度后台闹钟"
                                allPermissionsReady -> "全部 5 项防漏权限已就绪 · 每${checkIntervalMinutes}分钟复检"
                                else -> "有 ${missingItems.size} 项关键权限未开启，请先补齐防漏"
                            },
                            fontSize = 12.sp,
                            color = if (remindersEnabled && !allPermissionsReady) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                    Switch(
                        checked = remindersEnabled,
                        onCheckedChange = { target ->
                            pendingRemindersToggle = target
                        }
                    )
                }

                // 仅当有缺失权限时在顶部直接列出，避免全就绪时浪费空间
                if (remindersEnabled && missingItems.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        missingItems.forEach { (title, ready, actionKey) ->
                            PermissionStatusRow(
                                title = title,
                                isReady = ready,
                                enabled = true,
                                onClick = { onRequestPermission(actionKey) }
                            )
                        }
                    }
                }
            }
        }

        // ============================================================
        // 分组一：核心打卡设置（最常用、最突出）
        // ============================================================
        SettingsGroupHeader(title = "核心打卡设置", badge = "最常用")

        // 1.1 每日打卡规则与时段（最核心）
        TimePeriodSettingsCard(
            periods = timePeriods,
            ruleConfig = checkInRuleConfig,
            onSaveRuleConfig = onSaveCheckInRuleConfig,
            onApplyWidePeriodsPreset = onApplyWidePeriodsPreset,
            onEditPeriod = onEditPeriod,
            onResetToDefault = onResetPeriods,
            onAddPeriod = onAddPeriod,
            onDeletePeriod = onDeletePeriod
        )

        // 1.1b 突击核查短信强提醒（双通道监听 1068 核查短信 + 自动抠截止时间追呼）
        SpotCheckSettingsCard(
            config = spotCheckConfig,
            remindersEnabled = remindersEnabled,
            notificationListenerGranted = spotCheckNotificationListenerGranted,
            smsPermissionGranted = spotCheckSmsGranted,
            lastEventSummary = lastSpotCheckSummary,
            onSaveConfig = onSaveSpotCheckConfig,
            onRequestNotificationListener = onRequestSpotCheckNotificationListener,
            onRequestSmsPermission = onRequestSpotCheckSmsPermission,
            onSimulateSpotCheck = onSimulateSpotCheck
        )

        // 1.2 重复提醒频率（最低1分钟、默认15分钟） + 打卡跳转平台（合并紧凑卡）
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "未确认重复提醒间隔",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.primaryContainer
                    ) {
                        Text(
                            text = "每 $checkIntervalMinutes 分钟",
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(1, 5, 15, 30).forEach { preset ->
                        FilterChip(
                            selected = checkIntervalMinutes == preset,
                            onClick = {
                                intervalText = preset.toString()
                                intervalError = null
                                onSaveCheckIntervalMinutes(preset)
                                Toast.makeText(context, "提醒间隔已设为 ${preset} 分钟", Toast.LENGTH_SHORT).show()
                            },
                            label = {
                                Text(
                                    text = if (preset == AppConstants.DEFAULT_CHECK_INTERVAL_MINUTES) "${preset}分*" else "${preset}分",
                                    fontSize = 12.sp
                                )
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = intervalText,
                        onValueChange = {
                            if (it.length <= 3 && it.all { ch -> ch.isDigit() }) {
                                intervalText = it
                                intervalError = null
                            }
                        },
                        label = { Text("自定义间隔（1~180 分钟，默认 15）", fontSize = 12.sp) },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                            imeAction = ImeAction.Done
                        )
                    )
                    Button(
                        onClick = {
                            val minutes = intervalText.toIntOrNull()
                            if (minutes == null) {
                                intervalError = "请输入有效数字"
                                return@Button
                            }
                            if (minutes < AppConstants.MIN_CHECK_INTERVAL_MINUTES) {
                                intervalError = "最小间隔为 ${AppConstants.MIN_CHECK_INTERVAL_MINUTES} 分钟"
                                return@Button
                            }
                            if (minutes > 180) {
                                intervalError = "自定义间隔请不超过 180 分钟"
                                return@Button
                            }
                            onSaveCheckIntervalMinutes(minutes)
                            intervalError = null
                            Toast.makeText(context, "提醒间隔已保存为 ${minutes} 分钟", Toast.LENGTH_SHORT).show()
                        }
                    ) {
                        Text("保存")
                    }
                }

                if (intervalError != null) {
                    Text(
                        text = intervalError!!,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.error
                    )
                } else if (checkIntervalMinutes < AppConstants.DEFAULT_CHECK_INTERVAL_MINUTES) {
                    Text(
                        text = "高频模式：每 $checkIntervalMinutes 分钟由系统精确闹钟驱动，请确保“精确闹钟”权限处于已就绪状态。",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.primary
                    )
                } else {
                    Text(
                        text = "带 * 为默认推荐档（15 分钟）；若需紧急提醒或调试，可低至 1 分钟。",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                HorizontalDivider()

                // 打卡跳转平台（紧凑嵌入，复用全量选择弹窗）
                SignAppSettingsCard(embedded = true)
            }
        }

        // ============================================================
        // 分组二：声音与兜底保障
        // ============================================================
        SettingsGroupHeader(title = "声音与兜底保障")

        // 2.1 提醒铃声（紧凑卡片）
        AlarmSoundCard(
            alarmSoundName = alarmSoundName,
            hasCustomAlarmSound = alarmSoundUri.isNotBlank(),
            isPreviewing = isPreviewingSound,
            onTogglePreview = { togglePreviewSound() },
            onChooseAlarmSound = {
                stopPreviewSound()
                onChooseAlarmSound()
            },
            onClearAlarmSound = {
                stopPreviewSound()
                onClearAlarmSound()
            }
        )

        // 2.2 家属 / 监护人通知（已配好可折叠）
        GuardianNotificationCard(
            enabled = guardianEnabled,
            sendKey = guardianSendKey,
            guardianName = guardianName,
            lastPushSummary = lastGuardianPushSummary,
            isTesting = isTestingGuardian,
            onToggle = onToggleGuardian,
            onSaveSendKey = onSaveGuardianSendKey,
            onSaveName = onSaveGuardianName,
            onTest = onTestGuardian,
            onCopyFamilyGuide = {
                val guide = """
                    麻烦帮我配置一下打卡防漏家属微信提醒（3步，1分钟搞定）：
                    1. 微信打开链接并用微信登录：https://sct.ftqq.com/r/20419
                    2. 扫码关注「方糖服务号 / Server酱」公众号
                    3. 在页面上复制你的 SendKey（SCT 开头那串字符）发给我即可
                    （平时不会打扰，只有我在打卡时段结束前15分钟还没打卡确认时，微信才会发提醒给你）
                """.trimIndent()
                val clipboard = context.getSystemService(ClipboardManager::class.java)
                clipboard?.setPrimaryClip(ClipData.newPlainText("guardian_guide", guide))
                Toast.makeText(context, "已复制发给家属的引导文案，可直接粘贴到微信", Toast.LENGTH_SHORT).show()
            }
        )

        // 2.3 后台增强与全部 5 项权限自查（可展开）
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("后台增强（常驻保活）", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            "国产机型容易杀后台时建议开启；略增电量消耗",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = backgroundEnhancementEnabled,
                        onCheckedChange = onToggleBackgroundEnhancement,
                        enabled = remindersEnabled
                    )
                }

                HorizontalDivider()

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showAllPermissions = !showAllPermissions }
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "防漏权限明细（$readyCount/${permissionItems.size} 已就绪）",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (capabilitySummary.isNotBlank()) {
                            Text(
                                text = capabilitySummary,
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Icon(
                        imageVector = if (showAllPermissions) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                        contentDescription = if (showAllPermissions) "收起权限明细" else "展开权限明细",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (showAllPermissions) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        permissionItems.forEach { (title, ready, actionKey) ->
                            PermissionStatusRow(
                                title = title,
                                isReady = ready,
                                enabled = remindersEnabled,
                                onClick = { onRequestPermission(actionKey) }
                            )
                        }
                        Text(
                            text = "不同品牌手机还建议在系统设置里开启自启动、锁屏显示与后台弹出界面。",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        // ============================================================
        // 分组三：特殊日程（默认紧凑摘要，按需展开月历）
        // ============================================================
        SettingsGroupHeader(title = "特殊日程")

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showCalendarSection = !showCalendarSection },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "日程与临时提醒（月历）",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                        val nextUpcoming = pendingTempReminders.firstOrNull()
                        val subtitle = if (nextUpcoming != null) {
                            val fmt = DateTimeFormatter.ofPattern("MM-dd HH:mm")
                            val timeText = runCatching { nextUpcoming.eventDateTime().format(fmt) }
                                .getOrDefault(nextUpcoming.dateTime)
                            "待提醒 ${pendingTempReminders.size} 条 · 最近：${nextUpcoming.title}（$timeText）"
                        } else {
                            "暂无待办日程，可添加月度报到、临时汇报等专项提醒"
                        }
                        Text(
                            text = subtitle,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    FilledTonalButton(
                        onClick = { showCalendarSection = !showCalendarSection },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                    ) {
                        Text(if (showCalendarSection) "收起" else "管理", fontSize = 12.sp)
                    }
                }

                if (showCalendarSection) {
                    HorizontalDivider()
                    TemporaryReminderCard(
                        reminders = tempReminders,
                        onAdd = onAddTempReminder,
                        onUpdate = onUpdateTempReminder,
                        onComplete = onCompleteTempReminder,
                        onDelete = onDeleteTempReminder
                    )
                }
            }
        }

        // ============================================================
        // 分组四：应用与在线更新（对齐笔记 App 体验）
        // ============================================================
        SettingsGroupHeader(title = "应用与在线更新")

        AppUpdateCard(
            updateState = updateState,
            onCheckUpdate = onCheckUpdate,
            onDownloadUpdate = onDownloadUpdate,
            onInstallUpdate = onInstallUpdate
        )
    }

    pendingRemindersToggle?.let { targetEnabled ->
        CaptchaDialog(
            title = if (targetEnabled) "确认启用提醒" else "确认关闭提醒",
            subtitle = if (targetEnabled) {
                "请完成以下计算题以重新启用全部防漏提醒"
            } else {
                "关闭后将停止全部闹钟与防漏提醒，为防误触请先完成计算题"
            },
            confirmButtonText = if (targetEnabled) "确认启用" else "确认关闭",
            onConfirm = {
                pendingRemindersToggle = null
                onToggleReminders(targetEnabled)
            },
            onDismiss = {
                pendingRemindersToggle = null
            }
        )
    }
}

@Composable
private fun SettingsGroupHeader(
    title: String,
    badge: String? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp, start = 4.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = title,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
        )
        if (!badge.isNullOrBlank()) {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.colorScheme.primaryContainer
            ) {
                Text(
                    text = badge,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
        }
    }
}

@Composable
private fun AppUpdateCard(
    updateState: UpdateUiState,
    onCheckUpdate: () -> Unit,
    onDownloadUpdate: () -> Unit,
    onInstallUpdate: () -> Unit
) {
    val update = updateState.availableUpdate
    val isBusy = updateState.phase == UpdatePhase.CHECKING ||
        updateState.phase == UpdatePhase.DOWNLOADING ||
        updateState.phase == UpdatePhase.VERIFYING

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "在线更新",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "当前版本 v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (updateState.phase == UpdatePhase.CHECKING) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp
                    )
                } else {
                    IconButton(
                        onClick = onCheckUpdate,
                        enabled = !isBusy
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "检查更新"
                        )
                    }
                }
            }

            val statusText = updateState.statusMessage.ifBlank {
                "点击检查更新，自动校验 SHA-256 与发布签名后安装"
            }
            val statusColor = when (updateState.phase) {
                UpdatePhase.ERROR -> MaterialTheme.colorScheme.error
                UpdatePhase.READY_TO_INSTALL, UpdatePhase.UP_TO_DATE -> MaterialTheme.colorScheme.primary
                UpdatePhase.AVAILABLE -> MaterialTheme.colorScheme.primary
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            Text(
                text = statusText,
                fontSize = 12.sp,
                fontWeight = if (updateState.phase == UpdatePhase.AVAILABLE || updateState.phase == UpdatePhase.READY_TO_INSTALL) {
                    FontWeight.SemiBold
                } else {
                    FontWeight.Normal
                },
                color = statusColor
            )

            if (updateState.phase == UpdatePhase.DOWNLOADING || updateState.phase == UpdatePhase.VERIFYING) {
                val p = updateState.progress
                if (p != null && updateState.phase == UpdatePhase.DOWNLOADING) {
                    LinearProgressIndicator(
                        progress = { p },
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }

            if (update != null && update.notes.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "v${update.versionName} 更新内容（${AppUpdateManager.formatBytes(update.sizeBytes)}）",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = update.notes,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            lineHeight = 18.sp
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                when (updateState.phase) {
                    UpdatePhase.AVAILABLE -> {
                        Button(
                            onClick = onDownloadUpdate,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("下载更新（${AppUpdateManager.formatBytes(update?.sizeBytes ?: 0L)}）")
                        }
                    }
                    UpdatePhase.READY_TO_INSTALL -> {
                        Button(
                            onClick = onInstallUpdate,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("安装更新")
                        }
                    }
                    UpdatePhase.DOWNLOADING, UpdatePhase.VERIFYING -> {
                        Button(
                            onClick = {},
                            enabled = false,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(if (updateState.phase == UpdatePhase.VERIFYING) "正在校验…" else "下载中…")
                        }
                    }
                    else -> {
                        OutlinedButton(
                            onClick = onCheckUpdate,
                            enabled = !isBusy,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(if (updateState.phase == UpdatePhase.ERROR) "重新检查更新" else "检查更新")
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PermissionStatusRow(
    title: String,
    isReady: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (isReady) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.72f),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = if (isReady) Icons.Default.CheckCircle else Icons.Default.Warning,
                contentDescription = null,
                tint = if (isReady) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = title,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = if (isReady) "已就绪" else "去开启",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (isReady) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
            )
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

@Composable
fun AlarmSoundCard(
    alarmSoundName: String,
    hasCustomAlarmSound: Boolean,
    isPreviewing: Boolean = false,
    onTogglePreview: () -> Unit = {},
    onChooseAlarmSound: () -> Unit,
    onClearAlarmSound: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "提醒铃声",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = if (hasCustomAlarmSound) alarmSoundName.ifBlank { "自定义铃声" } else "默认铃声 alarm.mp3",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                FilledTonalButton(
                    onClick = onTogglePreview,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(if (isPreviewing) "停止" else "试听", fontSize = 12.sp)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onChooseAlarmSound,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("选择音频")
                }
                OutlinedButton(
                    onClick = onClearAlarmSound,
                    modifier = Modifier.weight(1f),
                    enabled = hasCustomAlarmSound
                ) {
                    Text("恢复默认")
                }
            }
        }
    }
}

@Composable
fun GuardianNotificationCard(
    enabled: Boolean,
    sendKey: String,
    guardianName: String,
    lastPushSummary: String = "",
    isTesting: Boolean = false,
    onToggle: (Boolean) -> Unit,
    onSaveSendKey: (String) -> Unit,
    onSaveName: (String) -> Unit,
    onTest: (String, String) -> Unit,
    onCopyFamilyGuide: () -> Unit = {}
) {
    var inputKey by remember { mutableStateOf(sendKey) }
    var inputName by remember { mutableStateOf(guardianName) }
    var expandedConfig by remember { mutableStateOf(sendKey.isBlank()) }
    val uriHandler = LocalUriHandler.current
    val context = LocalContext.current

    LaunchedEffect(sendKey) {
        inputKey = sendKey
        if (sendKey.isBlank()) expandedConfig = true
    }
    LaunchedEffect(guardianName) { inputName = guardianName }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "家属 / 监护人微信兜底",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = if (enabled && sendKey.isNotBlank()) {
                            "已启用 · 结束前 15 分钟未确认时微信通知${if (guardianName.isNotBlank()) "（$guardianName）" else ""}"
                        } else {
                            "时段结束前 15 分钟仍未打卡时通知家属"
                        },
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = enabled, onCheckedChange = onToggle)
            }

            if (enabled) {
                if (lastPushSummary.isNotBlank()) {
                    Text(
                        text = "最近推送：$lastPushSummary",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                if (sendKey.isNotBlank() && !expandedConfig) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { expandedConfig = true },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("修改配置", fontSize = 12.sp)
                        }
                        FilledTonalButton(
                            onClick = { onTest(inputKey, inputName) },
                            enabled = !isTesting,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(if (isTesting) "发送中…" else "测试发送", fontSize = 12.sp)
                        }
                    }
                } else {
                    OutlinedTextField(
                        value = inputName,
                        onValueChange = { inputName = it },
                        label = { Text("被监护人称呼") },
                        placeholder = { Text("例如：小明") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next)
                    )

                    OutlinedTextField(
                        value = inputKey,
                        onValueChange = { inputKey = it },
                        label = { Text("家属的 SendKey") },
                        placeholder = { Text("SCT...") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done)
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = onCopyFamilyGuide,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("复制家属指引", fontSize = 12.sp)
                        }
                        OutlinedButton(
                            onClick = { uriHandler.openUri("https://sct.ftqq.com/r/20419") },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("打开 Server酱", fontSize = 12.sp)
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                onSaveName(inputName)
                                onSaveSendKey(inputKey)
                                if (inputKey.isNotBlank()) expandedConfig = false
                                Toast.makeText(context, "家属通知配置已保存", Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("保存")
                        }
                        Button(
                            onClick = {
                                onSaveName(inputName)
                                onSaveSendKey(inputKey)
                                onTest(inputKey, inputName)
                            },
                            modifier = Modifier.weight(1f),
                            enabled = inputKey.isNotBlank() && !isTesting
                        ) {
                            Text(if (isTesting) "发送中..." else "测试发送")
                        }
                    }

                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.tertiaryContainer
                        )
                    ) {
                        Text(
                            text = "配置步骤：点击上方「复制家属指引」发给家属，家属扫码关注 Server酱 并把 SendKey 发回后填入上方，点击「测试发送」确认微信收到即可。",
                            modifier = Modifier.padding(12.dp),
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            lineHeight = 18.sp
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun RuleItem(time: String, condition: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = time,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium
        )
        Text(
            text = condition,
            fontSize = 14.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
