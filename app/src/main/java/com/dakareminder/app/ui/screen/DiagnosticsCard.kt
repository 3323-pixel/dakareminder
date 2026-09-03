package com.dakareminder.app.ui.screen

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dakareminder.app.util.DiagnosticsStore
import com.dakareminder.app.util.SignChecker
import com.dakareminder.app.util.ExactAlarmScheduler
import com.dakareminder.app.util.ReminderStateRepository
import com.dakareminder.app.BuildConfig
import com.dakareminder.app.data.TimePeriodSettings
import com.dakareminder.app.receiver.AlarmReceiver
import com.dakareminder.app.service.AlarmService
import com.dakareminder.app.service.DakaWorkerScheduler
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.widget.Toast
import java.time.LocalTime
import kotlinx.coroutines.launch

@Composable
fun DiagnosticsCard() {
    val context = LocalContext.current
    var snapshot by remember { mutableStateOf<DiagnosticsStore.Snapshot?>(null) }
    var periodsText by remember { mutableStateOf("无") }
    var currentTimeText by remember { mutableStateOf("无") }
    var currentPeriodText by remember { mutableStateOf("无") }
    var activeSessionText by remember { mutableStateOf("无") }
    var currentPeriodStateText by remember { mutableStateOf("无") }
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        DiagnosticsStore.init(context)
        val periodSettings = TimePeriodSettings(context)
        while (true) {
            snapshot = DiagnosticsStore.getSnapshot()
            val now = LocalTime.now()
            currentTimeText = now.toString()
            val periods = periodSettings.getAllPeriods()
            periodsText = periods.joinToString(" | ") { p ->
                "${p.index}:${p.name} ${p.getTimeRange()}"
            }.ifEmpty { "无" }
            val current = SignChecker.getCurrentPeriod(now, context)
            currentPeriodText = if (current == null) "无" else "${current.signIndex}:${current.name}"
            activeSessionText = ReminderStateRepository.getActiveSessionSummary(context)
            currentPeriodStateText = if (current == null) "无" else ReminderStateRepository.getPeriodStateSummary(context, current.signIndex)
            kotlinx.coroutines.delay(1000)
        }
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(text = "诊断信息", fontSize = 14.sp)
            val s = snapshot
            Text(text = "精确闹钟触发: ${s?.alarmReceiverTime ?: "无"} (period=${s?.alarmReceiverPeriod ?: "无"})", fontSize = 12.sp)
            Text(text = "闹钟判定: ${s?.alarmDecision ?: "无"}", fontSize = 12.sp)
            Text(text = "闹钟启动: ${s?.alarmServiceStart ?: "无"}", fontSize = 12.sp)
            Text(text = "闹钟停止: ${s?.alarmServiceStop ?: "无"}", fontSize = 12.sp)
            Text(text = "Job检查: ${s?.jobCheckTime ?: "无"} / ${s?.jobDecision ?: "无"}", fontSize = 12.sp)
            Text(text = "Worker检查: ${s?.workerCheckTime ?: "无"} / ${s?.workerDecision ?: "无"}", fontSize = 12.sp)
            Text(text = "自测时间: ${s?.selfTestTime ?: "无"} / ${s?.selfTestNote ?: "无"}", fontSize = 12.sp)
            Text(text = "精确闹钟权限: ${s?.exactAlarmPermission ?: "无"}", fontSize = 12.sp)
            Text(text = "全屏弹窗权限: ${s?.fullScreenPermission ?: "无"}", fontSize = 12.sp)
            Text(text = "悬浮窗权限: ${s?.overlayPermission ?: "无"}", fontSize = 12.sp)
            Text(text = "提醒能力等级: ${s?.capabilityStatus ?: "无"}", fontSize = 12.sp)
            Text(text = "补提醒调度: ${s?.followUpSchedule ?: "无"}", fontSize = 12.sp)
            Text(text = "闹钟调度: ${s?.exactAlarmSchedule ?: "无"}", fontSize = 12.sp)
            Text(text = "Worker调度: ${s?.workerSchedule ?: "无"}", fontSize = 12.sp)
            Text(text = "构建信息: v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) ${BuildConfig.BUILD_TYPE}", fontSize = 12.sp)
            Text(text = "当前时间: $currentTimeText", fontSize = 12.sp)
            Text(text = "当前时段: $currentPeriodText", fontSize = 12.sp)
            Text(text = "激活会话: $activeSessionText", fontSize = 12.sp)
            Text(text = "当前时段状态: $currentPeriodStateText", fontSize = 12.sp)
            Text(text = "时段配置: $periodsText", fontSize = 12.sp)
            Text(text = "弹窗检测: ${s?.popupResult ?: "无"}", fontSize = 12.sp)
            Text(text = "弹窗Activity: ${s?.alarmActivityTime ?: "无"}", fontSize = 12.sp)
            Text(text = "闹钟启动时间: ${s?.alarmStartTime ?: "无"}", fontSize = 12.sp)
            Text(text = "弹窗关闭时间: ${s?.alarmDismissTime ?: "无"}", fontSize = 12.sp)
            Text(text = "锁定倒计时: ${s?.lockRemaining ?: "无"}", fontSize = 12.sp)
            Text(text = "临时提醒调度: ${s?.tempReminderSchedule ?: "无"}", fontSize = 12.sp)
            Text(text = "临时提醒触发: ${s?.tempReminderFire ?: "无"}", fontSize = 12.sp)

            Button(
                onClick = {
                    val report = buildString {
                        appendLine("=== 诊断报告 ===")
                        appendLine("精确闹钟触发: ${s?.alarmReceiverTime ?: "无"} (period=${s?.alarmReceiverPeriod ?: "无"})")
                        appendLine("闹钟判定: ${s?.alarmDecision ?: "无"}")
                        appendLine("闹钟启动: ${s?.alarmServiceStart ?: "无"}")
                        appendLine("闹钟停止: ${s?.alarmServiceStop ?: "无"}")
                        appendLine("Job检查: ${s?.jobCheckTime ?: "无"} / ${s?.jobDecision ?: "无"}")
                        appendLine("Worker检查: ${s?.workerCheckTime ?: "无"} / ${s?.workerDecision ?: "无"}")
                        appendLine("自测时间: ${s?.selfTestTime ?: "无"} / ${s?.selfTestNote ?: "无"}")
                        appendLine("精确闹钟权限: ${s?.exactAlarmPermission ?: "无"}")
                        appendLine("全屏弹窗权限: ${s?.fullScreenPermission ?: "无"}")
                        appendLine("悬浮窗权限: ${s?.overlayPermission ?: "无"}")
                        appendLine("提醒能力等级: ${s?.capabilityStatus ?: "无"}")
                        appendLine("补提醒调度: ${s?.followUpSchedule ?: "无"}")
                        appendLine("闹钟调度: ${s?.exactAlarmSchedule ?: "无"}")
                        appendLine("Worker调度: ${s?.workerSchedule ?: "无"}")
                        appendLine("构建信息: v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) ${BuildConfig.BUILD_TYPE}")
                        appendLine("当前时间: $currentTimeText")
                        appendLine("当前时段: $currentPeriodText")
                        appendLine("激活会话: $activeSessionText")
                        appendLine("当前时段状态: $currentPeriodStateText")
                        appendLine("时段配置: $periodsText")
                        appendLine("弹窗检测: ${s?.popupResult ?: "无"}")
                        appendLine("弹窗Activity: ${s?.alarmActivityTime ?: "无"}")
                        appendLine("闹钟启动时间: ${s?.alarmStartTime ?: "无"}")
                        appendLine("弹窗关闭时间: ${s?.alarmDismissTime ?: "无"}")
                        appendLine("锁定倒计时: ${s?.lockRemaining ?: "无"}")
                        appendLine("临时提醒调度: ${s?.tempReminderSchedule ?: "无"}")
                        appendLine("临时提醒触发: ${s?.tempReminderFire ?: "无"}")
                    }
                    val clipboard = context.getSystemService(ClipboardManager::class.java)
                    clipboard?.setPrimaryClip(ClipData.newPlainText("diagnostics_report", report))
                    Toast.makeText(context, "诊断报告已复制", Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier.padding(top = 8.dp)
            ) {
                Text(text = "一键生成诊断报告", fontSize = 12.sp)
            }

            Button(
                onClick = {
                    DiagnosticsStore.init(context)
                    val currentPeriod = SignChecker.getCurrentPeriod(LocalTime.now(), context)
                    if (currentPeriod == null) {
                        DiagnosticsStore.recordSelfTest("自测：当前不在时段，未触发正式闹钟以免改写调度")
                        Toast.makeText(context, "当前不在打卡时段，请用「强提醒弹窗」自测", Toast.LENGTH_SHORT).show()
                    } else {
                        DiagnosticsStore.recordSelfTest("自测：触发补提醒链路 period=${currentPeriod.signIndex}")
                        val intent = Intent(context, AlarmReceiver::class.java).apply {
                            action = ExactAlarmScheduler.ACTION_FOLLOW_UP_ALARM
                            putExtra("period_index", currentPeriod.signIndex)
                            putExtra("skip_reschedule", true)
                        }
                        context.sendBroadcast(intent)
                        Toast.makeText(context, "已触发自测（补提醒链路）", Toast.LENGTH_SHORT).show()
                    }
                },
                modifier = Modifier.padding(top = 6.dp)
            ) {
                Text(text = "一键自测(闹钟链路)", fontSize = 12.sp)
            }

            Button(
                onClick = {
                    DiagnosticsStore.init(context)
                    DiagnosticsStore.recordSelfTest("自测：直接触发强提醒弹窗")
                    AlarmService.startAlarm(
                        context,
                        title = "打卡提醒自测",
                        message = "如果看到这个页面，说明强提醒链路可用"
                    )
                    Toast.makeText(context, "已触发强提醒弹窗自测", Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier.padding(top = 6.dp)
            ) {
                Text(text = "一键自测(强提醒弹窗)", fontSize = 12.sp)
            }

            Button(
                onClick = {
                    DiagnosticsStore.init(context)
                    if (ExactAlarmScheduler.canScheduleExactAlarms(context)) {
                        DiagnosticsStore.recordExactAlarmPermission("已授权(手动检查)")
                    } else {
                        DiagnosticsStore.recordExactAlarmPermission("未授权(手动检查)")
                    }
                    scope.launch {
                        ExactAlarmScheduler.rescheduleAlarms(context)
                    }
                    Toast.makeText(context, "已重新调度精确闹钟", Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier.padding(top = 6.dp)
            ) {
                Text(text = "一键重新调度精确闹钟", fontSize = 12.sp)
            }

            Button(
                onClick = {
                    DiagnosticsStore.init(context)
                    DiagnosticsStore.recordSelfTest("自测：触发一次性Worker")
                    DakaWorkerScheduler.triggerOneTimeWork(context)
                    DakaWorkerScheduler.observeOneTimeWork(context) { result ->
                        DiagnosticsStore.recordSelfTest(result)
                        Toast.makeText(context, result, Toast.LENGTH_SHORT).show()
                    }
                    Toast.makeText(context, "已触发一次性Worker", Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier.padding(top = 6.dp)
            ) {
                Text(text = "一键自测(Worker)", fontSize = 12.sp)
            }

            Button(
                onClick = {
                    val now = java.time.LocalDateTime.now().plusMinutes(1)
                    val store = com.dakareminder.app.data.TemporaryReminderStore(context)
                    DiagnosticsStore.init(context)
                    DiagnosticsStore.recordSelfTest("自测：触发临时提醒(1分钟后，触发后自动清理)")
                    scope.launch {
                        store.addReminder("临时提醒自测", "这是一次临时提醒自测", now, 0)
                    }
                    Toast.makeText(context, "已设置临时提醒自测(1分钟后，触发后自动清理)", Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier.padding(top = 6.dp)
            ) {
                Text(text = "一键自测(临时提醒)", fontSize = 12.sp)
            }
        }
    }
}
