package com.example.dakav2.ui.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.dakav2.data.TemporaryReminder
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter

@Composable
fun TemporaryReminderCard(
    reminders: List<TemporaryReminder>,
    onAdd: (String, String, String, LocalDateTime, Int, String, List<Int>) -> Unit,
    onUpdate: (TemporaryReminder) -> Unit,
    onComplete: (String) -> Unit,
    onDelete: (String) -> Unit
) {
    var showDialog by remember { mutableStateOf(false) }
    var editingReminder by remember { mutableStateOf<TemporaryReminder?>(null) }
    var selectedMonth by remember { mutableStateOf(YearMonth.now()) }
    var selectedDate by remember { mutableStateOf<LocalDate?>(null) }

    val monthReminders = reminders.filter { LocalDateTime.parse(it.dateTime).toLocalDate().let { date -> YearMonth.from(date) == selectedMonth } }
    val filteredReminders = monthReminders.filter { selectedDate == null || LocalDateTime.parse(it.dateTime).toLocalDate() == selectedDate }
    val grouped = filteredReminders.sortedWith(
        compareByDescending<TemporaryReminder> { it.state == TemporaryReminder.STATE_TRIGGERED }
            .thenBy { it.dateTime }
    ).groupBy { LocalDateTime.parse(it.dateTime).toLocalDate() }

    Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
        Column(modifier = Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column {
                    Text("日程提醒", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Text("支持月历视图、完成本次、每周重复", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Button(onClick = { editingReminder = null; showDialog = true }) { Text("新增日程", fontSize = 12.sp) }
            }

            MonthCalendarHeader(
                selectedMonth = selectedMonth,
                reminders = monthReminders,
                selectedDate = selectedDate,
                onPrevMonth = {
                    selectedMonth = selectedMonth.minusMonths(1)
                    selectedDate = null
                },
                onNextMonth = {
                    selectedMonth = selectedMonth.plusMonths(1)
                    selectedDate = null
                },
                onSelectDate = { date -> selectedDate = if (selectedDate == date) null else date }
            )

            if (grouped.isEmpty()) {
                Text("当前月份暂无日程提醒", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            grouped.forEach { (date, items) ->
                Text(date.format(DateTimeFormatter.ofPattern("yyyy-MM-dd")), fontSize = 13.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                items.forEach { reminder ->
                    val dateTime = LocalDateTime.parse(reminder.dateTime)
                    val isTriggered = reminder.state == TemporaryReminder.STATE_TRIGGERED
                    val isSnoozed = reminder.state == TemporaryReminder.STATE_SNOOZED

                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = if (isTriggered) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
                        ),
                        elevation = if (isTriggered) CardDefaults.cardElevation(defaultElevation = 4.dp) else CardDefaults.cardElevation()
                    ) {
                        Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text(reminder.title, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                                        if (isTriggered) {
                                            Surface(color = MaterialTheme.colorScheme.primary, shape = CircleShape) {
                                                Text("提醒中", modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp), fontSize = 10.sp, color = MaterialTheme.colorScheme.onPrimary)
                                            }
                                        } else if (isSnoozed) {
                                            Surface(color = MaterialTheme.colorScheme.secondary, shape = CircleShape) {
                                                Text("稍后提醒", modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSecondary)
                                            }
                                        }
                                    }
                                    Text(
                                        "${dateTime.format(DateTimeFormatter.ofPattern("MM-dd HH:mm"))} · ${reminder.getDisplayRepeatText()} · 提前${reminder.advanceMinutes}分钟",
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    if (isSnoozed && reminder.snoozeUntil.isNotBlank()) {
                                        val snoozeTime = LocalDateTime.parse(reminder.snoozeUntil)
                                        Text("将于 ${snoozeTime.format(DateTimeFormatter.ofPattern("HH:mm"))} 再次提醒", fontSize = 12.sp, color = MaterialTheme.colorScheme.secondary, fontWeight = FontWeight.Bold)
                                    }
                                    if (reminder.location.isNotBlank()) {
                                        Text("地点：${reminder.location}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                                Row {
                                    IconButton(onClick = { editingReminder = reminder; showDialog = true }) { Icon(Icons.Default.Edit, contentDescription = "编辑") }
                                    IconButton(onClick = { onDelete(reminder.id) }) { Icon(Icons.Default.Delete, contentDescription = "删除") }
                                }
                            }
                            if (reminder.content.isNotBlank()) Text(reminder.content, fontSize = 13.sp)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = { onComplete(reminder.id) },
                                    colors = if (isTriggered) ButtonDefaults.buttonColors() else ButtonDefaults.filledTonalButtonColors()
                                ) {
                                    Text(if (reminder.isWeekly()) "完成本次" else "标记完成")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showDialog) {
        TemporaryReminderDialog(
            initial = editingReminder,
            onConfirm = { id, title, content, location, date, time, advance, repeatType, weeklyDays ->
                val dt = LocalDateTime.of(date, time)
                if (id == null) {
                    onAdd(title, content, location, dt, advance, repeatType, weeklyDays)
                } else {
                    onUpdate(
                        (editingReminder ?: TemporaryReminder(id = id, title = title, dateTime = dt.toString(), advanceMinutes = advance)).copy(
                            title = title,
                            content = content,
                            location = location,
                            dateTime = dt.toString(),
                            advanceMinutes = advance,
                            repeatType = repeatType,
                            weeklyDays = weeklyDays
                        )
                    )
                }
                showDialog = false
                editingReminder = null
            },
            onDismiss = { showDialog = false; editingReminder = null }
        )
    }
}

@Composable
private fun MonthCalendarHeader(
    selectedMonth: YearMonth,
    reminders: List<TemporaryReminder>,
    selectedDate: LocalDate?,
    onPrevMonth: () -> Unit,
    onNextMonth: () -> Unit,
    onSelectDate: (LocalDate) -> Unit
) {
    val datesWithEvents = reminders.groupBy { LocalDateTime.parse(it.dateTime).toLocalDate() }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onPrevMonth) { Text("上月") }
            Text(selectedMonth.toString(), fontWeight = FontWeight.Bold)
            TextButton(onClick = onNextMonth) { Text("下月") }
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items((1..selectedMonth.lengthOfMonth()).toList()) { day ->
                val date = selectedMonth.atDay(day)
                val count = datesWithEvents[date]?.size ?: 0
                Column(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (selectedDate == date) MaterialTheme.colorScheme.primary.copy(alpha = 0.15f) else MaterialTheme.colorScheme.surfaceVariant)
                        .clickable { onSelectDate(date) }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(day.toString(), fontSize = 12.sp)
                    Box(
                        modifier = Modifier.size(16.dp).clip(CircleShape).background(
                            if (count > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)
                        ),
                        contentAlignment = Alignment.Center
                    ) {
                        if (count > 0) Text(count.toString(), fontSize = 10.sp, color = MaterialTheme.colorScheme.onPrimary)
                    }
                }
            }
        }
    }
}

@Composable
fun TemporaryReminderDialog(
    initial: TemporaryReminder? = null,
    onConfirm: (String?, String, String, String, LocalDate, LocalTime, Int, String, List<Int>) -> Unit,
    onDismiss: () -> Unit
) {
    val initialDateTime = remember(initial) { initial?.let { LocalDateTime.parse(it.dateTime) } }
    var title by remember(initial) { mutableStateOf(initial?.title ?: "电话报告") }
    var content by remember(initial) { mutableStateOf(initial?.content ?: "请按要求完成报告") }
    var location by remember(initial) { mutableStateOf(initial?.location ?: "") }
    var dateText by remember(initial) { mutableStateOf(initialDateTime?.toLocalDate()?.toString() ?: LocalDate.now().toString()) }
    var timeText by remember(initial) { mutableStateOf(initialDateTime?.toLocalTime()?.withSecond(0)?.withNano(0)?.toString() ?: LocalTime.now().withSecond(0).withNano(0).toString()) }
    var advanceText by remember(initial) { mutableStateOf((initial?.advanceMinutes ?: 60).toString()) }
    var repeatType by remember(initial) { mutableStateOf(initial?.repeatType ?: TemporaryReminder.REPEAT_ONCE) }
    var weeklyDays by remember(initial) { mutableStateOf(initial?.weeklyDays?.toSet() ?: emptySet()) }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "新增日程" else "编辑日程") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("标题") })
                OutlinedTextField(value = content, onValueChange = { content = it }, label = { Text("备注") })
                OutlinedTextField(value = location, onValueChange = { location = it }, label = { Text("地点") })
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = repeatType == TemporaryReminder.REPEAT_ONCE, onClick = { repeatType = TemporaryReminder.REPEAT_ONCE }, label = { Text("单次") })
                    FilterChip(selected = repeatType == TemporaryReminder.REPEAT_WEEKLY, onClick = { repeatType = TemporaryReminder.REPEAT_WEEKLY }, label = { Text("每周重复") })
                }
                if (repeatType == TemporaryReminder.REPEAT_ONCE) {
                    OutlinedTextField(value = dateText, onValueChange = { dateText = it }, label = { Text("日期(YYYY-MM-DD)") })
                } else {
                    Text("重复星期", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(dayOptions()) { option ->
                            FilterChip(
                                selected = option.first in weeklyDays,
                                onClick = {
                                    weeklyDays = weeklyDays.toMutableSet().also { if (!it.add(option.first)) it.remove(option.first) }
                                },
                                label = { Text(option.second) }
                            )
                        }
                    }
                }
                OutlinedTextField(value = timeText, onValueChange = { timeText = it }, label = { Text("时间(HH:MM)") })
                OutlinedTextField(value = advanceText, onValueChange = { advanceText = it }, label = { Text("提前分钟") })
                if (error != null) Text(error!!, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
            }
        },
        confirmButton = {
            Button(onClick = {
                runCatching {
                    if (title.isBlank()) throw IllegalArgumentException("标题不能为空")
                    val time = LocalTime.parse(timeText)
                    val advance = advanceText.toInt()
                    if (advance !in 0..1440) throw IllegalArgumentException("提前分钟需在0-1440之间")
                    val date = if (repeatType == TemporaryReminder.REPEAT_ONCE) {
                        LocalDate.parse(dateText)
                    } else {
                        if (weeklyDays.isEmpty()) throw IllegalArgumentException("请选择每周重复的星期")
                        LocalDate.now()
                    }
                    val dt = LocalDateTime.of(date, time)
                    if (repeatType == TemporaryReminder.REPEAT_ONCE) {
                        if (dt.isBefore(LocalDateTime.now())) throw IllegalArgumentException("事件时间不能早于当前时间")
                        if (dt.minusMinutes(advance.toLong()).isBefore(LocalDateTime.now())) throw IllegalArgumentException("提醒触发时间已过，请调整")
                    }
                    onConfirm(initial?.id, title.trim(), content.trim(), location.trim(), date, time, advance, repeatType, weeklyDays.sorted())
                }.onFailure { e -> error = e.message ?: "输入错误" }
            }) { Text(if (initial == null) "保存" else "更新") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

private fun dayOptions(): List<Pair<Int, String>> = listOf(
    DayOfWeek.MONDAY.value to "周一",
    DayOfWeek.TUESDAY.value to "周二",
    DayOfWeek.WEDNESDAY.value to "周三",
    DayOfWeek.THURSDAY.value to "周四",
    DayOfWeek.FRIDAY.value to "周五",
    DayOfWeek.SATURDAY.value to "周六",
    DayOfWeek.SUNDAY.value to "周日"
)
