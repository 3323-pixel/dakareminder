package com.example.dakav2.ui.screen

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.dakav2.model.SignStatus
import com.example.dakav2.util.AppConstants
import com.example.dakav2.util.SignChecker
import com.example.dakav2.util.TimePeriodUtils
import com.example.dakav2.util.ReminderCountdown
import java.time.LocalTime
import java.time.format.DateTimeFormatter

@Composable
fun HomeScreen(
    signStatus: SignStatus?,
    isLoading: Boolean,
    errorMessage: String?,
    onRefresh: () -> Unit,
    onTestNotification: () -> Unit = {},
    testCountdown: Int = 0,
    timePeriods: List<com.example.dakav2.data.TimePeriodSettings.PeriodConfig> = emptyList(),
    checkIntervalMinutes: Int = AppConstants.CHECK_INTERVAL_MINUTES,
    isManualMode: Boolean = false,
    manualRecords: List<com.example.dakav2.data.ManualSignManager.PeriodRecord> = emptyList()
) {
    // 获取状态栏高度
    val statusBarHeight = WindowInsets.statusBars.asPaddingValues(LocalDensity.current).calculateTopPadding()

    var currentTime by remember { mutableStateOf(LocalTime.now()) }
    var lastUpdateTime by remember { mutableStateOf<LocalTime?>(null) }
    val displayPeriods = if (timePeriods.isNotEmpty()) {
        timePeriods
    } else {
        com.example.dakav2.data.TimePeriodSettings.DEFAULT_PERIODS
    }

    LaunchedEffect(displayPeriods) {
        val summary = displayPeriods.joinToString { "${it.index}:${it.name} ${it.getTimeRange()}" }
        println("[HomeScreen] displayPeriods: $summary")
    }

    // 每秒更新时间
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(1000)
            currentTime = LocalTime.now()
        }
    }

    // 当刷新成功且有数据时，更新最后更新时间
    LaunchedEffect(signStatus) {
        if (signStatus != null && !isLoading) {
            lastUpdateTime = LocalTime.now()
        }
    }

    val signCount = if (isManualMode) {
        manualRecords.count { it.completed }
    } else {
        signStatus?.data?.signCount ?: 0
    }
    val allCount = if (isManualMode) {
        manualRecords.size
    } else {
        signStatus?.data?.allCount ?: 3
    }
    val completedFlags = if (isManualMode) {
        BooleanArray(manualRecords.size) { idx ->
            manualRecords.getOrNull(idx)?.completed == true
        }
    } else {
        booleanArrayOf(
            signStatus?.data?.index0Submit == true,
            signStatus?.data?.index1Submit == true,
            signStatus?.data?.index2Submit == true
        )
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

    val scrollState = rememberScrollState()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(top = statusBarHeight, bottom = 80.dp)  // 顶部状态栏高度 + 底部导航栏高度
            .padding(horizontal = 16.dp)
            .imePadding(),
        horizontalAlignment = Alignment.CenterHorizontally,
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
                    text = "备份提醒 · 每${checkIntervalMinutes}分钟检查",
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
                if (signCount < allCount) {
                    val nextReminderTime = ReminderCountdown.calculateNextReminderText(
                        currentTime,
                        allCount,
                        signCount,
                        completedFlags,
                        effectivePeriods,
                        checkIntervalMinutes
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

        // 今日打卡进度
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = when {
                    signCount == allCount -> MaterialTheme.colorScheme.primaryContainer
                    signCount == 0 -> MaterialTheme.colorScheme.errorContainer
                    else -> MaterialTheme.colorScheme.secondaryContainer
                }
            )
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "今日打卡",
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "$signCount / $allCount",
                        fontSize = 36.sp,
                        fontWeight = FontWeight.Bold,
                        color = when {
                            signCount == allCount -> MaterialTheme.colorScheme.primary
                            signCount == 0 -> MaterialTheme.colorScheme.error
                            else -> MaterialTheme.colorScheme.tertiary
                        }
                    )
                }

                Text(
                    text = SignChecker.getSignStatusDescription(signCount),
                    fontSize = 14.sp,
                    color = when {
                        signCount == allCount -> MaterialTheme.colorScheme.onPrimaryContainer
                        signCount == 0 -> MaterialTheme.colorScheme.onErrorContainer
                        else -> MaterialTheme.colorScheme.onSecondaryContainer
                    }
                )
            }
        }

        // 提醒规则卡片
        ReminderRulesCard(currentTime, signCount, allCount, displayPeriods)

        DiagnosticsCard()

        // 倒计时卡片
        CountdownCard(currentTime, signCount, allCount, displayPeriods)

        // 打卡详情（移到这里，避免被底部遮挡）
        if (signStatus != null) {
            Card(
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "打卡详情",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    SignItem("早上", signStatus.data.index0Submit, signStatus.data.index0OutTime, signStatus.data.index0OutCity)
                    SignItem("下午", signStatus.data.index1Submit, signStatus.data.index1OutTime, signStatus.data.index1OutCity)
                    SignItem("晚上", signStatus.data.index2Submit, signStatus.data.index2OutTime, signStatus.data.index2OutCity)
                }
            }
        }

        // 状态信息
        if (isLoading) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp))
                Text("正在刷新...")
            }
        } else if (errorMessage != null) {
            Text(
                text = errorMessage,
                color = MaterialTheme.colorScheme.error,
                fontSize = 12.sp
            )
        } else if (signStatus != null) {
            lastUpdateTime?.let { updateTime ->
                Text(
                    text = "最后更新: ${updateTime.format(DateTimeFormatter.ofPattern("HH:mm:ss"))}",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp
                )
            }
        }

        // 刷新按钮和测试按钮
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 16.dp),  // 底部额外留白，避免被导航栏遮挡
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Button(
                onClick = onRefresh,
                modifier = Modifier
                    .weight(1f)
                    .height(56.dp),  // 增加按钮高度
                enabled = !isLoading,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary
                )
            ) {
                if (isLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(24.dp),
                        color = MaterialTheme.colorScheme.onPrimary,
                        strokeWidth = 2.dp
                    )
                } else {
                    Text("刷新状态", fontSize = 16.sp, fontWeight = FontWeight.Medium)
                }
            }

            Button(
                onClick = onTestNotification,
                modifier = Modifier
                    .weight(1f)
                    .height(56.dp),  // 增加按钮高度
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (testCountdown > 0) {
                        MaterialTheme.colorScheme.tertiary
                    } else {
                        MaterialTheme.colorScheme.secondary
                    }
                ),
                enabled = testCountdown == 0
            ) {
                if (testCountdown > 0) {
                    Text("${testCountdown}秒后提醒", fontSize = 16.sp, fontWeight = FontWeight.Medium)
                } else {
                    Text("测试提醒", fontSize = 16.sp, fontWeight = FontWeight.Medium)
                }
            }
        }

        // 底部额外留白，确保按钮不被导航栏遮挡
        Spacer(modifier = Modifier.height(80.dp))
    }
}

