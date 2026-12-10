package com.dakareminder.app.util

import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Serializable
data class SpotCheckConfig(
    val enabled: Boolean = true,
    val keywords: List<String> = DEFAULT_KEYWORDS,
    val defaultDurationMinutes: Int = 60,
    val chaseIntervalMinutes: Int = 5,
    val allowNonSmsApps: Boolean = false
) {
    fun sanitized(): SpotCheckConfig {
        val cleanedKeywords = keywords
            .map { it.trim() }
            .filter { it.length >= 2 && it != "生物识别" }
            .distinct()
            .ifEmpty { DEFAULT_KEYWORDS }
        return copy(
            keywords = cleanedKeywords,
            defaultDurationMinutes = defaultDurationMinutes.coerceIn(10, 360),
            chaseIntervalMinutes = chaseIntervalMinutes.coerceIn(2, 30)
        )
    }

    companion object {
        val DEFAULT_KEYWORDS: List<String> = listOf(
            "信息化核查",
            "人脸签到",
            "人脸核查",
            "位置核查",
            "随机抽查",
            "抽查签到",
            "生物识别签到",
            "社矫",
            "社区矫正",
            "在矫"
        )

        private val ACTION_REQUIRED_WORDS = listOf("核查", "签到", "抽查", "打卡", "越界", "立即返回")
        private val BROAD_ORG_ONLY_WORDS = setOf("社矫", "社区矫正", "在矫")
        private val COMPLETION_RECEIPT_WORDS = listOf("已完成", "签到成功", "核查成功", "打卡成功", "通过核查")

        fun hasRequiredActionContext(text: String, matchedKeywords: List<String>): Boolean {
            // 排除“您已完成签到 / 签到成功”回执通知误报
            if (COMPLETION_RECEIPT_WORDS.any { text.contains(it) } &&
                !text.contains("请你") && !text.contains("请于") && !text.contains("请在")
            ) {
                return false
            }
            // 若仅命中“社矫/社区矫正/在矫”机构词（如节假日普法宣传），必须同时包含核查/签到/抽查等动作要求才触发
            val hasSpecificActionKeyword = matchedKeywords.any { it !in BROAD_ORG_ONLY_WORDS }
            if (hasSpecificActionKeyword) return true
            return ACTION_REQUIRED_WORDS.any { text.contains(it) }
        }
    }
}

object SpotCheckSmsParser {

    enum class DeadlineSource {
        EXACT_DATETIME,
        MONTH_DAY_TIME,
        TIME_OF_DAY,
        RELATIVE_DURATION,
        FALLBACK_DEFAULT
    }

    data class ParseResult(
        val sender: String,
        val normalizedBody: String,
        val rawBody: String,
        val matchedKeywords: List<String>,
        val receivedAtMillis: Long,
        val deadlineMillis: Long,
        val deadlineSource: DeadlineSource,
        val fingerprint: String
    )

    // 1. 完整年月日时分(秒)，例如：2026-12-08 10:18:02前（兼容跨行折行空白、全角冒号、斜杠或中文年月日）
    private val FULL_DATETIME_REGEX = Regex(
        """(20\d{2})\s*[-/.年]\s*(\d{1,2})\s*[-/.月]\s*(\d{1,2})[日号]?\s+(\d{1,2})\s*[:：时点]\s*(\d{1,2})(?:\s*[:：分]\s*(\d{1,2})秒?)?"""
    )

    // 2. 月日+时分(秒)，例如：12月08日 10:18前 / 12-08 10:18:00前
    private val MONTH_DAY_TIME_REGEX = Regex(
        """(?<!\d)(\d{1,2})\s*[-/月]\s*(\d{1,2})[日号]\s*(\d{1,2})\s*[:：时点]\s*(\d{1,2})(?:\s*[:：分]\s*(\d{1,2})秒?)?"""
    )

    // 3. 仅当日时分(秒)截止，例如：请在 10:18:02 前 / 于11时30分前 / 截止15:00
    private val TIME_ONLY_DEADLINE_REGEX = Regex(
        """(?:在|于|截止|截至|限)\s*(\d{1,2})\s*[:：时点]\s*(\d{1,2})(?:\s*[:：分]\s*(\d{1,2})秒?)?\s*(?:前|之前|内|以前)"""
    )

