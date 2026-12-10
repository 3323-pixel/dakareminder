package com.dakareminder.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class SpotCheckSmsParserTest {

    private val zone = ZoneId.of("Asia/Shanghai")

    private fun epochMs(y: Int, mo: Int, d: Int, h: Int, mi: Int, s: Int = 0): Long =
        LocalDateTime.of(y, mo, d, h, mi, s).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun parsesGuangdongRealSmsScreenshotVerbatim_andCrossLineWrappedTimestamp() {
        val receivedAt = epochMs(2026, 12, 8, 9, 18, 2)
        val expectedDeadline = epochMs(2026, 12, 8, 10, 18, 2)

        val smsBody = "【广东省社矫平台】信息化核查通知：请你收到此信息后，使用运营商信息化核查APP或微信小程序在1小时(2026-12-08 10:18:02前)内完成人脸签到。"
        val res1 = SpotCheckSmsParser.parse(
            sender = "106847962819",
            rawText = smsBody,
            config = SpotCheckConfig(),
            receivedAtMillis = receivedAt,
            zoneId = zone
        )
        assertNotNull(res1)
        assertEquals(expectedDeadline, res1!!.deadlineMillis)
        assertEquals(SpotCheckSmsParser.DeadlineSource.EXACT_DATETIME, res1.deadlineSource)
        assertTrue(res1.matchedKeywords.contains("信息化核查"))
        assertTrue(res1.matchedKeywords.contains("人脸签到"))
        assertTrue(res1.matchedKeywords.contains("社矫"))
        assertEquals("10:18:02", SpotCheckSmsParser.formatDeadlineHms(res1.deadlineMillis, receivedAt, zone))
        assertEquals("10:18", SpotCheckSmsParser.formatDeadlineHm(res1.deadlineMillis, receivedAt, zone))

        // 验证隐私保护弹窗文案：仅显示“打卡提醒”与截止时间，绝不泄露社矫/核查/人脸/短信原文
        val popupTitle = SpotCheckSmsParser.buildDiscreetPopupTitle()
        val popupMsg = SpotCheckSmsParser.buildDiscreetPopupMessage(res1.deadlineMillis, receivedAt, false, zone)
        assertEquals("打卡提醒", popupTitle)
        assertEquals("请在 10:18 前完成打卡（剩余 60 分钟）", popupMsg)
        val forbiddenWords = listOf("社矫", "社区矫正", "核查", "人脸", "抽查", "生物识别", "短信", "🚨")
        for (word in forbiddenWords) {
            assertTrue("Popup title leaked $word", !popupTitle.contains(word))
            assertTrue("Popup message leaked $word", !popupMsg.contains(word))
        }

        // 模拟通知栏大字体折行导致的日期与时间跨行换行 -> 必须解析出完全相同的时间戳和双通道去重指纹
        val wrappedNotificationBody =
            "【广东省社矫平台】信息化核查通知：请你收到此信息后，使用运营商信息化核查APP或微信小程序在1小时(2026-12-08\n10:18:02前)内完成人脸签到。"
        val res2 = SpotCheckSmsParser.parse(
            sender = "106847962...",
            rawText = wrappedNotificationBody,
            config = SpotCheckConfig(),
            receivedAtMillis = receivedAt + 500L,
            zoneId = zone
        )
        assertNotNull(res2)
        assertEquals(expectedDeadline, res2!!.deadlineMillis)
        assertEquals(res1.fingerprint, res2.fingerprint)
    }

    @Test
    fun parsesMonthDay_timeOnlyCrossMidnight_chineseDuration_andFallback() {
        val cfg = SpotCheckConfig(defaultDurationMinutes = 60)

        // 1. 月日+时分
        val recv1 = epochMs(2026, 12, 8, 14, 0, 0)
        val r1 = SpotCheckSmsParser.parse(
            sender = "10690000",
            rawText = "【社区矫正】抽查通知：请于12月08日 15:30前完成位置核查。",
            config = cfg,
            receivedAtMillis = recv1,
            zoneId = zone
        )
        assertNotNull(r1)
        assertEquals(epochMs(2026, 12, 8, 15, 30, 0), r1!!.deadlineMillis)
        assertEquals(SpotCheckSmsParser.DeadlineSource.MONTH_DAY_TIME, r1.deadlineSource)

        // 2. 跨午夜仅时分（23:45 收到“请在 00:30 前”）
        val recvLate = epochMs(2026, 12, 8, 23, 45, 0)
        val r2 = SpotCheckSmsParser.parse(
            sender = "10690000",
            rawText = "【在矫通】随机抽查：请在 00:30 前登录小程序完成人脸签到。",
            config = cfg,
            receivedAtMillis = recvLate,
            zoneId = zone
        )
        assertNotNull(r2)
        assertEquals(epochMs(2026, 12, 9, 0, 30, 0), r2!!.deadlineMillis)
        assertEquals(SpotCheckSmsParser.DeadlineSource.TIME_OF_DAY, r2.deadlineSource)

        // 3. 中文相对时长（半小时内）
        val r3 = SpotCheckSmsParser.parse(
            sender = "广东省社矫平台",
            rawText = "通知：请收到短信后在半小时内完成生物识别签到。",
            config = cfg,
            receivedAtMillis = recv1,
            zoneId = zone
        )
        assertNotNull(r3)
        assertEquals(recv1 + 30 * 60_000L, r3!!.deadlineMillis)
        assertEquals(SpotCheckSmsParser.DeadlineSource.RELATIVE_DURATION, r3.deadlineSource)

        // 4. 无时间描述时回退到默认 60 分钟
        val r4 = SpotCheckSmsParser.parse(
            sender = "1068000",
            rawText = "【社区矫正】请立即打开小程序完成一次信息化核查。",
            config = cfg,
            receivedAtMillis = recv1,
            zoneId = zone
        )
        assertNotNull(r4)
        assertEquals(recv1 + 60 * 60_000L, r4!!.deadlineMillis)
        assertEquals(SpotCheckSmsParser.DeadlineSource.FALLBACK_DEFAULT, r4.deadlineSource)
    }

    @Test
    fun rejectsOrdinaryOtpExpressBankSms_andRespectsCustomKeywordsAndSwitch() {
        val now = epochMs(2026, 12, 8, 10, 0, 0)

        // 银行、快递、验证码、运营商流量提醒绝不误触
        assertNull(SpotCheckSmsParser.parse("95555", "【招商银行】您的验证码为 382910，请在5分钟内输入。", SpotCheckConfig(), now, zone))
        assertNull(SpotCheckSmsParser.parse("10681111", "【菜鸟驿站】您的包裹已到站，请于21:00前凭取件码领取。", SpotCheckConfig(), now, zone))
        assertNull(SpotCheckSmsParser.parse("10086", "【中国移动】您本月流量已使用80%，点击链接查看详情。", SpotCheckConfig(), now, zone))

        // 总开关关闭时不触发
        val disabledCfg = SpotCheckConfig(enabled = false)
        assertNull(
            SpotCheckSmsParser.parse(
                "10684796",
                SpotCheckSmsParser.buildSimulatedSmsBody(now, 60, zone),
                disabledCfg,
                now,
                zone
            )
        )

        // 用户自定义地方关键词触发
        val customCfg = SpotCheckConfig(keywords = listOf("电子督查报到"))
        val customRes = SpotCheckSmsParser.parse(
            "10698888",
            "请于45分钟内完成电子督查报到。",
            customCfg,
            now,
            zone
        )
        assertNotNull(customRes)
        assertEquals(now + 45 * 60_000L, customRes!!.deadlineMillis)
    }

    @Test
    fun computeNextChaseTriggerMillis_neverDriftsOnResume_andProgressesUntilDeadline() {
        val recv = epochMs(2026, 12, 8, 12, 48, 0)
        val deadline = epochMs(2026, 12, 8, 13, 18, 4) // 还原真机 30分04秒 窗口

        // 1. 首次响铃后 (lastReminded = 12:48:00)，无论在 12:49、12:51 切回前台多少次，下次触发恒定为 12:53:00
        val next1 = SpotCheckSmsParser.computeNextChaseTriggerMillis(recv, recv, deadline, chaseIntervalMinutes = 5)
        assertEquals(epochMs(2026, 12, 8, 12, 53, 0), next1)

        // 2. 模拟全程未确认连续追呼序列：应持续加密触发至少 7 次，绝不只响 1 次
        val firedTimes = mutableListOf<Long>()
        var lastFired = recv
        while (true) {
            val next = SpotCheckSmsParser.computeNextChaseTriggerMillis(recv, lastFired, deadline, chaseIntervalMinutes = 5)
                ?: break
            assertTrue("Next trigger must strictly advance by >=50s", next >= lastFired + 50_000L)
            assertTrue("Next trigger must stay before deadline", next < deadline)
            firedTimes += next
            lastFired = next
        }
        assertTrue("Expected >=7 follow-up chases in 30m window, got ${firedTimes.size}", firedTimes.size >= 7)
    }

    @Test
    fun expiredExplicitTimestamp_andBiometricOrReceiptNotices_neverFalseAlarm() {
        val afterDeadlineNow = epochMs(2026, 12, 10, 11, 30, 0)
        val morningSms = "【广东省社矫平台】信息化核查通知：请你收到此信息后，使用运营商信息化核查APP或微信小程序在1小时(2026-12-10 11:26:46前)内完成人脸签到。"

        // 1. 11:26:46 截止的短信在 11:30 绝不能被篡改为 +1小时复活，必须保持原截止时间 11:26:46 以便被过期防重放精准拦截！
        val parsed = SpotCheckSmsParser.parse("1068479627888302", morningSms, SpotCheckConfig(), afterDeadlineNow, zone)
        assertNotNull(parsed)
        assertEquals(epochMs(2026, 12, 10, 11, 26, 46), parsed!!.deadlineMillis)
        assertTrue(parsed.deadlineMillis < afterDeadlineNow - 2 * 60_000L)

        // 2. 银行/支付宝“生物识别”开通通知绝不误报
        assertNull(SpotCheckSmsParser.parse("95588", "【工商银行】您已成功开通生物识别快捷登录功能。", SpotCheckConfig(), afterDeadlineNow, zone))

        // 3. 签到完成回执或纯普法宣传短信绝不误报
        assertNull(SpotCheckSmsParser.parse("10684796", "【广东省社矫平台】温馨提示：您已完成本次人脸签到。", SpotCheckConfig(), afterDeadlineNow, zone))
        assertNull(SpotCheckSmsParser.parse("10684796", "【广东省社矫平台】节假日遵纪守法温馨提示。", SpotCheckConfig(), afterDeadlineNow, zone))
    }
}
