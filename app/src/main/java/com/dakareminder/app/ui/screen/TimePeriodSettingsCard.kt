package com.dakareminder.app.ui.screen

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.dakareminder.app.data.TimePeriodSettings
import com.dakareminder.app.util.CheckInRuleConfig
import com.dakareminder.app.util.CheckInRuleEngine
import com.dakareminder.app.util.CheckInRuleMode

/**
 * 打卡规则与时间段设置卡片（支持固定时段、早中晚+间隔、全天按次）
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimePeriodSettingsCard(
    periods: List<TimePeriodSettings.PeriodConfig>,
    ruleConfig: CheckInRuleConfig = CheckInRuleConfig(),
    onSaveRuleConfig: (CheckInRuleConfig, Boolean) -> Unit = { _, _ -> },
    onApplyWidePeriodsPreset: () -> Unit = {},
    onEditPeriod: (TimePeriodSettings.PeriodConfig) -> Unit,
    onResetToDefault: () -> Unit,
    onAddPeriod: () -> Unit,
    onDeletePeriod: (TimePeriodSettings.PeriodConfig) -> Unit
) {
    val currentMode = ruleConfig.resolvedMode()
    var showResetConfirm by remember { mutableStateOf(false) }
    var periodToDelete by remember { mutableStateOf<TimePeriodSettings.PeriodConfig?>(null) }
    var showCustomMinDialog by remember { mutableStateOf(false) }
    var showCustomMaxDialog by remember { mutableStateOf(false) }
    var showDayWindowDialog by remember { mutableStateOf(false) }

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
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "打卡规则与时间段",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (currentMode != CheckInRuleMode.FLEXIBLE_QUOTA) {
                    TextButton(
                        onClick = { showResetConfirm = true },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "重置",
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("重置时段", fontSize = 12.sp)
                    }
                }
            }

            // 1. 打卡规则模式切换
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                CheckInRuleMode.entries.forEach { modeOption ->
                    val selected = currentMode == modeOption
                    FilterChip(
                        selected = selected,
                        onClick = {
                            if (!selected) {
                                val nextMin = if (modeOption != CheckInRuleMode.FIXED && ruleConfig.minIntervalMinutes <= 0) {
                                    CheckInRuleConfig.DEFAULT_MIN_INTERVAL_MINUTES
                                } else {
                                    ruleConfig.minIntervalMinutes
                                }
                                onSaveRuleConfig(
                                    ruleConfig.copy(
                                        mode = modeOption.storageValue,
                                        minIntervalMinutes = nextMin
                                    ),
                                    modeOption == CheckInRuleMode.PERIOD_INTERVAL
                                )
                            }
                        },
                        label = {
                            Text(
                                text = modeOption.displayName,
                                fontSize = 12.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                maxLines = 1
                            )
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            // 模式说明提示
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
                )
            ) {
                val desc = when (currentMode) {
                    CheckInRuleMode.FIXED ->
                        "按下方设定的固定时间窗口准时提醒打卡，相邻两次打卡无强制间隔限制。"
                    CheckInRuleMode.PERIOD_INTERVAL ->
                        "上/下午/晚上各打 1 次，且距上一次实际打卡必须满指定间隔（如满 4 小时）后才解锁下一次提醒与确认，严防早打无效。"
                    CheckInRuleMode.FLEXIBLE_QUOTA ->
                        "不设早中晚固定窗口，在全天有效时段内打满目标次数，系统按每次实际打卡时间动态顺延下次提醒。"
                }
                Text(
                    text = desc,
                    modifier = Modifier.padding(10.dp),
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // 2. 间隔参数配置（早中晚+间隔 / 全天按次）
            if (currentMode != CheckInRuleMode.FIXED) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("相邻两次最短间隔", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = "当前：${CheckInRuleEngine.formatDurationShort(ruleConfig.minIntervalMinutes)}",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    val minPresets = if (currentMode == CheckInRuleMode.PERIOD_INTERVAL) {
                        listOf(180 to "3小时", 240 to "4小时", 245 to "4时5分")
                    } else {
                        listOf(0 to "不限", 180 to "3小时", 240 to "4小时")
                    }
                    val isCustomMin = minPresets.none { it.first == ruleConfig.minIntervalMinutes }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        minPresets.forEach { (mins, label) ->
                            FilterChip(
                                selected = ruleConfig.minIntervalMinutes == mins,
                                onClick = {
                                    onSaveRuleConfig(ruleConfig.copy(minIntervalMinutes = mins), false)
                                },
                                label = { Text(label, fontSize = 11.sp, maxLines = 1) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        FilterChip(
                            selected = isCustomMin,
                            onClick = { showCustomMinDialog = true },
                            label = {
                                Text(
                                    if (isCustomMin) CheckInRuleEngine.formatDurationShort(ruleConfig.minIntervalMinutes) else "自定义",
                                    fontSize = 11.sp,
                                    maxLines = 1
                                )
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("相邻两次最长间隔（可选）", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = "当前：${CheckInRuleEngine.formatDurationShort(ruleConfig.maxIntervalMinutes)}",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    val maxPresets = listOf(0 to "不限", 240 to "4小时", 360 to "6小时")
                    val isCustomMax = maxPresets.none { it.first == ruleConfig.maxIntervalMinutes }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        maxPresets.forEach { (mins, label) ->
                            FilterChip(
                                selected = ruleConfig.maxIntervalMinutes == mins,
                                onClick = {
                                    onSaveRuleConfig(ruleConfig.copy(maxIntervalMinutes = mins), false)
                                },
                                label = { Text(label, fontSize = 11.sp, maxLines = 1) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        FilterChip(
                            selected = isCustomMax,
                            onClick = { showCustomMaxDialog = true },
                            label = {
                                Text(
                                    if (isCustomMax) CheckInRuleEngine.formatDurationShort(ruleConfig.maxIntervalMinutes) else "自定义",
                                    fontSize = 11.sp,
                                    maxLines = 1
                                )
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                // 2.3 各次最晚极限时间（倒推生死线）与冲刺强提醒开关
                val survivalList = remember(ruleConfig, periods) {
                    CheckInRuleEngine.computeFullTargetSurvivalDeadlines(ruleConfig, periods)
                }
                if (survivalList.isNotEmpty()) {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f)
                        )
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "⏱ 满 ${survivalList.size} 次最晚极限时间（超过即无法打满今日次数）",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            survivalList.forEachIndexed { idx, (spec, survMillis) ->
                                val limitHm = CheckInRuleEngine.formatSurvivalDeadlineHm(survMillis)
                                val tip = if (idx < survivalList.lastIndex) {
                                    "超 $limitHm 今日无法打满 ${survivalList.size} 次"
                                } else {
                                    "今日最后一次截止"
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "${spec.name} 最晚极限",
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = "$limitHm（$tip）",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "临近极限时间冲刺强提醒",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = "每次距最晚极限剩 30分 / 15分 / 5分 自动强响铃预警",
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Switch(
                                    checked = ruleConfig.urgentDeadlineAlertEnabled,
                                    onCheckedChange = { enabled ->
                                        onSaveRuleConfig(ruleConfig.copy(urgentDeadlineAlertEnabled = enabled), false)
                                    }
                                )
                            }
                        }
                    }
                }
            }

            // 3. 全天按次专属配置 OR 时段列表配置
            if (currentMode == CheckInRuleMode.FLEXIBLE_QUOTA) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("每日目标打卡次数", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(2, 3, 4, 5).forEach { cnt ->
                            FilterChip(
                                selected = ruleConfig.dailyTargetCount == cnt,
                                onClick = {
                                    onSaveRuleConfig(ruleConfig.copy(dailyTargetCount = cnt), false)
                                },
                                label = { Text("${cnt}次", fontSize = 12.sp) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }

                Card(
                    onClick = { showDayWindowDialog = true },
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("全天可打卡有效窗口", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            Text(
                                text = String.format(
                                    "%02d:%02d - %02d:%02d",
                                    ruleConfig.dayStartHour, ruleConfig.dayStartMinute,
                                    ruleConfig.dayEndHour, ruleConfig.dayEndMinute
                                ),
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("修改", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                            Spacer(modifier = Modifier.width(4.dp))
                            Icon(
                                imageVector = Icons.Default.Edit,
                                contentDescription = "修改窗口",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }

                val basePreview = CheckInRuleEngine.getBaseSlots(ruleConfig, periods)
                    .joinToString(" · ") { "${it.name} ${String.format("%02d:%02d", it.baseStartHour, it.baseStartMinute)}起" }
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)
                ) {
                    Text(
                        text = "💡 默认排期：$basePreview（每次确认打卡后按实际时间自动顺延下一次提醒）",
                        modifier = Modifier.padding(12.dp),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                }
            } else {
                if (currentMode == CheckInRuleMode.PERIOD_INTERVAL && periods != CheckInRuleConfig.WIDE_THREE_PERIODS) {
                    OutlinedButton(
                        onClick = onApplyWidePeriodsPreset,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("一键套用标准早/中/晚极限时段（08:00-12:00 / 12:00-18:00 / 18:00-23:59）", fontSize = 11.sp)
                    }
                }

                periods.forEach { period ->
                    PeriodConfigItem(
                        period = period,
                        canDelete = periods.size > 1,
                        onEdit = { onEditPeriod(period) },
                        onDelete = { periodToDelete = period }
                    )
                }

                if (periods.size < TimePeriodSettings.MAX_PERIODS) {
                    Button(
                        onClick = onAddPeriod,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("新增时间段（不允许跨天/重叠）", fontSize = 13.sp)
                    }
                }

                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer
                    )
                ) {
                    Text(
                        text = if (currentMode == CheckInRuleMode.PERIOD_INTERVAL) {
                            "💡 提示：每个时段的「结束时间」即该时段最晚极限时间（如上午 12:00、下午 18:00），点击对应时段可按当地规定微调。"
                        } else {
                            "💡 提示：点击每个时间段可以自定义时间范围"
                        },
                        modifier = Modifier.padding(12.dp),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                }
            }
        }
    }

    if (showCustomMinDialog) {
        IntervalMinutesInputDialog(
            title = "自定义最短间隔",
            subtitle = "设置相邻两次打卡之间必须间隔的最短时长（0小时0分表示不限）：",
            initialMinutes = ruleConfig.minIntervalMinutes,
            allowZero = currentMode == CheckInRuleMode.FLEXIBLE_QUOTA,
            onConfirm = { mins ->
                showCustomMinDialog = false
                onSaveRuleConfig(ruleConfig.copy(minIntervalMinutes = mins), false)
            },
            onDismiss = { showCustomMinDialog = false }
        )
    }

    if (showCustomMaxDialog) {
        IntervalMinutesInputDialog(
            title = "自定义最长间隔",
            subtitle = "设置相邻两次打卡最长不超过多久（设为 0小时0分 表示不限制最长间隔）：",
            initialMinutes = ruleConfig.maxIntervalMinutes,
            allowZero = true,
            onConfirm = { mins ->
                showCustomMaxDialog = false
                onSaveRuleConfig(ruleConfig.copy(maxIntervalMinutes = mins), false)
            },
            onDismiss = { showCustomMaxDialog = false }
        )
    }

    if (showDayWindowDialog) {
        DayWindowEditDialog(
            ruleConfig = ruleConfig,
            onConfirm = { sh, sm, eh, em ->
                showDayWindowDialog = false
                onSaveRuleConfig(
                    ruleConfig.copy(
                        dayStartHour = sh,
                        dayStartMinute = sm,
                        dayEndHour = eh,
                        dayEndMinute = em
                    ),
                    false
                )
            },
            onDismiss = { showDayWindowDialog = false }
        )
    }

    if (showResetConfirm) {
        AlertDialog(
            onDismissRequest = { showResetConfirm = false },
            title = { Text("重置为默认时间段？") },
            text = { Text("将恢复默认的早上/下午/晚上三个时段，并重置今日打卡记录。") },
            confirmButton = {
                Button(onClick = {
                    showResetConfirm = false
                    onResetToDefault()
                }) { Text("确认重置") }
            },
            dismissButton = {
                TextButton(onClick = { showResetConfirm = false }) { Text("取消") }
            }
        )
    }

    periodToDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { periodToDelete = null },
            title = { Text("删除时间段") },
            text = { Text("确定要删除「${target.name}」(${target.getTimeRange()}) 吗？") },
            confirmButton = {
                Button(onClick = {
                    onDeletePeriod(target)
                    periodToDelete = null
                }) { Text("删除") }
            },
            dismissButton = {
                TextButton(onClick = { periodToDelete = null }) { Text("取消") }
            }
        )
    }
}

@Composable
fun PeriodConfigItem(
    period: TimePeriodSettings.PeriodConfig,
    canDelete: Boolean = true,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    Card(
        onClick = onEdit,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.Info,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(24.dp)
                )

                Column(
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = period.name,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = period.getTimeRange(),
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Icon(
                imageVector = Icons.Default.Edit,
                contentDescription = "编辑",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(4.dp))
            IconButton(onClick = onDelete, enabled = canDelete) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = "删除",
                    tint = if (canDelete) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f),
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

/**
 * 编辑时间段对话框
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditPeriodDialog(
    period: TimePeriodSettings.PeriodConfig,
    allPeriods: List<TimePeriodSettings.PeriodConfig> = emptyList(),
    onConfirm: (TimePeriodSettings.PeriodConfig) -> Unit,
    onDismiss: () -> Unit
) {
    var name by remember { mutableStateOf(period.name) }
    var startHourText by remember { mutableStateOf(period.startHour.toString().padStart(2, '0')) }
    var startMinuteText by remember { mutableStateOf(period.startMinute.toString().padStart(2, '0')) }
    var endHourText by remember { mutableStateOf(period.endHour.toString().padStart(2, '0')) }
    var endMinuteText by remember { mutableStateOf(period.endMinute.toString().padStart(2, '0')) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    val focusManager = LocalFocusManager.current
    val startMinuteRequester = remember { FocusRequester() }
    val endHourRequester = remember { FocusRequester() }
    val endMinuteRequester = remember { FocusRequester() }

    fun sanitizeTwoDigits(oldVal: String, newVal: String): String {
        val digits = newVal.filter { it.isDigit() }
        if (digits.length <= 2) return digits
        val oldDigits = oldVal.filter { it.isDigit() }
        if (oldDigits.length == 2 && digits.startsWith(oldDigits)) {
            return digits.takeLast(1)
        }
        return digits.take(2)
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
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Text(
                    text = "编辑时间段",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold
                )

                // 时段名称
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("时段名称") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )

                HorizontalDivider()

                // 开始时间
                Text(
                    text = "开始时间",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = startHourText,
                        onValueChange = {
                            val next = sanitizeTwoDigits(startHourText, it)
                            val changed = next != startHourText
                            startHourText = next
                            errorMessage = null
                            if (next.length == 2 && changed) startMinuteRequester.requestFocus()
                        },
                        label = { Text("时") },
                        modifier = Modifier
                            .weight(1f)
                            .onFocusChanged { state ->
                                if (!state.isFocused && startHourText.length == 1) {
                                    startHourText = startHourText.padStart(2, '0')
                                }
                            },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                            imeAction = ImeAction.Next
                        )
                    )
                    Text(
                        text = ":",
                        fontSize = 24.sp,
                        modifier = Modifier.align(Alignment.CenterVertically)
                    )
                    OutlinedTextField(
                        value = startMinuteText,
                        onValueChange = {
                            val next = sanitizeTwoDigits(startMinuteText, it)
                            val changed = next != startMinuteText
                            startMinuteText = next
                            errorMessage = null
                            if (next.length == 2 && changed) endHourRequester.requestFocus()
                        },
                        label = { Text("分") },
                        modifier = Modifier
                            .weight(1f)
                            .focusRequester(startMinuteRequester)
                            .onFocusChanged { state ->
                                if (!state.isFocused && startMinuteText.length == 1) {
                                    startMinuteText = startMinuteText.padStart(2, '0')
                                }
                            },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                            imeAction = ImeAction.Next
                        )
                    )
                }

                // 结束时间
                Text(
                    text = "结束时间",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = endHourText,
                        onValueChange = {
                            val next = sanitizeTwoDigits(endHourText, it)
                            val changed = next != endHourText
                            endHourText = next
                            errorMessage = null
                            if (next.length == 2 && changed) endMinuteRequester.requestFocus()
                        },
                        label = { Text("时") },
                        modifier = Modifier
                            .weight(1f)
                            .focusRequester(endHourRequester)
                            .onFocusChanged { state ->
                                if (!state.isFocused && endHourText.length == 1) {
                                    endHourText = endHourText.padStart(2, '0')
                                }
                            },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                            imeAction = ImeAction.Next
                        )
                    )
                    Text(
                        text = ":",
                        fontSize = 24.sp,
                        modifier = Modifier.align(Alignment.CenterVertically)
                    )
                    OutlinedTextField(
                        value = endMinuteText,
                        onValueChange = {
                            val next = sanitizeTwoDigits(endMinuteText, it)
                            val changed = next != endMinuteText
                            endMinuteText = next
                            errorMessage = null
                            if (next.length == 2 && changed) focusManager.clearFocus()
                        },
                        label = { Text("分") },
                        modifier = Modifier
                            .weight(1f)
                            .focusRequester(endMinuteRequester)
                            .onFocusChanged { state ->
                                if (!state.isFocused && endMinuteText.length == 1) {
                                    endMinuteText = endMinuteText.padStart(2, '0')
                                }
                            },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                            imeAction = ImeAction.Done
                        )
                    )
                }

                // 错误提示
                if (errorMessage != null) {
                    Text(
                        text = errorMessage!!,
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
                            val startHour = startHourText.toIntOrNull()
                            val startMinute = startMinuteText.toIntOrNull()
                            val endHour = endHourText.toIntOrNull()
                            val endMinute = endMinuteText.toIntOrNull()

                            if (startHour == null || startHour !in 0..23) {
                                errorMessage = "开始小时必须在0-23之间"
                                return@Button
                            }
                            if (startMinute == null || startMinute !in 0..59) {
                                errorMessage = "开始分钟必须在0-59之间"
                                return@Button
                            }
                            if (endHour == null || endHour !in 0..23) {
                                errorMessage = "结束小时必须在0-23之间"
                                return@Button
                            }
                            if (endMinute == null || endMinute !in 0..59) {
                                errorMessage = "结束分钟必须在0-59之间"
                                return@Button
                            }

                            val newConfig = TimePeriodSettings.PeriodConfig(
                                stableId = period.stableId,
                                index = period.index,
                                name = name,
                                startHour = startHour,
                                startMinute = startMinute,
                                endHour = endHour,
                                endMinute = endMinute
                            )

                            val error = TimePeriodSettings.validatePeriodStatic(newConfig)
                                ?: if (allPeriods.isNotEmpty()) TimePeriodSettings.validateNoOverlap(newConfig, allPeriods) else null
                            if (error != null) {
                                errorMessage = error
                            } else {
                                onConfirm(newConfig)
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("确定")
                    }
                }
            }
        }
    }
}

@Composable
private fun IntervalMinutesInputDialog(
    title: String,
    subtitle: String,
    initialMinutes: Int,
    allowZero: Boolean,
    onConfirm: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    var hoursText by remember(initialMinutes) { mutableStateOf((initialMinutes.coerceAtLeast(0) / 60).toString()) }
    var minsText by remember(initialMinutes) { mutableStateOf((initialMinutes.coerceAtLeast(0) % 60).toString()) }
    var errorText by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(subtitle, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    OutlinedTextField(
                        value = hoursText,
                        onValueChange = {
                            hoursText = it.filter(Char::isDigit).take(2)
                            errorText = null
                        },
                        label = { Text("小时(0-12)") },
                        modifier = Modifier.width(108.dp),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    OutlinedTextField(
                        value = minsText,
                        onValueChange = {
                            minsText = it.filter(Char::isDigit).take(2)
                            errorText = null
                        },
                        label = { Text("分钟(0-59)") },
                        modifier = Modifier.width(108.dp),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                    )
                }
                if (errorText != null) {
                    Text(errorText!!, fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                val h = hoursText.ifBlank { "0" }.toIntOrNull()
                val m = minsText.ifBlank { "0" }.toIntOrNull()
                if (h == null || m == null || h !in 0..12 || m !in 0..59) {
                    errorText = "请输入有效的小时(0-12)和分钟(0-59)"
                    return@Button
                }
                val total = h * 60 + m
                if (!allowZero && total <= 0) {
                    errorText = "间隔时长必须大于 0 分钟"
                    return@Button
                }
                if (total > CheckInRuleConfig.MAX_INTERVAL_CONFIG_MINUTES) {
                    errorText = "单次间隔最长不超过 12 小时"
                    return@Button
                }
                onConfirm(total)
            }) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@Composable
private fun DayWindowEditDialog(
    ruleConfig: CheckInRuleConfig,
    onConfirm: (Int, Int, Int, Int) -> Unit,
    onDismiss: () -> Unit
) {
    var shText by remember { mutableStateOf(String.format("%02d", ruleConfig.dayStartHour)) }
    var smText by remember { mutableStateOf(String.format("%02d", ruleConfig.dayStartMinute)) }
    var ehText by remember { mutableStateOf(String.format("%02d", ruleConfig.dayEndHour)) }
    var emText by remember { mutableStateOf(String.format("%02d", ruleConfig.dayEndMinute)) }
    var errorText by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("设置全天可打卡有效窗口") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("最早开始时间：", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center, modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = shText,
                        onValueChange = { shText = it.filter(Char::isDigit).take(2); errorText = null },
                        label = { Text("时(0-22)") },
                        modifier = Modifier.width(100.dp),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                    )
                    Text(" : ", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    OutlinedTextField(
                        value = smText,
                        onValueChange = { smText = it.filter(Char::isDigit).take(2); errorText = null },
                        label = { Text("分(0-59)") },
                        modifier = Modifier.width(100.dp),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                    )
                }
                Text("最晚截止时间：", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center, modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = ehText,
                        onValueChange = { ehText = it.filter(Char::isDigit).take(2); errorText = null },
                        label = { Text("时(1-23)") },
                        modifier = Modifier.width(100.dp),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                    )
                    Text(" : ", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    OutlinedTextField(
                        value = emText,
                        onValueChange = { emText = it.filter(Char::isDigit).take(2); errorText = null },
                        label = { Text("分(0-59)") },
                        modifier = Modifier.width(100.dp),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                    )
                }
                if (errorText != null) {
                    Text(errorText!!, fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                val sh = shText.toIntOrNull()
                val sm = smText.toIntOrNull()
                val eh = ehText.toIntOrNull()
                val em = emText.toIntOrNull()
                if (sh == null || sm == null || eh == null || em == null ||
                    sh !in 0..22 || sm !in 0..59 || eh !in 1..23 || em !in 0..59
                ) {
                    errorText = "请输入合法的时间范围"
                    return@Button
                }
                if (eh * 60 + em <= sh * 60 + sm + 60) {
                    errorText = "截止时间至少应比开始时间晚 1 小时"
                    return@Button
                }
                onConfirm(sh, sm, eh, em)
            }) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}