    // 4a. 阿拉伯数字相对时长：在1小时(...)内 / 30分钟内 / 1.5小时内
    private val NUMERIC_DURATION_REGEX = Regex(
        """(\d+(?:\.\d+)?)\s*(?:个)?\s*(小时|钟头|分钟|分)(?:[^。！？\n]{0,40}?(?:内|前|完成|签到|核查))?"""
    )

    // 4b. 中文常见时长：半小时 / 一小时 / 两小时 / 二小时 / 三十分钟 / 十五分钟 / 四十五分钟
    private val CHINESE_DURATION_REGEX = Regex(
        """(半\s*(?:个)?\s*小时|一\s*(?:个)?\s*小时|两\s*(?:个)?\s*小时|二\s*(?:个)?\s*小时|十五\s*分钟|二十\s*分钟|三十\s*分钟|四十\s*分钟|四十五\s*分钟|六十\s*分钟)"""
    )

    private val hmSecFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")
    private val hmFormatter = DateTimeFormatter.ofPattern("HH:mm")
    private val mdHmFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")

    /**
     * 解析疑似核查短信/通知文本；若未命中任何配置关键词则返回 null。
     */
    fun parse(
        sender: String,
        rawText: String,
        config: SpotCheckConfig = SpotCheckConfig(),
        receivedAtMillis: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): ParseResult? {
        val cleanCfg = config.sanitized()
        if (!cleanCfg.enabled) return null

        val trimmedBody = rawText.trim()
        if (trimmedBody.length < 4) return null

        // 合并发送方标题与正文做关键词检索（兼容通知栏标题为“广东省社矫平台”、正文为“请你收到此信息后...”的拆分展示）
        val combinedForMatch = "${sender.trim()} $trimmedBody"
        val matched = cleanCfg.keywords.filter { kw ->
            combinedForMatch.contains(kw, ignoreCase = true)
        }
        if (matched.isEmpty()) return null
        if (!SpotCheckConfig.hasRequiredActionContext(combinedForMatch, matched)) return null

        // 将跨行折行的日期时间空白规整为单空格，方便正则稳定提取
        val collapsedText = trimmedBody.replace(Regex("""\s+"""), " ")
        val receivedZdt = Instant.ofEpochMilli(receivedAtMillis).atZone(zoneId)
        val receivedDate = receivedZdt.toLocalDate()

        val (deadlineMillis, source) = extractDeadlineMillis(
            text = collapsedText,
            receivedDate = receivedDate,
            receivedAtMillis = receivedAtMillis,
            fallbackDurationMinutes = cleanCfg.defaultDurationMinutes,
            zoneId = zoneId
        )

        val normalizedForDedup = buildNormalizedText(collapsedText)
        val deadlineMinuteBucket = deadlineMillis / 60_000L
        val fingerprint = "${normalizedForDedup.hashCode()}_$deadlineMinuteBucket"

        return ParseResult(
            sender = sender.trim().ifEmpty { "短信通知" },
            normalizedBody = collapsedText,
            rawBody = trimmedBody,
            matchedKeywords = matched,
            receivedAtMillis = receivedAtMillis,
            deadlineMillis = deadlineMillis,
            deadlineSource = source,
            fingerprint = fingerprint
        )
    }