@Composable
fun ReminderRulesCard(
    currentTime: LocalTime,
    signCount: Int,
    allCount: Int,
    timePeriods: List<com.example.dakav2.data.TimePeriodSettings.PeriodConfig>
) {
    // 将自定义时间段转换为 SignChecker.TimePeriod
    val periods = if (timePeriods.isNotEmpty()) {
        timePeriods.map { config ->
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
    } else {
        SignChecker.getAllPeriods()
    }

    Card(
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "提醒规则",
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            periods.forEach { period ->
                // 检查时段是否活跃（在时间范围内）
                val isActive = period.isActive(currentTime)
                // 简化判断：如果在时段内，就显示需要提醒（UI展示用）
                val shouldNotify = isActive

                RuleItem(
                    timeRange = "${String.format("%02d", period.startHour)}:${String.format("%02d", period.startMinute)} - ${String.format("%02d", period.endHour)}:${String.format("%02d", period.endMinute)}",
                    shouldNotify = shouldNotify,
                    isActive = isActive,
                    periodName = period.name
                )
            }
        }
    }
}

@Composable
fun RuleItem(
    timeRange: String,
    shouldNotify: Boolean,
    isActive: Boolean,
    periodName: String = ""
) {
    val infiniteTransition = rememberInfiniteTransition(label = "pulse")
    val alpha by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = 0.3f,
        animationSpec = infiniteRepeatable(
            animation = tween(1000, easing = LinearEasing),
            repeatMode = androidx.compose.animation.core.RepeatMode.Reverse
        ),
        label = "alpha"
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (isActive && shouldNotify) {
                    Modifier.alpha(alpha)
                } else {
                    Modifier
                }
            )
            .background(
                when {
                    isActive && shouldNotify -> MaterialTheme.colorScheme.errorContainer
                    !shouldNotify -> MaterialTheme.colorScheme.surfaceVariant
                    else -> MaterialTheme.colorScheme.surface
                },
                RoundedCornerShape(8.dp)
            )
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column {
            if (periodName.isNotEmpty()) {
                Text(
                    text = periodName,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (isActive && shouldNotify) {
                        MaterialTheme.colorScheme.onErrorContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
            Text(
                text = timeRange,
                fontSize = 13.sp,
                color = if (isActive && shouldNotify) {
                    MaterialTheme.colorScheme.onErrorContainer
                } else {
                    MaterialTheme.colorScheme.onSurface
                }
            )
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (!shouldNotify) {
                Text(
                    text = "已完成",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.primary
                )
            } else if (isActive) {
                Text(
                    text = "当前时段",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.error
                )
            } else {
                Text(
                    text = "待打卡",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
fun CountdownCard(
    currentTime: LocalTime,
    signCount: Int,
    allCount: Int,
    timePeriods: List<com.example.dakav2.data.TimePeriodSettings.PeriodConfig>
) {
    // 每秒更新倒计时
    var countdown by remember {
        mutableStateOf(if (signCount < allCount) "计算中..." else "已完成")
    }

    LaunchedEffect(signCount, timePeriods) {
        while (true) {
            kotlinx.coroutines.delay(1000)
            if (signCount < allCount) {
                // 使用自定义时间段计算时间
                val duration = calculateNextSignDuration(signCount, timePeriods)
                val hours = duration.toHours()
                val minutes = duration.toMinutes() % 60
                val seconds = duration.seconds % 60

                countdown = when {
                    hours > 99 -> "99+小时"
                    hours > 0 -> "${hours}时${minutes}分${seconds}秒"
                    minutes > 0 -> "${minutes}分${seconds}秒"
                    else -> "${seconds}秒"
                }
            } else {
                countdown = "已完成"
            }
        }
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (signCount < allCount) {
                MaterialTheme.colorScheme.tertiaryContainer
            } else {
                MaterialTheme.colorScheme.primaryContainer
            }
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = if (signCount < allCount) "当前时段剩余时间" else "今日打卡完成",
                fontSize = 14.sp,
                color = if (signCount < allCount) {
                    MaterialTheme.colorScheme.onTertiaryContainer
                } else {
                    MaterialTheme.colorScheme.onPrimaryContainer
                }
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = countdown,
                fontSize = 32.sp,
                fontWeight = FontWeight.Bold,
                color = if (signCount < allCount) {
                    MaterialTheme.colorScheme.tertiary
                } else {
                    MaterialTheme.colorScheme.primary
                }
            )
        }
    }
}

@Composable
fun SignItem(
    label: String,
    isSubmit: Boolean,
    isOutTime: Boolean,
    isOutCity: Boolean
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            fontSize = 13.sp
        )

        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (isOutTime) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(4.dp)
                ) {
                    Text(
                        text = "超时",
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
            }
            if (isOutCity) {
                Surface(
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    shape = RoundedCornerShape(4.dp)
                ) {
                    Text(
                        text = "外地",
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                }
            }
            Surface(
                color = if (isSubmit) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceVariant
                },
                shape = RoundedCornerShape(4.dp)
            ) {
                Text(
                    text = if (isSubmit) "已打卡" else "未打卡",
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    fontSize = 11.sp,
                    color = if (isSubmit) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    fontWeight = if (isSubmit) FontWeight.Bold else FontWeight.Normal
                )
            }
        }
    }
}

/**
 * 计算并记住下次提醒时间
 * 后台任务每20分钟执行一次（0分、20分、40分）
 * 计算距离下一个20分钟整点的时间
 */

/**
 * 计算下次打卡时间（使用自定义时间段）
 */
private fun calculateNextSignDuration(
    signCount: Int,
    timePeriods: List<com.example.dakav2.data.TimePeriodSettings.PeriodConfig>
): java.time.Duration {
    val now = java.time.LocalDateTime.now()
    val localTime = java.time.LocalTime.now()
    val today = java.time.LocalDate.now()

    if (signCount >= timePeriods.size) return java.time.Duration.ZERO

    val period = timePeriods.getOrNull(signCount) ?: return java.time.Duration.ZERO

    return when {
        // 还没到时段开始
        localTime.isBefore(java.time.LocalTime.of(period.startHour, period.startMinute)) -> {
            val start = java.time.LocalDateTime.of(today, java.time.LocalTime.of(period.startHour, period.startMinute))
            java.time.Duration.between(now, start)
        }
        // 在时段内
        !localTime.isBefore(java.time.LocalTime.of(period.startHour, period.startMinute)) &&
        !localTime.isAfter(java.time.LocalTime.of(period.endHour, period.endMinute)) -> {
            val end = java.time.LocalDateTime.of(today, java.time.LocalTime.of(period.endHour, period.endMinute))
            java.time.Duration.between(now, end)
        }
        // 时段已过，计算到下一个时段
        else -> {
            val nextPeriod = timePeriods.getOrNull(signCount + 1)
            if (nextPeriod != null) {
                val nextStart = java.time.LocalDateTime.of(today, java.time.LocalTime.of(nextPeriod.startHour, nextPeriod.startMinute))
                java.time.Duration.between(now, nextStart)
            } else {
                // 今天没有下一个时段了，到明天第一个时段
                val tomorrowFirst = java.time.LocalDateTime.of(today.plusDays(1), java.time.LocalTime.of(timePeriods[0].startHour, timePeriods[0].startMinute))
                java.time.Duration.between(now, tomorrowFirst)
            }
        }
    }
}
