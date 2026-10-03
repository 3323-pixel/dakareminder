package com.dakareminder.app.service

import com.dakareminder.app.util.ReminderRuntime
import android.content.Context
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.dakareminder.app.util.DiagnosticsStore
import java.util.concurrent.TimeUnit

object DakaWorkerScheduler {

    private const val UNIQUE_WORK_NAME = "DakaPeriodicWorker"
    private const val UNIQUE_ONE_TIME_NAME = "DakaOneTimeWorker"

    fun schedulePeriodicWork(context: Context, intervalMinutes: Int) {
        if (!ReminderRuntime.isEnabled(context)) return
        DiagnosticsStore.init(context)
        val safeMinutes = if (intervalMinutes < 15) 15 else intervalMinutes
        val request = PeriodicWorkRequestBuilder<DakaWorker>(safeMinutes.toLong(), TimeUnit.MINUTES)
            .addTag(UNIQUE_WORK_NAME)
            .build()

        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            UNIQUE_WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request
        )
        DiagnosticsStore.recordWorkerSchedule("已调度: ${safeMinutes}分钟")
    }

    fun triggerOneTimeWork(context: Context) {
        if (!ReminderRuntime.isEnabled(context)) return
        DiagnosticsStore.init(context)
        val request = OneTimeWorkRequestBuilder<DakaWorker>()
            .addTag(UNIQUE_ONE_TIME_NAME)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            UNIQUE_ONE_TIME_NAME,
            ExistingWorkPolicy.REPLACE,
            request
        )
        DiagnosticsStore.recordWorkerSchedule("已触发一次性Worker")
    }

    fun cancelAll(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_WORK_NAME)
        WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_ONE_TIME_NAME)
    }

    fun observeOneTimeWork(context: Context, onResult: (String) -> Unit) {
        val liveData = WorkManager.getInstance(context)
            .getWorkInfosForUniqueWorkLiveData(UNIQUE_ONE_TIME_NAME)

        val observer = object : androidx.lifecycle.Observer<List<androidx.work.WorkInfo>> {
            override fun onChanged(infos: List<androidx.work.WorkInfo>) {
                val info = infos.firstOrNull() ?: return
                val state = info.state
                val message = when {
                    state.isFinished && state == androidx.work.WorkInfo.State.SUCCEEDED -> "Worker自测成功"
                    state.isFinished && state == androidx.work.WorkInfo.State.FAILED -> "Worker自测失败"
                    state.isFinished && state == androidx.work.WorkInfo.State.CANCELLED -> "Worker自测取消"
                    else -> "Worker运行中..."
                }
                onResult(message)
                if (state.isFinished) {
                    liveData.removeObserver(this)
                }
            }
        }

        liveData.observeForever(observer)
    }
}
