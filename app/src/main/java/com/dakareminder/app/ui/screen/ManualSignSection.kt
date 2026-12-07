package com.dakareminder.app.ui.screen

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.dakareminder.app.data.ManualSignManager
import com.dakareminder.app.data.SettingsRepository
import com.dakareminder.app.util.CheckInRuleConfig
import com.dakareminder.app.util.CheckInRuleEngine
import com.dakareminder.app.util.CheckInRuleMode
import com.dakareminder.app.util.TimePeriodUtils
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.random.Random

/**
 * 今日打卡卡片（支持固定时段、早中晚+间隔、全天按次，含 4 小时冷却防误打提示与时间校准入口）
 */
@Composable
fun ManualSignSection(
    records: List<ManualSignManager.PeriodRecord>,
    totalCount: Int,
    onSignRequest: (Int) -> Unit,
    currentTime: LocalTime,
    signAppTarget: String = SettingsRepository.DEFAULT_SIGN_APP_PACKAGE,
    onLaunchPlatform: (Int) -> Unit = {},
    ruleConfig: CheckInRuleConfig = CheckInRuleConfig(),
    onCalibrateTime: (Int) -> Unit = {}
) {
    val targetCount = records.size
    val isIntervalMode = ruleConfig.resolvedMode() != CheckInRuleMode.FIXED
    val nowMillis = remember(currentTime) {
        LocalDateTime.of(LocalDate.now(), currentTime)
            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    }
    val maxAchievableCount = remember(records, nowMillis, isIntervalMode) {
        if (!isIntervalMode) {
            targetCount
        } else {
            records.count { r ->
                r.completed || (
                    !r.impossibleToday &&
                        !r.missedWindow &&
                        (r.latestDeadlineMillis == null || nowMillis < r.latestDeadlineMillis)
                    )
            }
        }
    }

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
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "今日打卡",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    if (isIntervalMode) {
                        Text(
                            text = ruleConfig.summarySubtitle(),
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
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

            // 极限时间全局状态条：展示下一档生死极限点，或提示已超时无法打满全部次数
            if (isIntervalMode && targetCount > 0 && totalCount < targetCount) {
                if (maxAchievableCount < targetCount) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        val warnMsg = if (maxAchievableCount > totalCount) {
                            "⚠️ 已超过前序最晚极限时间，今日已无法打满 ${targetCount} 次（最多可完成 ${maxAchievableCount}/${targetCount} 次），请务必守住剩余极限时间！"
                        } else {
                            "⚠️ 今日所有可打卡极限时间均已过（今日完成 ${totalCount}/${targetCount} 次），明日将恢复正常提醒。"
                        }
                        Text(
                            text = warnMsg,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                } else {
                    val nextRec = records.firstOrNull { !it.completed && !it.impossibleToday && !it.missedWindow }
                    val survMs = nextRec?.survivalDeadlineMillis
                    if (nextRec != null && survMs != null && survMs > nowMillis) {
                        val limitHm = CheckInRuleEngine.formatSurvivalDeadlineHm(survMs)
                        val remainMins = ((survMs - nowMillis + 59_999L) / 60_000L).toInt().coerceAtLeast(1)
                        val isUrgent = remainMins <= 30
                        Surface(
                            color = if (isUrgent) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = if (isUrgent) {
                                    "🚨 紧急：「${nextRec.periodName}」最晚极限 $limitHm（仅剩 ${CheckInRuleEngine.formatDurationShort(remainMins)}，超时今日无法打满 ${targetCount} 次）"
                                } else {
                                    "⏱ 「${nextRec.periodName}」最晚极限 $limitHm（距极限还剩 ${CheckInRuleEngine.formatDurationShort(remainMins)}，超过 $limitHm 今日无法打满 ${targetCount} 次）"
                                },
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                fontSize = 11.sp,
                                fontWeight = if (isUrgent) FontWeight.Bold else FontWeight.Medium,
                                color = if (isUrgent) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        }
                    }
                }
            }

            HorizontalDivider()

            records.forEach { record ->
                ManualSignPeriodItem(
                    record = record,
                    totalTargetCount = targetCount,
                    ruleConfig = ruleConfig,
                    onSign = { onSignRequest(record.periodIndex) },
                    onLaunchPlatform = { onLaunchPlatform(record.periodIndex) },
                    onCalibrateTime = { onCalibrateTime(record.periodIndex) },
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
    totalTargetCount: Int = 3,
    ruleConfig: CheckInRuleConfig = CheckInRuleConfig(),
    onSign: () -> Unit,
    onLaunchPlatform: () -> Unit = {},
    onCalibrateTime: () -> Unit = {},
    signAppTarget: String = SettingsRepository.DEFAULT_SIGN_APP_PACKAGE,
    currentTime: LocalTime
) {
    val context = LocalContext.current
    val mode = ruleConfig.resolvedMode()
    val minGapMinutes = ruleConfig.effectiveMinIntervalMinutes()
    val nowMillis = remember(currentTime) {
        LocalDateTime.of(LocalDate.now(), currentTime)
            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    }

    val isPast = if (mode == CheckInRuleMode.FIXED) {
        isPastPeriod(currentTime, record)
    } else {
        !record.completed && !record.impossibleToday &&
            (record.missedWindow || (record.latestDeadlineMillis != null && nowMillis >= record.latestDeadlineMillis))
    }

    val unlockAt = record.earliestAllowedSignMillis
    val isCooldown = !record.completed && !record.impossibleToday && !isPast &&
        unlockAt != null && nowMillis < unlockAt
    val isWaitingPrev = !record.completed && !record.impossibleToday && !isPast && record.waitingPreviousName != null
    val isWaitingPeriodStart = !record.completed && !isCooldown && !isWaitingPrev && !isPast &&
        mode == CheckInRuleMode.PERIOD_INTERVAL && record.periodIndex > 0 && minGapMinutes > 0 &&
        currentTime.isBefore(LocalTime.of(record.baseStartHour, record.baseStartMinute))

    val isInActiveWindow = !record.completed && !record.impossibleToday &&
        !isCooldown && !isWaitingPrev && !isWaitingPeriodStart && !isPast && (
            if (mode == CheckInRuleMode.FIXED) {
                isInPeriodRange(currentTime, record)
            } else {
                val endMs = record.latestDeadlineMillis ?: Long.MAX_VALUE
                nowMillis >= record.exactStartTriggerMillis && nowMillis < endMs
            }
        )

    val canConfirmNow = !record.completed && !record.impossibleToday &&
        !isCooldown && !isWaitingPrev && !isWaitingPeriodStart && !isPast

    val isManualOnly = SettingsRepository.isManualOnly(signAppTarget)
    val goButtonText = remember(signAppTarget) {
        when {
            isManualOnly -> "去官方平台"
            SettingsRepository.isWebUrl(signAppTarget) -> "打开打卡网页"
            else -> "去${SettingsRepository.resolveShortPlatformName(context, signAppTarget)}"
        }
    }

    val canBackdatePastPeriod = mode == CheckInRuleMode.PERIOD_INTERVAL && isPast
    val actionText = when {
        record.impossibleToday -> "已跨今日"
        isWaitingPrev -> "待上一项"
        isCooldown -> "未满间隔"
        isWaitingPeriodStart -> "${String.format("%02d:%02d", record.baseStartHour, record.baseStartMinute)}可打"
        isInActiveWindow -> "确认已打"
        canConfirmNow -> if (mode == CheckInRuleMode.FLEXIBLE_QUOTA) "确认打卡" else "提前确认"
        canBackdatePastPeriod -> "补记已打"
        else -> "已过时段"
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = when {
                record.completed -> MaterialTheme.colorScheme.primaryContainer
                record.impossibleToday -> MaterialTheme.colorScheme.errorContainer
                isCooldown -> MaterialTheme.colorScheme.tertiaryContainer
                isInActiveWindow -> MaterialTheme.colorScheme.errorContainer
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
                    modifier = Modifier.weight(1f),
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
                        if (isCooldown) {
                            Surface(
                                color = MaterialTheme.colorScheme.tertiary,
                                shape = RoundedCornerShape(4.dp)
                            ) {
                                Text(
                                    text = "${CheckInRuleEngine.formatMillisHm(unlockAt)} 解锁",
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    fontSize = 10.sp,
                                    color = MaterialTheme.colorScheme.onTertiary
                                )
                            }
                        } else if (isInActiveWindow) {
                            val survMs = record.survivalDeadlineMillis
                            val remainToLimitMin = if (mode != CheckInRuleMode.FIXED && survMs != null && survMs > nowMillis) {
                                ((survMs - nowMillis + 59_999L) / 60_000L).toInt().coerceAtLeast(1)
                            } else null
                            val badgeText = when {
                                mode == CheckInRuleMode.FIXED -> "当前时段"
                                remainToLimitMin != null && remainToLimitMin <= 30 -> "🚨 极限剩${remainToLimitMin}分"
                                survMs != null -> "当前可打 · 极限${CheckInRuleEngine.formatSurvivalDeadlineHm(survMs)}"
                                else -> "当前可打"
                            }
                            Surface(
                                color = MaterialTheme.colorScheme.error,
                                shape = RoundedCornerShape(4.dp)
                            ) {
                                Text(
                                    text = badgeText,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    fontSize = 10.sp,
                                    color = MaterialTheme.colorScheme.onError
                                )
                            }
                        }
                    }

                    val survMsVal = record.survivalDeadlineMillis
                    val fullSurvMsVal = record.fullTargetSurvivalMillis
                    val survHm = survMsVal?.let { CheckInRuleEngine.formatSurvivalDeadlineHm(it) }
                    val fullSurvHm = fullSurvMsVal?.let { CheckInRuleEngine.formatSurvivalDeadlineHm(it) }
                    val subLine = when {
                        record.impossibleToday -> {
                            if (record.previousSignMillis != null) {
                                "距上次(${formatTime(record.previousSignMillis)})满${CheckInRuleEngine.formatDurationShort(minGapMinutes)}已超极限截止（若实际刷脸更早请点上一条「校准时间」）"
                            } else {
                                "因前序超过最晚极限时间，今日剩余时间已不足凑满本次间隔"
                            }
                        }
                        mode != CheckInRuleMode.FIXED && isPast -> {
                            "已过最晚极限 ${survHm ?: record.baseTimeRange}（若截止前已在官方平台打完，可点右侧「补记已打」）"
                        }
                        isCooldown -> {
                            val remainMin = ((unlockAt - nowMillis + 59_999L) / 60_000L).toInt().coerceAtLeast(1)
                            val prevStr = record.previousSignMillis?.let { " · 上次${formatTime(it)}" }.orEmpty()
                            val limStr = survHm?.let { " · 极限$it" }.orEmpty()
                            "还差 ${CheckInRuleEngine.formatDurationShort(remainMin)} 满${CheckInRuleEngine.formatDurationShort(minGapMinutes)}$prevStr$limStr"
                        }
                        isWaitingPrev -> {
                            val limStr = survHm?.let { "最晚极限 $it" } ?: "参考 ${record.baseTimeRange}"
                            "请先完成「${record.waitingPreviousName}」 · $limStr"
                        }
                        isWaitingPeriodStart -> {
                            val limStr = survHm?.let { " · 最晚极限 $it" }.orEmpty()
                            "间隔已满 · 到 ${String.format("%02d:%02d", record.baseStartHour, record.baseStartMinute)} 起可打$limStr"
                        }
                        mode == CheckInRuleMode.FLEXIBLE_QUOTA -> {
                            if (!record.completed && fullSurvHm != null && survHm != null &&
                                fullSurvMsVal < survMsVal && nowMillis >= fullSurvMsVal
                            ) {
                                "已超满${totalTargetCount}次极限($fullSurvHm) · 保剩余次数最晚极限 $survHm"
                            } else if (!record.completed && survHm != null) {
                                "有效窗口：${record.timeRange} · 最晚极限 $survHm"
                            } else {
                                "有效窗口：${record.timeRange}"
                            }
                        }
                        mode == CheckInRuleMode.PERIOD_INTERVAL && !record.completed && survHm != null -> {
                            if (record.timeRange != record.baseTimeRange) {
                                "今日可打：${record.timeRange} · 最晚极限 $survHm"
                            } else {
                                "${record.timeRange} · 最晚极限 $survHm"
                            }
                        }
                        record.timeRange != record.baseTimeRange && !record.completed -> {
                            "今日可打：${record.timeRange}（原定 ${record.baseTimeRange}）"
                        }
                        else -> record.timeRange
                    }

                    Text(
                        text = subLine,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    if (record.completed && record.signTime != null) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "已于 ${formatTime(record.signTime)} 确认",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.primary
                            )
                            if (mode != CheckInRuleMode.FIXED) {
                                TextButton(
                                    onClick = onCalibrateTime,
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                    modifier = Modifier.height(24.dp)
                                ) {
                                    Text("校准时间", fontSize = 11.sp)
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.width(8.dp))

                if (record.completed) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = "已完成",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(30.dp)
                    )
                } else if (!isInActiveWindow || isManualOnly) {
                    // 冷却中 / 等待中 / 补记已打同样保持按钮可点
                    val clickableForHint = canConfirmNow || isCooldown || isWaitingPrev || isWaitingPeriodStart || record.impossibleToday || canBackdatePastPeriod
                    Button(
                        onClick = onSign,
                        enabled = clickableForHint,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (canConfirmNow) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.secondaryContainer
                            },
                            contentColor = if (canConfirmNow) {
                                MaterialTheme.colorScheme.onPrimary
                            } else {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            },
                            disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant
                        )
                    ) {
                        Text(text = actionText, fontSize = 12.sp, maxLines = 1)
                    }
                }
            }

            if (isInActiveWindow && !record.completed && !isManualOnly) {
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
                        enabled = canConfirmNow,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(text = actionText, fontSize = 13.sp, maxLines = 1)
                    }
                }
            }
        }
    }
}

