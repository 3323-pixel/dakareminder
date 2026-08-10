package com.example.dakav2.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.dakav2.util.SignChecker
import java.time.LocalTime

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
