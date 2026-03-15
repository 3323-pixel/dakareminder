package com.example.dakav2.ui.screen

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.dakav2.data.TemporaryReminder
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

@Composable
fun TemporaryReminderCard(
    reminders: List<TemporaryReminder>,
    onAdd: (String, String, LocalDateTime, Int) -> Unit,
    onDelete: (String) -> Unit
) {
    var showDialog by remember { mutableStateOf(false) }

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
                Text("临时日程提醒", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(onClick = { showDialog = true }) {
                    Text("新增提醒", fontSize = 12.sp)
                }
            }

            reminders.forEach { reminder ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(reminder.title, fontSize = 14.sp)
                            Text(
                                text = "${reminder.dateTime.replace('T', ' ')} (提前${reminder.advanceMinutes}分钟)",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = { onDelete(reminder.id) }) {
                            Icon(Icons.Default.Delete, contentDescription = "删除")
                        }
                    }
                }
            }
        }
    }

    if (showDialog) {
        TemporaryReminderDialog(
            onConfirm = { title, content, date, time, advance ->
                onAdd(title, content, LocalDateTime.of(date, time), advance)
                showDialog = false
            },
            onDismiss = { showDialog = false }
        )
    }
}

@Composable
fun TemporaryReminderDialog(
    onConfirm: (String, String, LocalDate, LocalTime, Int) -> Unit,
    onDismiss: () -> Unit
) {
    var title by remember { mutableStateOf("集中教育/当面报告") }
    var content by remember { mutableStateOf("请按通知到指定地点") }
    var dateText by remember { mutableStateOf(LocalDate.now().toString()) }
    var timeText by remember { mutableStateOf(LocalTime.now().withSecond(0).withNano(0).toString()) }
    var advanceText by remember { mutableStateOf("60") }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("新增临时提醒") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("标题") })
                OutlinedTextField(value = content, onValueChange = { content = it }, label = { Text("内容/备注") })
                OutlinedTextField(value = dateText, onValueChange = { dateText = it }, label = { Text("日期(YYYY-MM-DD)") })
                OutlinedTextField(value = timeText, onValueChange = { timeText = it }, label = { Text("时间(HH:MM)") })
                OutlinedTextField(value = advanceText, onValueChange = { advanceText = it }, label = { Text("提前分钟") })
                if (error != null) {
                    Text(error!!, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                runCatching {
                    val date = LocalDate.parse(dateText)
                    val time = LocalTime.parse(timeText)
                    val advance = advanceText.toInt()
                    if (advance !in 0..1440) throw IllegalArgumentException("提前分钟需在0-1440之间")
                    val dt = LocalDateTime.of(date, time)
                    if (dt.isBefore(LocalDateTime.now())) throw IllegalArgumentException("事件时间不能早于当前时间")
                    val triggerTime = dt.minusMinutes(advance.toLong())
                    if (triggerTime.isBefore(LocalDateTime.now())) throw IllegalArgumentException("提醒触发时间已过（事件时间减去提前${advance}分钟），请调整")
                    onConfirm(title, content, date, time, advance)
                }.onFailure { e ->
                    error = e.message ?: "输入错误"
                }
            }) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}
