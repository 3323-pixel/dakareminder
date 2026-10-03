package com.dakareminder.app

import android.content.Intent
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.dakareminder.app.data.TemporaryReminderStore
import com.dakareminder.app.service.AlarmService
import com.dakareminder.app.ui.AlarmActivity
import com.dakareminder.app.util.ReminderCapability
import com.dakareminder.app.util.ReminderRuntime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDateTime

/** Runs real AlarmManager reminders, without manually launching the reminder page. */
@RunWith(AndroidJUnit4::class)
class ReminderPopupDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test fun foregroundScheduledPopup() = verifyPopup("foreground")
    @Test fun backgroundScheduledPopup() = verifyPopup("background")
    @Test fun screenOffScheduledPopup() = verifyPopup("screenOff")

    private fun shell(command: String) {
        instrumentation.uiAutomation.executeShellCommand(command).use {
            java.io.FileInputStream(it.fileDescriptor).readBytes()
        }
    }

    private fun awaitCondition(condition: () -> Boolean): Boolean {
        val deadline = SystemClock.elapsedRealtime() + 20_000
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return true
            SystemClock.sleep(200)
        }
        return condition()
    }

    private fun verifyPopup(mode: String) = runBlocking {
        assertTrue("Enable notification, exact alarm, full-screen and overlay access first",
            ReminderCapability.missingPermissions(ReminderCapability.detect(context)).isEmpty())
        ReminderRuntime.setEnabled(context, true)
        shell("input keyevent KEYCODE_WAKEUP")
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        SystemClock.sleep(1500)
        val store = TemporaryReminderStore(context)
        val reminder = store.addReminder("真机测试-$mode", LocalDateTime.now().plusSeconds(8), 0)
        try {
            if (mode != "foreground") shell("input keyevent KEYCODE_HOME")
            if (mode == "screenOff") {
                shell("input keyevent KEYCODE_SLEEP")
                assertTrue("Device did not enter screen-off state before the alarm",
                    awaitCondition { !context.getSystemService(android.os.PowerManager::class.java).isInteractive })
            }
            assertTrue("Scheduled reminder did not open AlarmActivity in $mode",
                awaitCondition { AlarmActivity.isInForeground && AlarmService.isRinging })
            // Exercise the same back action a user uses to stop the ringing page.
            shell("input keyevent KEYCODE_BACK")
            assertTrue("Back did not stop ringing in $mode", awaitCondition { !AlarmService.isRinging })
        } finally {
            AlarmService.stopAlarm(context)
            store.deleteReminder(reminder.id)
            shell("input keyevent KEYCODE_WAKEUP")
        }
    }
}
