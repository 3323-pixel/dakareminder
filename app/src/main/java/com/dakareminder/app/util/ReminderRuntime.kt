package com.dakareminder.app.util

import android.content.Context
import android.content.Intent
import com.dakareminder.app.auth.DakaAccountHelper
import com.dakareminder.app.data.TemporaryReminderStore
import com.dakareminder.app.service.AlarmService
import com.dakareminder.app.service.DakaJobService
import com.dakareminder.app.service.DakaWorkerScheduler
import com.dakareminder.app.service.GuardService
import com.dakareminder.app.service.KeepAliveService
import com.dakareminder.app.service.OverlayAlertService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File

/** A file marker is read afresh by the main, guard and sync processes. */
object ReminderRuntime {
    private fun disabledMarker(context: Context) =
        File(context.noBackupFilesDir, "reminders_disabled")

    fun isEnabled(context: Context): Boolean = !disabledMarker(context).exists()

    @Synchronized
    fun setEnabled(context: Context, enabled: Boolean) {
        val marker = disabledMarker(context)
        if (enabled) {
            check(!marker.exists() || marker.delete()) { "无法启用提醒" }
        } else {
            check(marker.exists() || marker.createNewFile()) { "无法关闭提醒" }
        }
    }

    fun isBackgroundEnhancementEnabled(context: Context): Boolean =
        isEnabled(context) && !File(context.noBackupFilesDir, "background_enhancement_disabled").exists()

    @Synchronized
    fun setBackgroundEnhancementEnabled(context: Context, enabled: Boolean) {
        val marker = File(context.noBackupFilesDir, "background_enhancement_disabled")
        if (enabled) {
            check(!marker.exists() || marker.delete()) { "无法启用后台增强" }
        } else {
            check(marker.exists() || marker.createNewFile()) { "无法关闭后台增强" }
            DakaAccountHelper.cancelSync(context)
            context.stopService(Intent(context, KeepAliveService::class.java))
            context.stopService(Intent(context, GuardService::class.java))
        }
    }

    fun stop(context: Context) {
        val appContext = context.applicationContext
        // Persist before stopping anything so destruction callbacks cannot restart services.
        setEnabled(appContext, false)
        ExactAlarmScheduler.cancelAllAlarms(appContext)
        com.dakareminder.app.data.SpotCheckManager.cancelAllSpotCheckAlarms(appContext)
        DakaJobService.cancelJob(appContext)
        DakaWorkerScheduler.cancelAll(appContext)
        DakaAccountHelper.cancelSync(appContext)
        listOf(
            KeepAliveService::class.java,
            GuardService::class.java,
            AlarmService::class.java,
            OverlayAlertService::class.java
        ).forEach { service -> appContext.stopService(Intent(appContext, service)) }
        CoroutineScope(Dispatchers.IO).launch {
            if (!isEnabled(appContext)) TemporaryReminderStore(appContext).cancelAll()
        }
    }
}
