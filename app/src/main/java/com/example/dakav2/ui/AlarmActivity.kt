package com.example.dakav2.ui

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
import com.example.dakav2.service.AlarmService
import com.example.dakav2.ui.theme.DakaTheme
import com.example.dakav2.util.SignCacheManager
import com.example.dakav2.data.ManualSignManager
import com.example.dakav2.data.SettingsRepository
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first

class AlarmActivity : ComponentActivity() {

    companion object {
        private const val WECHAT_PACKAGE = "com.tencent.mm"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        println("[AlarmActivity] onCreate time=${java.time.LocalDateTime.now()}")
        com.example.dakav2.util.DiagnosticsStore.init(this)
        com.example.dakav2.util.DiagnosticsStore.recordAlarmActivityShown()

        val title = intent.getStringExtra(com.example.dakav2.service.AlarmService.EXTRA_TITLE) ?: "打卡提醒"
        val message = intent.getStringExtra(com.example.dakav2.service.AlarmService.EXTRA_MESSAGE) ?: "请及时完成今日打卡"

        // 设置全屏和唤醒屏幕 - 多种方式确保能够显示
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
            // 解锁屏幕（如果需要）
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

        // 设置屏幕常亮和全屏
        window.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_ALLOW_LOCK_WHILE_SCREEN_ON
        )

        // 从缓存读取打卡次数
        SignCacheManager.init(this)
        val signCount = runBlocking {
            val isManualMode = SettingsRepository(this@AlarmActivity).isManualMode.first()
            val count = if (isManualMode) {
                ManualSignManager(this@AlarmActivity).getTodaySignCount()
            } else {
                SignCacheManager.getCachedSignCount()
            }
            println("[AlarmActivity] isManualMode=$isManualMode, signCount=$count")
            count
        }

        println("[AlarmActivity] 从缓存读取打卡次数: $signCount")

        setContent {
            DakaTheme {
                AlarmScreen(
                    signCount = signCount,
                    title = title,
                    message = message,
                    onGoSign = { openMiniProgramAndFinish() },
                    onDismiss = { stopAlarmAndFinish() }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        println("[AlarmActivity] onResume time=${java.time.LocalDateTime.now()}")
        // 确保 Activity 显示在最前面
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
    }

    private fun openMiniProgramAndFinish() {
        println("[AlarmActivity] 打开微信")
        try {
            val intent = packageManager.getLaunchIntentForPackage(WECHAT_PACKAGE)
            if (intent != null) {
                startActivity(intent)
                stopAlarmAndFinish()
            } else {
                Toast.makeText(this, "请先安装微信", Toast.LENGTH_SHORT).show()
            }
        } catch (e: Exception) {
            println("[AlarmActivity] 打开微信失败: ${e.message}")
            Toast.makeText(this, "打开微信失败", Toast.LENGTH_SHORT).show()
        }
    }

    private fun stopAlarmAndFinish() {
        println("[AlarmActivity] 停止闹钟并关闭")
        com.example.dakav2.util.DiagnosticsStore.recordAlarmDismissTime()
        com.example.dakav2.util.SignCacheManager.init(this)
        com.example.dakav2.util.SignCacheManager.saveLastDismissTime(System.currentTimeMillis())
        // 停止闹钟服务
        AlarmService.stopAlarm(this)
        // 结束Activity
        finish()
    }

    override fun onDestroy() {
        super.onDestroy()
        // 确保闹钟服务停止
        AlarmService.stopAlarm(this)
    }
}

@Composable
fun AlarmScreen(
    signCount: Int,
    title: String,
    message: String,
    onGoSign: () -> Unit,
    onDismiss: () -> Unit
) {
    var isAnimating by remember { mutableStateOf(false) }

    // 呼吸动画
    val infiniteTransition = rememberInfiniteTransition(label = "breathe")
    val scale by infiniteTransition.animateFloat(
        initialValue = 1.0f,
        targetValue = 1.05f,
        animationSpec = infiniteRepeatable(
            animation = tween(1000, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "scale"
    )

    val alpha by infiniteTransition.animateFloat(
        initialValue = 0.7f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(1000, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "alpha"
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.linearGradient(
                    colors = listOf(
                        Color(0xFF2196F3).copy(alpha = 0.8f),  // 蓝色
                        Color(0xFF9C27B0).copy(alpha = 0.6f)   // 紫色
                    ),
                    start = androidx.compose.ui.geometry.Offset(0f, 0f),
                    end = androidx.compose.ui.geometry.Offset(
                        Float.POSITIVE_INFINITY,
                        Float.POSITIVE_INFINITY
                    )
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

            // 铃铃图标，缓慢呼吸动画
            Box(
                modifier = Modifier
                    .size(120.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.2f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "🔔",
                    fontSize = 80.sp,
                    modifier = Modifier.scale(scale)
                )
            }

            // 标题
            Text(
                text = title,
                fontSize = 48.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )

            // 打卡次数
            Text(
                text = "当前已打卡 $signCount 次",
                fontSize = 24.sp,
                fontWeight = FontWeight.Medium,
                color = Color.White.copy(alpha = 0.9f)
            )

            // 提示信息
            Text(
                text = message,
                fontSize = 20.sp,
                color = Color.White.copy(alpha = 0.8f)
            )

            Spacer(modifier = Modifier.weight(1f))

            // 去打卡按钮（主按钮）
            Button(
                onClick = onGoSign,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFF4CAF50)
                ),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text(
                    text = "去打卡",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
            }

            // 我知道了按钮（次要按钮）
            Button(
                onClick = onDismiss,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color.White.copy(alpha = 0.2f)
                ),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text(
                    text = "我知道了",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }

    LaunchedEffect(Unit) {
        isAnimating = true
    }
}