    fun extractDeadlineMillis(
        text: String,
        receivedDate: LocalDate,
        receivedAtMillis: Long,
        fallbackDurationMinutes: Int = 60,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): Pair<Long, DeadlineSource> {
        // 1. 优先匹配精确到秒/分的完整 YYYY-MM-DD HH:mm(:ss)
        FULL_DATETIME_REGEX.find(text)?.let { m ->
            val year = m.groupValues[1].toIntOrNull()
            val month = m.groupValues[2].toIntOrNull()
            val day = m.groupValues[3].toIntOrNull()
            val hour = m.groupValues[4].toIntOrNull()
            val minute = m.groupValues[5].toIntOrNull()
            val second = m.groupValues.getOrNull(6)?.takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 0
            if (year != null && month != null && day != null && hour != null && minute != null) {
                val parsed = runCatching {
                    LocalDateTime.of(year, month, day, hour, minute, second.coerceIn(0, 59))
                        .atZone(zoneId)
                        .toInstant()
                        .toEpochMilli()
                }.getOrNull()
                if (parsed != null) {
                    return parsed to DeadlineSource.EXACT_DATETIME
                }
            }
        }

        // 2. 匹配 MM月DD日 HH:mm(:ss)
        MONTH_DAY_TIME_REGEX.find(text)?.let { m ->
            val month = m.groupValues[1].toIntOrNull()
            val day = m.groupValues[2].toIntOrNull()
            val hour = m.groupValues[3].toIntOrNull()
            val minute = m.groupValues[4].toIntOrNull()
            val second = m.groupValues.getOrNull(5)?.takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 0
            if (month != null && day != null && hour != null && minute != null) {
                val parsed = runCatching {
                    var candidate = LocalDateTime.of(receivedDate.year, month, day, hour, minute, second.coerceIn(0, 59))
                    // 跨年边界（如 12月31日 23:30 收到 1月1日 00:30 截止）
                    if (receivedDate.monthValue == 12 && month == 1) {
                        candidate = candidate.plusYears(1)
                    }
                    candidate.atZone(zoneId).toInstant().toEpochMilli()
                }.getOrNull()
                if (parsed != null) {
                    return parsed to DeadlineSource.MONTH_DAY_TIME
                }
            }
        }

        // 3. 匹配当日 HH:mm(:ss) 前
        TIME_ONLY_DEADLINE_REGEX.find(text)?.let { m ->
            val hour = m.groupValues[1].toIntOrNull()
            val minute = m.groupValues[2].toIntOrNull()
            val second = m.groupValues.getOrNull(3)?.takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 0
            if (hour != null && minute != null && hour in 0..23 && minute in 0..59) {
                var candidate = LocalDateTime.of(receivedDate, LocalTime.of(hour, minute, second.coerceIn(0, 59)))
                    .atZone(zoneId)
                    .toInstant()
                    .toEpochMilli()
                // 若收到时间是 23:40，短信写“请在 00:40 前”，自动顺延到次日凌晨
                if (candidate < receivedAtMillis - 15 * 60_000L) {
                    candidate += 24 * 3600_000L
                }
                return candidate to DeadlineSource.TIME_OF_DAY
            }
        }

        // 4. 匹配相对时长（如 1小时内 / 30分钟内 / 半小时内）
        extractRelativeDurationMinutes(text)?.let { mins ->
            val clampedMins = mins.coerceIn(5, 720)
            return (receivedAtMillis + clampedMins * 60_000L) to DeadlineSource.RELATIVE_DURATION
        }

        // 5. 兜底默认时长（默认 60 分钟）
        val safeFallback = fallbackDurationMinutes.coerceIn(10, 360)
        return (receivedAtMillis + safeFallback * 60_000L) to DeadlineSource.FALLBACK_DEFAULT
    }

    internal fun extractRelativeDurationMinutes(text: String): Int? {
        NUMERIC_DURATION_REGEX.find(text)?.let { m ->
            val num = m.groupValues[1].toDoubleOrNull()
            val unit = m.groupValues[2]
            if (num != null && num > 0.0) {
                val mins = if (unit.startsWith("小") || unit.startsWith("钟")) {
                    (num * 60.0).toInt()
                } else {
                    num.toInt()
                }
                if (mins in 3..720) return mins
            }
        }
        CHINESE_DURATION_REGEX.find(text)?.let { m ->
            val raw = m.groupValues[1].replace(Regex("""\s+"""), "")
            return when {
                raw.startsWith("半") -> 30
                raw.startsWith("一") || raw.startsWith("六十") -> 60
                raw.startsWith("两") || raw.startsWith("二") -> {
                    if (raw.contains("小时")) 120 else 20
                }
                raw.startsWith("十五") -> 15
                raw.startsWith("三十") -> 30
                raw.startsWith("四十五") -> 45
                raw.startsWith("四十") -> 40
                else -> null
            }
        }
        return null
    }

    fun buildNormalizedText(text: String): String {
        return text
            .lowercase()
            .filter { it.isLetterOrDigit() || it.code in 0x4E00..0x9FFF }
    }

