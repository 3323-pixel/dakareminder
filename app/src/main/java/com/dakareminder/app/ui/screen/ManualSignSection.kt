package com.dakareminder.app.ui.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.dakareminder.app.data.ManualSignManager
import java.time.LocalTime
import com.dakareminder.app.util.TimePeriodUtils
import java.time.format.DateTimeFormatter
import kotlin.random.Random

/**
 * 手动打卡部分UI
 */
@Composable
fun ManualSignSection(
    records: List<ManualSignManager.PeriodRecord>,
    totalCount: Int,
    onSignRequest: (Int) -> Unit,
    currentTime: LocalTime
) {
    val targetCount = records.size
    Card(
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "手动打卡",
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )

            // 打卡进度
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "今日进度",
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "$totalCount / $targetCount",
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    color = when (totalCount) {
                        targetCount -> MaterialTheme.colorScheme.primary
                        0 -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.tertiary
                    }
                )
            }

            HorizontalDivider()

            // 各时段打卡按钮
            records.forEach { record ->
                ManualSignPeriodItem(
                    record = record,
                    onSign = { onSignRequest(record.periodIndex) },
                    currentTime = currentTime
                )
            }
        }
    }
}

@Composable
fun ManualSignPeriodItem(
    record: ManualSignManager.PeriodRecord,
    onSign: () -> Unit,
    currentTime: LocalTime
) {
    val isInPeriod = isInPeriodRange(currentTime, record)
    val canConfirm = !isPastPeriod(currentTime, record)
    val actionText = when {
        isInPeriod -> "立即打卡"
        canConfirm -> "提前确认"
        else -> "已过时段"
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = when {
                record.completed -> MaterialTheme.colorScheme.primaryContainer
                isInPeriod -> MaterialTheme.colorScheme.tertiaryContainer
                else -> MaterialTheme.colorScheme.surfaceVariant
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
            Column(
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = record.periodName,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                    if (isInPeriod && !record.completed) {
                        Surface(
                            color = MaterialTheme.colorScheme.tertiary,
                            shape = RoundedCornerShape(4.dp)
                        ) {
                            Text(
                                text = "当前时段",
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.onTertiary
                            )
                        }
                    }
                }

                Text(
                    text = record.timeRange,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (record.completed && record.signTime != null) {
                    Text(
                        text = "已于 ${formatTime(record.signTime)} 打卡",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            if (record.completed) {
                Icon(
                    imageVector = Icons.Default.CheckCircle,
                    contentDescription = "已完成",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(32.dp)
                )
            } else {
                Button(
                    onClick = onSign,
                    enabled = canConfirm,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                ) {
                    Text(
                        text = actionText,
                        fontSize = 14.sp
                    )
                }
            }
        }
    }
}

/**
 * 判断当前时间是否在时段范围内
 */
private fun isInPeriodRange(currentTime: LocalTime, record: ManualSignManager.PeriodRecord): Boolean {
    return TimePeriodUtils.isInTimeRange(currentTime, record.timeRange)
}

private fun isPastPeriod(currentTime: LocalTime, record: ManualSignManager.PeriodRecord): Boolean {
    val endText = record.timeRange.substringAfter("-", missingDelimiterValue = "").trim()
    val parts = endText.split(":")
    if (parts.size != 2) return false
    val hour = parts[0].toIntOrNull() ?: return false
    val minute = parts[1].toIntOrNull() ?: return false
    val endTime = LocalTime.of(hour, minute)
    return currentTime.isAfter(endTime)
}

/**
 * 格式化时间
 */
private fun formatTime(timestamp: Long): String {
    val time = java.time.Instant.ofEpochMilli(timestamp)
        .atZone(java.time.ZoneId.systemDefault())
        .toLocalTime()
    return time.format(DateTimeFormatter.ofPattern("HH:mm"))
}

/**
 * 验证码对话框
 */
@Composable
fun CaptchaDialog(
    periodName: String,
    onConfirm: (Int) -> Unit,
    onDismiss: () -> Unit,
    isSubmitting: Boolean = false
) {
    val num1 = remember { Random.nextInt(1, 10) }
    val num2 = remember { Random.nextInt(1, 10) }
    val correctAnswer = num1 + num2

    var userAnswer by remember { mutableStateOf("") }
    var showError by remember { mutableStateOf(false) }

    Dialog(onDismissRequest = onDismiss) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Text(
                    text = "打卡验证",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold
                )

                Text(
                    text = "请完成以下计算题以确认打卡",
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                // 验证码题目
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer
                    )
                ) {
                    Text(
                        text = "$num1 + $num2 = ?",
                        modifier = Modifier.padding(24.dp),
                        fontSize = 32.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                // 输入框
                OutlinedTextField(
                    value = userAnswer,
                    onValueChange = {
                        userAnswer = it
                        showError = false
                    },
                    label = { Text("请输入答案") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    isError = showError
                )

                if (showError) {
                    Text(
                        text = "答案错误，请重试",
                        color = MaterialTheme.colorScheme.error,
                        fontSize = 12.sp
                    )
                }

                // 按钮
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("取消")
                    }

                    Button(
                        onClick = {
                            val answer = userAnswer.toIntOrNull()
                            if (answer == correctAnswer) {
                                onConfirm(correctAnswer)
                            } else {
                                showError = true
                            }
                        },
                        modifier = Modifier.weight(1f),
                        enabled = userAnswer.isNotEmpty() && !isSubmitting
                    ) {
                        Text(if (isSubmitting) "提交中..." else "确认打卡")
                    }
                }
            }
        }
    }
}
