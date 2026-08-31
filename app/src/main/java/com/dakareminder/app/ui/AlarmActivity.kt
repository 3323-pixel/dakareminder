package com.dakareminder.app.ui

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import com.dakareminder.app.data.ManualSignManager
import com.dakareminder.app.data.SettingsRepository
import com.dakareminder.app.data.TemporaryReminderStore
import com.dakareminder.app.service.AlarmService
import com.dakareminder.app.ui.theme.DakaTheme
import com.dakareminder.app.util.SignCacheManager
import com.dakareminder.app.util.ReminderStateRepository
import com.dakareminder.app.util.ExactAlarmScheduler
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class AlarmActivity : ComponentActivity() {

    companion object {
        private const val WECHAT_PACKAGE = "com.tencent.mm"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        println("[AlarmActivity] onCreate time=${java.time.LocalDateTime.now()}")
        com.dakareminder.app.util.DiagnosticsStore.init(this)
        com.dakareminder.app.util.DiagnosticsStore.recordAlarmActivityShown()

        val title = intent.getStringExtra(com.dakareminder.app.service.AlarmService.EXTRA_TITLE) ?: "打卡提醒"
        val message = intent.getStringExtra(com.dakareminder.app.service.AlarmService.EXTRA_MESSAGE) ?: "请及时完成今日打卡"
        val reminderId = intent.getStringExtra(com.dakareminder.app.service.AlarmService.EXTRA_REMINDER_ID) ?: ""
        val canSnooze = intent.getBooleanExtra(com.dakareminder.app.service.AlarmService.EXTRA_CAN_SNOOZE, false)
        val periodIndex = intent.getIntExtra(com.dakareminder.app.service.AlarmService.EXTRA_PERIOD_INDEX, -1)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
            val keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
            keyguardManager.requestDismissKeyguard(this, null)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
            )
        }

        window.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_ALLOW_LOCK_WHILE_SCREEN_ON
        )

        SignCacheManager.init(this)

        setContent {
            var signCount by remember { mutableIntStateOf(0) }

            LaunchedEffect(Unit) {
                signCount = ManualSignManager(this@AlarmActivity).getTodaySignCount()
                println("[AlarmActivity] signCount=$signCount")
            }

            DakaTheme {
                AlarmScreen(
                    signCount = signCount,
                    title = title,
                    message = message,
                    canSnooze = canSnooze,
                    isScheduleReminder = reminderId.isNotBlank(),
                    onGoSign = {
                        if (reminderId.isNotBlank()) {
                            lifecycleScope.launch {
                                TemporaryReminderStore(this@AlarmActivity).completeReminder(reminderId)
                                stopAlarmAndFinish(recordDismiss = false)
                            }
                        } else {
                            openMiniProgramAndFinish(periodIndex)
                        }
                    },
                    onDismiss = { stopAlarmAndFinish(periodIndex = periodIndex) },
                    onSnooze = {
                        if (reminderId.isNotBlank()) {
                            lifecycleScope.launch {
                                TemporaryReminderStore(this@AlarmActivity).snoozeReminder(reminderId, 10)
                                Toast.makeText(this@AlarmActivity, "已稍后10分钟提醒", Toast.LENGTH_SHORT).show()
                                stopAlarmAndFinish(recordDismiss = false)
                            }
                        }
                    }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        println("[AlarmActivity] onResume time=${java.time.LocalDateTime.now()}")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
    }

    private fun openMiniProgramAndFinish(periodIndex: Int) {
        println("[AlarmActivity] 打开微信")
        try {
            val intent = packageManager.getLaunchIntentForPackage(WECHAT_PACKAGE)
            if (intent != null) {
                startActivity(intent)
                stopAlarmAndFinish(periodIndex = periodIndex)
            } else {
                Toast.makeText(this, "请先安装微信", Toast.LENGTH_SHORT).show()
            }
        } catch (e: Exception) {
            println("[AlarmActivity] 打开微信失败: ${e.message}")
            Toast.makeText(this, "打开微信失败", Toast.LENGTH_SHORT).show()
        }
    }

    private fun stopAlarmAndFinish(recordDismiss: Boolean = true, periodIndex: Int = -1) {
        println("[AlarmActivity] 停止闹钟并关闭")
        lifecycleScope.launch {
            if (recordDismiss) {
                com.dakareminder.app.util.DiagnosticsStore.recordAlarmDismissTime()
                com.dakareminder.app.util.SignCacheManager.init(this@AlarmActivity)
                com.dakareminder.app.util.SignCacheManager.saveLastDismissTime(System.currentTimeMillis())
                ReminderStateRepository.markPeriodDismissed(this@AlarmActivity)
                if (periodIndex >= 0) {
                    ExactAlarmScheduler.scheduleNextFollowUpAlarm(this@AlarmActivity, periodIndex)
                }
            } else {
                ReminderStateRepository.clearActiveSession(this@AlarmActivity)
            }
            AlarmService.stopAlarm(this@AlarmActivity)
            finish()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        AlarmService.stopAlarm(this)
    }
}

@Composable
fun AlarmScreen(
    signCount: Int,
    title: String,
    message: String,
    canSnooze: Boolean,
    isScheduleReminder: Boolean,
    onGoSign: () -> Unit,
    onDismiss: () -> Unit,
    onSnooze: () -> Unit
) {
    var isAnimating by remember { mutableStateOf(false) }
    val infiniteTransition = rememberInfiniteTransition(label = "breathe")
    val scale by infiniteTransition.animateFloat(
        initialValue = 1.0f,
        targetValue = 1.05f,
        animationSpec = infiniteRepeatable(animation = tween(1000, easing = FastOutSlowInEasing), repeatMode = RepeatMode.Reverse),
        label = "scale"
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.linearGradient(
                    colors = listOf(Color(0xFF2196F3).copy(alpha = 0.8f), Color(0xFF9C27B0).copy(alpha = 0.6f))
                )
            ),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(30.dp),
            modifier = Modifier.padding(32.dp)
        ) {
            Spacer(modifier = Modifier.weight(1f))
            Box(
                modifier = Modifier.size(120.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.2f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Text(text = "🔔", fontSize = 80.sp, modifier = Modifier.scale(scale))
            }

            Text(text = title, fontSize = 48.sp, fontWeight = FontWeight.Bold, color = Color.White)

            if (!isScheduleReminder) {
                Text(text = "当前已打卡 $signCount 次", fontSize = 24.sp, fontWeight = FontWeight.Medium, color = Color.White.copy(alpha = 0.9f))
            }

            Text(text = message, fontSize = 20.sp, color = Color.White.copy(alpha = 0.8f))

            Spacer(modifier = Modifier.weight(1f))

            Button(
                onClick = onGoSign,
                modifier = Modifier.fillMaxWidth().height(64.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF4CAF50)),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text(text = if (isScheduleReminder) "完成本次" else "去打卡", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Color.White)
            }

            if (canSnooze) {
                OutlinedButton(
                    onClick = onSnooze,
                    modifier = Modifier.fillMaxWidth().height(56.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(text = "10分钟后提醒", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Color.White)
                }
            }

            if (!isScheduleReminder) {
                Button(
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth().height(64.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color.White.copy(alpha = 0.2f)),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(text = "我知道了", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White)
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }

    LaunchedEffect(Unit) { isAnimating = true }
}
