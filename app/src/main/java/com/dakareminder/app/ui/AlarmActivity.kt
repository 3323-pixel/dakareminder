package com.dakareminder.app.ui

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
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
import com.dakareminder.app.data.TemporaryReminderStore
import com.dakareminder.app.service.AlarmService
import com.dakareminder.app.service.OverlayAlertService
import com.dakareminder.app.ui.theme.DakaTheme
import com.dakareminder.app.util.ForcedAlarmPolicy
import com.dakareminder.app.util.SignCacheManager
import com.dakareminder.app.util.ReminderStateRepository
import com.dakareminder.app.util.ExactAlarmScheduler
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.dakareminder.app.data.SettingsRepository

class AlarmActivity : ComponentActivity() {

    companion object {
        const val EXTRA_FINISH = "extra_finish"

        @Volatile
        var isInForeground: Boolean = false
            private set

        fun finishIfShowing(context: Context) {
            if (!isInForeground) return
            val intent = Intent(context, AlarmActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                putExtra(EXTRA_FINISH, true)
            }
            context.startActivity(intent)
        }
    }

    private var reminderId: String = ""
    private var periodIndex: Int = -1
    private var spotCheckId: String = ""
    private var closingByUser: Boolean = false
    private val titleState = mutableStateOf("打卡提醒")
    private val messageState = mutableStateOf("请及时完成今日打卡")
    private val canSnoozeState = mutableStateOf(false)
    private val reminderIdState = mutableStateOf("")
    private val spotCheckIdState = mutableStateOf("")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        println("[AlarmActivity] onCreate time=${java.time.LocalDateTime.now()}")
        com.dakareminder.app.util.DiagnosticsStore.init(this)
        applyAlarmIntent(intent)
        if (isFinishing) return
        com.dakareminder.app.util.DiagnosticsStore.recordAlarmActivityShown()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (spotCheckId.isNotBlank()) {
                    stopAlarmAndFinish(recordDismiss = true, spotCheckId = spotCheckId)
                } else if (reminderId.isNotBlank()) {
                    stopAlarmAndFinish(recordDismiss = false)
                } else {
                    stopAlarmAndFinish(periodIndex = periodIndex)
                }
            }
        })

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
            var signButtonLabel by remember { mutableStateOf("去官方平台打卡") }
            val title by titleState
            val message by messageState
            val canSnooze by canSnoozeState
            val currentReminderId by reminderIdState
            val currentSpotCheckId by spotCheckIdState
            val isSpotCheck = currentSpotCheckId.isNotBlank()

            LaunchedEffect(isSpotCheck) {
                signCount = ManualSignManager(this@AlarmActivity).getTodaySignCount()
                val target = withContext(Dispatchers.IO) {
                    SettingsRepository(this@AlarmActivity).signAppPackage.first()
                }
                signButtonLabel = when {
                    SettingsRepository.isManualOnly(target) -> "去官方平台打卡"
                    SettingsRepository.isWebUrl(target) -> "打开网页打卡"
                    else -> "去「${SettingsRepository.resolveShortPlatformName(this@AlarmActivity, target)}」打卡"
                }
                println("[AlarmActivity] signCount=$signCount, isSpotCheck=$isSpotCheck")
            }

            DakaTheme {
                AlarmScreen(
                    signCount = signCount,
                    title = title,
                    message = message,
                    goSignLabel = signButtonLabel,
                    canSnooze = canSnooze,
                    isScheduleReminder = currentReminderId.isNotBlank() && !isSpotCheck,
                    isSpotCheckAlert = isSpotCheck,
                    onGoSign = {
                        if (isSpotCheck) {
                            openSignAppAndFinish(periodIndex = -1, spotCheckId = currentSpotCheckId)
                        } else if (currentReminderId.isNotBlank()) {
                            lifecycleScope.launch {
                                TemporaryReminderStore(this@AlarmActivity).completeReminder(currentReminderId)
                                stopAlarmAndFinish(recordDismiss = false)
                            }
                        } else {
                            openSignAppAndFinish(periodIndex)
                        }
                    },
                    onDismiss = {
                        stopAlarmAndFinish(periodIndex = periodIndex, spotCheckId = currentSpotCheckId)
                    },
                    onSnooze = {
                        if (currentReminderId.isNotBlank()) {
                            lifecycleScope.launch {
                                TemporaryReminderStore(this@AlarmActivity).snoozeReminder(currentReminderId, 10)
                                Toast.makeText(this@AlarmActivity, "已稍后10分钟提醒", Toast.LENGTH_SHORT).show()
                                stopAlarmAndFinish(recordDismiss = false)
                            }
                        }
                    }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyAlarmIntent(intent)
        com.dakareminder.app.util.DiagnosticsStore.recordAlarmActivityShown()
    }

    private fun applyAlarmIntent(source: Intent) {
        if (source.getBooleanExtra(EXTRA_FINISH, false)) {
            closingByUser = true
            finish()
            return
        }
        closingByUser = false
        OverlayAlertService.hide(this)
        if (source.hasExtra(AlarmService.EXTRA_TITLE)) {
            titleState.value = source.getStringExtra(AlarmService.EXTRA_TITLE) ?: "打卡提醒"
        }
        if (source.hasExtra(AlarmService.EXTRA_MESSAGE)) {
            messageState.value = source.getStringExtra(AlarmService.EXTRA_MESSAGE) ?: "请及时完成今日打卡"
        }
        if (source.hasExtra(AlarmService.EXTRA_REMINDER_ID)) {
            reminderId = source.getStringExtra(AlarmService.EXTRA_REMINDER_ID) ?: ""
            reminderIdState.value = reminderId
        }
        if (source.hasExtra(AlarmService.EXTRA_CAN_SNOOZE)) {
            canSnoozeState.value = source.getBooleanExtra(AlarmService.EXTRA_CAN_SNOOZE, false)
        }
        if (source.hasExtra(AlarmService.EXTRA_PERIOD_INDEX)) {
            periodIndex = source.getIntExtra(AlarmService.EXTRA_PERIOD_INDEX, -1)
        }
        if (source.hasExtra(AlarmService.EXTRA_SPOT_CHECK_ID)) {
            spotCheckId = source.getStringExtra(AlarmService.EXTRA_SPOT_CHECK_ID) ?: ""
            spotCheckIdState.value = spotCheckId
        }
    }

    override fun onResume() {
        super.onResume()
        isInForeground = true
        OverlayAlertService.hide(this)
        println("[AlarmActivity] onResume time=${java.time.LocalDateTime.now()}")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
    }

    override fun onPause() {
        isInForeground = false
        super.onPause()
    }

    private fun openSignAppAndFinish(periodIndex: Int, spotCheckId: String = "") {
        lifecycleScope.launch {
            try {
                val selectedTarget = withContext(Dispatchers.IO) {
                    SettingsRepository(this@AlarmActivity).signAppPackage.first()
                }
                if (SettingsRepository.isManualOnly(selectedTarget)) {
                    if (spotCheckId.isNotBlank()) {
                        com.dakareminder.app.data.SignPlatformLaunchTracker.recordSpotCheck(spotCheckId, "官方平台")
                    } else {
                        com.dakareminder.app.data.SignPlatformLaunchTracker.record(periodIndex, "官方平台")
                    }
                    Toast.makeText(this@AlarmActivity, "请自行打开打卡平台，完成后返回本应用确认", Toast.LENGTH_LONG).show()
                    stopAlarmAndFinish(periodIndex = periodIndex, spotCheckId = spotCheckId)
                    return@launch
                }
                val intent = SettingsRepository.createLaunchIntent(this@AlarmActivity, selectedTarget)
                if (intent != null) {
                    val platformName = SettingsRepository.resolveShortPlatformName(this@AlarmActivity, selectedTarget)
                    if (spotCheckId.isNotBlank()) {
                        com.dakareminder.app.data.SignPlatformLaunchTracker.recordSpotCheck(spotCheckId, platformName)
                    } else {
                        com.dakareminder.app.data.SignPlatformLaunchTracker.record(periodIndex, platformName)
                    }
                    startActivity(intent)
                    stopAlarmAndFinish(periodIndex = periodIndex, spotCheckId = spotCheckId)
                } else {
                    Toast.makeText(this@AlarmActivity, "打卡平台未安装或无法打开，请在设置中重新选择", Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                println("[AlarmActivity] 打开打卡平台失败: ${e.message}")
                Toast.makeText(this@AlarmActivity, "打开打卡平台失败，请在设置中重新选择", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun stopAlarmAndFinish(
        recordDismiss: Boolean = true,
        periodIndex: Int = -1,
        spotCheckId: String = ""
    ) {
        if (closingByUser) return
        closingByUser = true
        println("[AlarmActivity] 停止闹钟并关闭")
        AlarmService.stopAlarm(applicationContext)
        lifecycleScope.launch {
            try {
                if (recordDismiss) {
                    com.dakareminder.app.util.DiagnosticsStore.recordAlarmDismissTime()
                    com.dakareminder.app.util.SignCacheManager.init(this@AlarmActivity)
                    com.dakareminder.app.util.SignCacheManager.saveLastDismissTime(System.currentTimeMillis())
                    if (spotCheckId.isNotBlank()) {
                        com.dakareminder.app.data.SpotCheckManager.rescheduleActiveTaskIfNeeded(this@AlarmActivity)
                    } else {
                        ReminderStateRepository.markPeriodDismissed(this@AlarmActivity)
                        if (periodIndex >= 0) {
                            val alreadyDone = ManualSignManager(this@AlarmActivity).isPeriodCompleted(periodIndex)
                            if (!alreadyDone) {
                                ExactAlarmScheduler.scheduleNextFollowUpAlarm(this@AlarmActivity, periodIndex)
                            }
                        }
                    }
                } else {
                    ReminderStateRepository.clearActiveSession(this@AlarmActivity)
                }
            } finally {
                finish()
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (ForcedAlarmPolicy.shouldStopAlarmOnActivityDestroy(
                isChangingConfigurations = isChangingConfigurations,
                alreadyStopped = closingByUser
            )
        ) {
            AlarmService.stopAlarm(this)
        }
    }
}

@Composable
fun AlarmScreen(
    signCount: Int,
    title: String,
    message: String,
    goSignLabel: String = "去官方平台打卡",
    canSnooze: Boolean,
    isScheduleReminder: Boolean,
    isSpotCheckAlert: Boolean = false,
    onGoSign: () -> Unit,
    onDismiss: () -> Unit,
    onSnooze: () -> Unit
) {
    var clockText by remember {
        mutableStateOf(java.time.LocalTime.now().format(java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss")))
    }
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(1000)
            clockText = java.time.LocalTime.now().format(java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss"))
        }
    }

    val infiniteTransition = rememberInfiniteTransition(label = "breathe")
    val scale by infiniteTransition.animateFloat(
        initialValue = 1.0f,
        targetValue = 1.05f,
        animationSpec = infiniteRepeatable(animation = tween(1000, easing = FastOutSlowInEasing), repeatMode = RepeatMode.Reverse),
        label = "scale"
    )

    // 限时提醒使用沉稳暖琥珀色渐变（与日常蓝紫渐变一眼区分，同时柔和不扎眼，保护公共场合隐私）
    val bgColors = if (isSpotCheckAlert) {
        listOf(Color(0xFFD97706), Color(0xFFB45309), Color(0xFF78350F))
    } else {
        listOf(Color(0xFF2196F3).copy(alpha = 0.85f), Color(0xFF9C27B0).copy(alpha = 0.72f))
    }
    val primaryBtnContainer = if (isSpotCheckAlert) Color.White else Color(0xFF4CAF50)
    val primaryBtnContent = if (isSpotCheckAlert) Color(0xFF92400E) else Color.White

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.linearGradient(colors = bgColors)
            ),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp),
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 28.dp, vertical = 20.dp)
        ) {
            Surface(
                color = Color.White.copy(alpha = 0.16f),
                shape = RoundedCornerShape(50)
            ) {
                Text(
                    text = clockText,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White
                )
            }

            Spacer(modifier = Modifier.weight(1f))

            Box(
                modifier = Modifier.size(112.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.2f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Text(text = "🔔", fontSize = 68.sp, modifier = Modifier.scale(scale))
            }

            Text(text = title, fontSize = 40.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 2)

            if (!isScheduleReminder && !isSpotCheckAlert) {
                Text(text = "当前已打卡 $signCount 次", fontSize = 22.sp, fontWeight = FontWeight.Medium, color = Color.White.copy(alpha = 0.92f))
            }

            Text(text = message, fontSize = 18.sp, color = Color.White.copy(alpha = 0.86f))

            Spacer(modifier = Modifier.weight(1f))

            Button(
                onClick = onGoSign,
                modifier = Modifier.fillMaxWidth().height(62.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = primaryBtnContainer,
                    contentColor = primaryBtnContent
                ),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text(
                    text = if (isScheduleReminder) "完成本次" else goSignLabel,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = primaryBtnContent,
                    maxLines = 1
                )
            }

            if (canSnooze) {
                OutlinedButton(
                    onClick = onSnooze,
                    modifier = Modifier.fillMaxWidth().height(54.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(text = "10分钟后提醒", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Color.White)
                }
            }

            if (!isScheduleReminder) {
                Button(
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth().height(60.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color.White.copy(alpha = 0.22f)),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(
                        text = "我知道了",
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }
            }
        }
    }
}
