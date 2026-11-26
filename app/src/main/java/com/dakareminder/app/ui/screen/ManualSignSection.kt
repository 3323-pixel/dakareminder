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

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import com.dakareminder.app.data.SettingsRepository

/**
 * 今日打卡卡片（整合当前时段高亮 + 直达外部平台 + 验证码确认闭环）
 */
@Composable
fun ManualSignSection(
    records: List<ManualSignManager.PeriodRecord>,
    totalCount: Int,
    onSignRequest: (Int) -> Unit,
    currentTime: LocalTime,
    signAppTarget: String = SettingsRepository.DEFAULT_SIGN_APP_PACKAGE,
    onLaunchPlatform: (Int) -> Unit = {}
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
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "今日打卡",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "$totalCount / $targetCount",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = when {
                        targetCount > 0 && totalCount >= targetCount -> MaterialTheme.colorScheme.primary
                        totalCount == 0 -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.tertiary
                    }
                )
            }

            HorizontalDivider()

            records.forEach { record ->
                ManualSignPeriodItem(
                    record = record,
                    onSign = { onSignRequest(record.periodIndex) },
                    onLaunchPlatform = { onLaunchPlatform(record.periodIndex) },
                    signAppTarget = signAppTarget,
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
    onLaunchPlatform: () -> Unit = {},
    signAppTarget: String = SettingsRepository.DEFAULT_SIGN_APP_PACKAGE,
    currentTime: LocalTime
) {
    val context = LocalContext.current
    val isInPeriod = isInPeriodRange(currentTime, record)
    val canConfirm = !isPastPeriod(currentTime, record)
    val isManualOnly = SettingsRepository.isManualOnly(signAppTarget)
    val goButtonText = remember(signAppTarget) {
        when {
            isManualOnly -> "去官方平台"
            SettingsRepository.isWebUrl(signAppTarget) -> "打开打卡网页"
            else -> "去${SettingsRepository.resolveShortPlatformName(context, signAppTarget)}"
        }
    }
    val actionText = when {
        isInPeriod -> "确认已打"
        canConfirm -> "提前确认"
        else -> "已过时段"
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = when {
                record.completed -> MaterialTheme.colorScheme.primaryContainer
                isInPeriod -> MaterialTheme.colorScheme.errorContainer
                else -> MaterialTheme.colorScheme.surfaceVariant
            }
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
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
                                color = MaterialTheme.colorScheme.error,
                                shape = RoundedCornerShape(4.dp)
                            ) {
                                Text(
                                    text = "当前时段",
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    fontSize = 10.sp,
                                    color = MaterialTheme.colorScheme.onError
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
                            text = "已于 ${formatTime(record.signTime)} 确认",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                if (record.completed) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = "已完成",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(30.dp)
                    )
                } else if (!isInPeriod || isManualOnly) {
                    Button(
                        onClick = onSign,
                        enabled = canConfirm,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant
                        )
                    ) {
                        Text(text = actionText, fontSize = 13.sp)
                    }
                }
            }

            if (isInPeriod && !record.completed && !isManualOnly) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onLaunchPlatform,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(text = goButtonText, fontSize = 13.sp, maxLines = 1)
                    }
                    Button(
                        onClick = onSign,
                        enabled = canConfirm,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(text = actionText, fontSize = 13.sp, maxLines = 1)
                    }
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

internal val CAPTCHA_PAIRS_SUM_AT_MOST_TEN: List<Pair<Int, Int>> = buildList {
    for (a in 1..9) {
        for (b in 1..(10 - a)) {
            add(a to b)
        }
    }
}

internal fun generateCaptchaPair(random: Random = Random): Pair<Int, Int> =
    CAPTCHA_PAIRS_SUM_AT_MOST_TEN[random.nextInt(CAPTCHA_PAIRS_SUM_AT_MOST_TEN.size)]

/**
 * 验证码对话框（总和严格 <= 10，支持打卡确认与关键开关防误触）
 */
@Composable
fun CaptchaDialog(
    periodName: String = "",
    onConfirm: (Int) -> Unit,
    onDismiss: () -> Unit,
    isSubmitting: Boolean = false,
    title: String = "打卡验证",
    subtitle: String = if (periodName.isBlank()) "请完成以下计算题以确认打卡" else "请完成以下计算题以确认「$periodName」打卡",
    confirmButtonText: String = "确认打卡"
) {
    val (num1, num2) = remember { generateCaptchaPair() }
    val correctAnswer = num1 + num2

    var userAnswer by remember { mutableStateOf("") }
    var showError by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(120)
        runCatching { focusRequester.requestFocus() }
    }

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
                    text = title,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold
                )

                Text(
                    text = subtitle,
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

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

                OutlinedTextField(
                    value = userAnswer,
                    onValueChange = { raw ->
                        userAnswer = raw.filter { it.isDigit() }.take(2)
                        showError = false
                    },
                    label = { Text("请输入答案") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester),
                    singleLine = true,
                    isError = showError,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                )

                if (showError) {
                    Text(
                        text = "答案错误，已清空，请重新输入",
                        color = MaterialTheme.colorScheme.error,
                        fontSize = 12.sp
                    )
                }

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
                                userAnswer = ""
                            }
                        },
                        modifier = Modifier.weight(1f),
                        enabled = userAnswer.isNotEmpty() && !isSubmitting
                    ) {
                        Text(if (isSubmitting) "提交中..." else confirmButtonText)
                    }
                }
            }
        }
    }
}
