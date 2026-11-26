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

/**
 * 时间段设置卡片
 */
@Composable
fun TimePeriodSettingsCard(
    periods: List<TimePeriodSettings.PeriodConfig>,
    onEditPeriod: (TimePeriodSettings.PeriodConfig) -> Unit,
    onResetToDefault: () -> Unit,
    onAddPeriod: () -> Unit,
    onDeletePeriod: (TimePeriodSettings.PeriodConfig) -> Unit
) {
    var showResetConfirm by remember { mutableStateOf(false) }
    var periodToDelete by remember { mutableStateOf<TimePeriodSettings.PeriodConfig?>(null) }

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
                    text = "打卡时间段",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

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
                    Text("重置", fontSize = 12.sp)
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
                    text = "💡 提示：点击每个时间段可以自定义时间范围",
                    modifier = Modifier.padding(12.dp),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onTertiaryContainer
                )
            }
        }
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
