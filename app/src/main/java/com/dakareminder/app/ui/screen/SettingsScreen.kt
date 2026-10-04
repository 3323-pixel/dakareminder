package com.dakareminder.app.ui.screen

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dakareminder.app.data.TimePeriodSettings

@Composable
fun SettingsScreen(
    backgroundEnhancementEnabled: Boolean = false,
    onToggleBackgroundEnhancement: (Boolean) -> Unit = {},
    remindersEnabled: Boolean = true,
    capabilitySummary: String = "",
    onToggleReminders: (Boolean) -> Unit = {},
    onRequestPermission: (String) -> Unit = {},
    checkIntervalMinutes: Int = 15,
    onSaveCheckIntervalMinutes: (Int) -> Unit = {},
    timePeriods: List<TimePeriodSettings.PeriodConfig> = emptyList(),
    onEditPeriod: (TimePeriodSettings.PeriodConfig) -> Unit = {},
    onResetPeriods: () -> Unit = {},
    onAddPeriod: () -> Unit = {},
    onDeletePeriod: (TimePeriodSettings.PeriodConfig) -> Unit = {},
    tempReminders: List<com.dakareminder.app.data.TemporaryReminder> = emptyList(),
    onAddTempReminder: (String, String, String, java.time.LocalDateTime, Int, String, List<Int>) -> Unit = { _, _, _, _, _, _, _ -> },
    onUpdateTempReminder: (com.dakareminder.app.data.TemporaryReminder) -> Unit = {},
    onCompleteTempReminder: (String) -> Unit = {},
    onDeleteTempReminder: (String) -> Unit = {},
    guardianEnabled: Boolean = false,
    guardianSendKey: String = "",
    guardianName: String = "",
    alarmSoundName: String = "",
    alarmSoundUri: String = "",
    onToggleGuardian: (Boolean) -> Unit = {},
    onSaveGuardianSendKey: (String) -> Unit = {},
    onSaveGuardianName: (String) -> Unit = {},
    onTestGuardian: (String, String) -> Unit = { _, _ -> },
    onChooseAlarmSound: () -> Unit = {},
    onClearAlarmSound: () -> Unit = {}
) {
    var intervalText by remember { mutableStateOf(checkIntervalMinutes.toString()) }
    var intervalError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(checkIntervalMinutes) {
        intervalText = checkIntervalMinutes.toString()
    }

    val scrollState = rememberScrollState()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(16.dp)
            .padding(bottom = 80.dp), // 添加底部padding，确保按钮可见
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            text = "设置",
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold
        )

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text("启用提醒", modifier = Modifier.weight(1f))
                    Switch(checked = remindersEnabled, onCheckedChange = onToggleReminders)
                }
                Text("关闭后停止响铃、后台任务、同步和全部闹钟；开启后恢复未完成提醒。")
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text("后台增强（可选）", modifier = Modifier.weight(1f))
                    Switch(checked = backgroundEnhancementEnabled, onCheckedChange = onToggleBackgroundEnhancement, enabled = remindersEnabled)
                }
                Text(capabilitySummary)
                Text("到点弹窗需要以下权限；缺少权限可能只响铃、不弹窗。后台增强默认开启，系统与厂商限制仍需在真机验证。")
                Text("电池设置：将打卡提醒设为不优化／不受限制；三星手机还需从休眠、深度休眠应用列表中移除。不同手机的入口名称可能不同。")
                listOf("通知", "精确闹钟", "全屏提醒", "悬浮窗", "电池优化").forEach { permission ->
                    OutlinedButton(onClick = { onRequestPermission(permission) }, enabled = remindersEnabled) {
                        Text("设置$permission")
                    }
                }
            }
        }

        // 检查间隔设置
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "提醒设置",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = intervalText,
                        onValueChange = {
                            if (it.length <= 3 && it.all { ch -> ch.isDigit() }) {
                                intervalText = it
                                intervalError = null
                            }
                        },
                        label = { Text("检查间隔(分钟)") },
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
                                intervalError = "请输入数字"
                                return@Button
                            }
                            if (minutes < 15) {
                                intervalError = "最小间隔为15分钟"
                                return@Button
                            }
                            onSaveCheckIntervalMinutes(minutes)
                            intervalError = null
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
                }
            }
        }

        SignAppSettingsCard()

        AlarmSoundCard(
            alarmSoundName = alarmSoundName,
            hasCustomAlarmSound = alarmSoundUri.isNotBlank(),
            onChooseAlarmSound = onChooseAlarmSound,
            onClearAlarmSound = onClearAlarmSound
        )

        // 时间段设置
        TimePeriodSettingsCard(
            periods = timePeriods,
            onEditPeriod = onEditPeriod,
            onResetToDefault = onResetPeriods,
            onAddPeriod = onAddPeriod,
            onDeletePeriod = onDeletePeriod
        )

        TemporaryReminderCard(
            reminders = tempReminders,
            onAdd = onAddTempReminder,
            onUpdate = onUpdateTempReminder,
            onComplete = onCompleteTempReminder,
            onDelete = onDeleteTempReminder
        )

        // 家属通知设置
        GuardianNotificationCard(
            enabled = guardianEnabled,
            sendKey = guardianSendKey,
            guardianName = guardianName,
            onToggle = onToggleGuardian,
            onSaveSendKey = onSaveGuardianSendKey,
            onSaveName = onSaveGuardianName,
            onTest = onTestGuardian
        )

    }
}

@Composable
fun AlarmSoundCard(
    alarmSoundName: String,
    hasCustomAlarmSound: Boolean,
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
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "提醒铃声",
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = if (hasCustomAlarmSound) alarmSoundName.ifBlank { "自定义铃声" } else "默认铃声 alarm.mp3",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "可选择手机里的 MP3/音频文件作为强提醒铃声。文件移动或删除后会自动回退默认铃声。",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                lineHeight = 18.sp
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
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
    onToggle: (Boolean) -> Unit,
    onSaveSendKey: (String) -> Unit,
    onSaveName: (String) -> Unit,
    onTest: (String, String) -> Unit
) {
    var inputKey by remember { mutableStateOf(sendKey) }
    var inputName by remember { mutableStateOf(guardianName) }
    val uriHandler = LocalUriHandler.current

    LaunchedEffect(sendKey) { inputKey = sendKey }
    LaunchedEffect(guardianName) { inputName = guardianName }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "家属/监护人通知",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "时段结束前15分钟未打卡时通知家属",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = enabled, onCheckedChange = onToggle)
            }

            if (enabled) {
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

                TextButton(
                    onClick = { uriHandler.openUri("https://sct.ftqq.com/r/20419") }
                ) {
                    Text(
                        text = "如何获取 SendKey？点击查看 Server酱使用指南",
                        fontSize = 12.sp
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            onSaveName(inputName)
                            onSaveSendKey(inputKey)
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
                        enabled = inputKey.isNotBlank()
                    ) {
                        Text("测试发送")
                    }
                }

                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer
                    )
                ) {
                    Text(
                        text = "使用说明：\n" +
                                "1. 让家属微信扫码关注 Server酱 公众号\n" +
                                "2. 家属登录后复制 SendKey 给你\n" +
                                "3. 填入上方并保存\n" +
                                "4. 点击\"测试发送\"验证是否收到通知",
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