    fun formatDeadlineHms(
        deadlineMillis: Long,
        nowMillis: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String {
        val dlZdt = Instant.ofEpochMilli(deadlineMillis).atZone(zoneId)
        val nowZdt = Instant.ofEpochMilli(nowMillis).atZone(zoneId)
        return if (dlZdt.toLocalDate() == nowZdt.toLocalDate()) {
            if (dlZdt.second != 0) dlZdt.toLocalTime().format(hmSecFormatter)
            else dlZdt.toLocalTime().format(hmFormatter)
        } else {
            dlZdt.format(mdHmFormatter)
        }
    }

    /**
     * 低调简洁的截止时刻格式（同日仅显示 HH:mm，跨日显示 MM-dd HH:mm），避免弹窗显得突兀
     */
    fun formatDeadlineHm(
        deadlineMillis: Long,
        nowMillis: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String {
        val dlZdt = Instant.ofEpochMilli(deadlineMillis).atZone(zoneId)
        val nowZdt = Instant.ofEpochMilli(nowMillis).atZone(zoneId)
        return if (dlZdt.toLocalDate() == nowZdt.toLocalDate()) {
            dlZdt.toLocalTime().format(hmFormatter)
        } else {
            dlZdt.format(mdHmFormatter)
        }
    }

    /**
     * 隐私保护：所有弹窗、悬浮窗、通知栏统一使用普通「打卡提醒」标题，不外露任何敏感字样
     */
    fun buildDiscreetPopupTitle(): String = "打卡提醒"

    /**
     * 隐私保护：弹窗与通知副标题仅提示截止时间与剩余分钟，绝不外露短信原文与核查/社矫等词汇
     */
    fun buildDiscreetPopupMessage(
        deadlineMillis: Long,
        nowMillis: Long = System.currentTimeMillis(),
        isSimulatedTest: Boolean = false,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String {
        val remainMs = (deadlineMillis - nowMillis).coerceAtLeast(0L)
        val remainMin = ((remainMs + 59_999L) / 60_000L).coerceAtLeast(1L)
        val dlText = formatDeadlineHm(deadlineMillis, nowMillis, zoneId)
        val testSuffix = if (isSimulatedTest) " · 测试" else ""
        return "请在 $dlText 前完成打卡（剩余 ${remainMin} 分钟$testSuffix）"
    }

    /**
     * 纯函数计算下一次限时追呼/冲刺的精确触发时间戳（严格锚定 max(receivedAt, lastRemindedAt)，绝不随 onResume 刷新向后漂移）。
     * - 距截止 >15 分钟：按用户设定间隔（默认每 5 分钟）追呼
     * - 距截止 <=15 分钟：自动加密为不超过每 3 分钟追呼
     * - 叠加截止前 30 / 15 / 10 / 5 / 2 / 1 分钟冲刺节点，取最近一个距离上次响铃 >=50 秒的未来节点
     */
    fun computeNextChaseTriggerMillis(
        receivedAtMillis: Long,
        lastRemindedAtMillis: Long,
        deadlineMillis: Long,
        chaseIntervalMinutes: Int = 5
    ): Long? {
        val baseMillis = maxOf(receivedAtMillis, lastRemindedAtMillis)
        if (baseMillis >= deadlineMillis - 20_000L) return null

        val remainFromBase = deadlineMillis - baseMillis
        val cleanInterval = chaseIntervalMinutes.coerceIn(2, 30)
        val effectiveIntervalMin = when {
            remainFromBase <= 15 * 60_000L -> minOf(cleanInterval, 3)
            remainFromBase <= 25 * 60_000L -> minOf(cleanInterval, 5)
            else -> cleanInterval
        }

        val candidates = mutableListOf<Long>()
        candidates += (baseMillis + effectiveIntervalMin * 60_000L)

        for (leadMin in listOf(30, 15, 10, 5, 2)) {
            candidates += (deadlineMillis - leadMin * 60_000L)
        }
        if (remainFromBase > 105_000L) {
            candidates += (deadlineMillis - 60_000L)
        }

        val minAllowed = baseMillis + 50_000L
        val maxAllowed = deadlineMillis - 15_000L
        return candidates
            .filter { it in minAllowed..maxAllowed }
            .minOrNull()
    }

    /**
     * 生成官方样例模拟测试短信（截止时间设为当前时间 +60 分钟，1:1 还原真实短信格式）
     */
    fun buildSimulatedSmsBody(
        nowMillis: Long = System.currentTimeMillis(),
        durationMinutes: Int = 60,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String {
        val deadlineZdt = Instant.ofEpochMilli(nowMillis + durationMinutes * 60_000L).atZone(zoneId)
        val fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
        return "【社矫平台模拟测试】信息化核查通知：请你收到此信息后，使用运营商信息化核查APP或微信小程序在1小时(${deadlineZdt.format(fmt)}前)内完成人脸签到。"
    }
}