private fun isInPeriodRange(currentTime: LocalTime, record: ManualSignManager.PeriodRecord): Boolean {
    return TimePeriodUtils.isInTimeRange(currentTime, record.timeRange)
}

private fun isPastPeriod(currentTime: LocalTime, record: ManualSignManager.PeriodRecord): Boolean {
    val endText = record.timeRange.substringAfter("-", missingDelimiterValue = "").trim()
    val parts = endText.split(":")
    if (parts.size != 2) return false
    val hour = parts[0].toIntOrNull() ?: return false
    val minute = parts[1].toIntOrNull() ?: return false
    val endTime = LocalTime.of(hour, minute, 59)
    return currentTime.isAfter(endTime)
}

private fun formatTime(timestamp: Long): String {
    val time = Instant.ofEpochMilli(timestamp)
        .atZone(ZoneId.systemDefault())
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
 * 验证码对话框（总和严格 <= 10；间隔模式下支持选填实际官方平台打卡时间，精准起算 4 小时间隔）
 */
@Composable
fun CaptchaDialog(
    periodName: String = "",
    onConfirm: (Int) -> Unit = {},
    onConfirmWithTime: ((Int, Long?) -> Unit)? = null,
    onDismiss: () -> Unit,
    isSubmitting: Boolean = false,
    enableActualTimePicker: Boolean = false,
    backdateBeforeMillis: Long? = null,
    title: String = if (backdateBeforeMillis != null) "补记打卡验证" else "打卡验证",
    subtitle: String = if (periodName.isBlank()) "请完成以下计算题以确认打卡" else "请完成以下计算题以确认「$periodName」打卡",
    confirmButtonText: String = if (backdateBeforeMillis != null) "确认补记" else "确认打卡"
) {
    val (num1, num2) = remember { generateCaptchaPair() }
    val correctAnswer = num1 + num2

    var userAnswer by remember { mutableStateOf("") }
    var showError by remember { mutableStateOf(false) }
    var timeError by remember { mutableStateOf<String?>(null) }

    val isBackdateOnly = backdateBeforeMillis != null
    // 实际打卡时间选择：0=刚刚, 5=5分前, 10=10分前, -1=自定义HH:mm（过点补记强制进入自定义）
    var selectedAgoMinutes by remember(isBackdateOnly) { mutableIntStateOf(if (isBackdateOnly) -1 else 0) }
    val initTime = remember(backdateBeforeMillis) {
        if (backdateBeforeMillis != null) {
            Instant.ofEpochMilli((backdateBeforeMillis - 10 * 60_000L).coerceAtLeast(0L))
                .atZone(ZoneId.systemDefault()).toLocalTime()
        } else {
            LocalTime.now()
        }
    }
    var customHour by remember(backdateBeforeMillis) { mutableStateOf(String.format("%02d", initTime.hour)) }
    var customMin by remember(backdateBeforeMillis) { mutableStateOf(String.format("%02d", initTime.minute)) }

    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(120)
        runCatching { focusRequester.requestFocus() }
    }

    Dialog(onDismissRequest = onDismiss) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = title,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold
                )

                Text(
                    text = subtitle,
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (enableActualTimePicker || isBackdateOnly) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = if (isBackdateOnly && backdateBeforeMillis != null) {
                                "请填写截止前在官方平台已完成刷脸的实际时间（须早于 ${CheckInRuleEngine.formatSurvivalDeadlineHm(backdateBeforeMillis)}）："
                            } else {
                                "在官方平台实际打卡时间（用于起算下次间隔）："
                            },
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        if (!isBackdateOnly) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                listOf(0 to "刚刚", 5 to "5分前", 10 to "10分前", -1 to "自定义").forEach { (mins, label) ->
                                    FilterChip(
                                        selected = selectedAgoMinutes == mins,
                                        onClick = {
                                            selectedAgoMinutes = mins
                                            timeError = null
                                        },
                                        label = { Text(label, fontSize = 11.sp, maxLines = 1) },
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                        if (selectedAgoMinutes == -1) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                OutlinedTextField(
                                    value = customHour,
                                    onValueChange = {
                                        customHour = it.filter(Char::isDigit).take(2)
                                        timeError = null
                                    },
                                    label = { Text("时(0-23)", fontSize = 11.sp) },
                                    modifier = Modifier.width(92.dp),
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                                )
                                Text(" : ", fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 6.dp))
                                OutlinedTextField(
                                    value = customMin,
                                    onValueChange = {
                                        customMin = it.filter(Char::isDigit).take(2)
                                        timeError = null
                                    },
                                    label = { Text("分(0-59)", fontSize = 11.sp) },
                                    modifier = Modifier.width(92.dp),
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                                )
                            }
                        }
                        if (timeError != null) {
                            Text(
                                text = timeError!!,
                                color = MaterialTheme.colorScheme.error,
                                fontSize = 12.sp
                            )
                        }
                    }
                }

                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer
                    )
                ) {
                    Text(
                        text = "$num1 + $num2 = ?",
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 18.dp),
                        fontSize = 30.sp,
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
                    label = { Text("请输入计算结果") },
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
                            if (answer != correctAnswer) {
                                showError = true
                                userAnswer = ""
                                return@Button
                            }

                            var customTs: Long? = null
                            if (enableActualTimePicker || isBackdateOnly) {
                                if (!isBackdateOnly && selectedAgoMinutes > 0) {
                                    val candidate = System.currentTimeMillis() - selectedAgoMinutes * 60_000L
                                    val startOfToday = LocalDateTime.of(LocalDate.now(), LocalTime.MIN)
                                        .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                                    customTs = candidate.coerceAtLeast(startOfToday)
                                } else if (isBackdateOnly || selectedAgoMinutes == -1) {
                                    val h = customHour.toIntOrNull()
                                    val m = customMin.toIntOrNull()
                                    if (h == null || m == null || h !in 0..23 || m !in 0..59) {
                                        timeError = "请输入有效的时(0-23)和分(0-59)"
                                        return@Button
                                    }
                                    val dt = LocalDateTime.of(LocalDate.now(), LocalTime.of(h, m))
                                    val candidate = dt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                                    if (candidate > System.currentTimeMillis() + 60_000L) {
                                        timeError = "实际打卡时间不能晚于当前时间"
                                        return@Button
                                    }
                                    if (backdateBeforeMillis != null && candidate >= backdateBeforeMillis) {
                                        timeError = "补记时间必须早于本次极限截止 ${CheckInRuleEngine.formatSurvivalDeadlineHm(backdateBeforeMillis)}"
                                        return@Button
                                    }
                                    customTs = candidate
                                }
                            }

                            if (onConfirmWithTime != null) {
                                onConfirmWithTime(correctAnswer, customTs)
                            } else {
                                onConfirm(correctAnswer)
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

/**
 * 校准已完成打卡项的实际打卡时间弹窗
 */
@Composable
fun CalibrateSignTimeDialog(
    record: ManualSignManager.PeriodRecord,
    onConfirm: (Long) -> Unit,
    onDismiss: () -> Unit
) {
    val initialLocal = remember(record.signTime) {
        val ts = record.signTime ?: System.currentTimeMillis()
        Instant.ofEpochMilli(ts).atZone(ZoneId.systemDefault()).toLocalTime()
    }
    var hourText by remember(record.signTime) { mutableStateOf(String.format("%02d", initialLocal.hour)) }
    var minText by remember(record.signTime) { mutableStateOf(String.format("%02d", initialLocal.minute)) }
    var localError by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("校准「${record.periodName}」实际打卡时间") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "请填写您在官方平台（如移矫通）实际完成刷脸打卡的时间，系统将据此重新计算后续 4 小时间隔与精确闹钟：",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    OutlinedTextField(
                        value = hourText,
                        onValueChange = {
                            hourText = it.filter(Char::isDigit).take(2)
                            localError = null
                        },
                        label = { Text("时(0-23)") },
                        modifier = Modifier.width(100.dp),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                    )
                    Text(" : ", fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 8.dp))
                    OutlinedTextField(
                        value = minText,
                        onValueChange = {
                            minText = it.filter(Char::isDigit).take(2)
                            localError = null
                        },
                        label = { Text("分(0-59)") },
                        modifier = Modifier.width(100.dp),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                    )
                }
                if (localError != null) {
                    Text(text = localError!!, fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                val h = hourText.toIntOrNull()
                val m = minText.toIntOrNull()
                if (h == null || m == null || h !in 0..23 || m !in 0..59) {
                    localError = "请输入有效的时(0-23)和分(0-59)"
                    return@Button
                }
                val ts = LocalDateTime.of(LocalDate.now(), LocalTime.of(h, m))
                    .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                if (ts > System.currentTimeMillis() + 60_000L) {
                    localError = "不能设置晚于当前的时间"
                    return@Button
                }
                onConfirm(ts)
            }) {
                Text("保存校准")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}
