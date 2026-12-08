package com.dakareminder.app.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import com.dakareminder.app.util.CheckInRuleConfig
import com.dakareminder.app.util.SpotCheckConfig

val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

/**
 * 记录最近一次前往外部打卡平台的上下文，10分钟内切回本应用时首页给出验证确认承接条
 */
object SignPlatformLaunchTracker {
    data class LaunchContext(
        val periodIndex: Int,
        val platformName: String,
        val launchedAtMillis: Long
    )

    data class SpotCheckLaunchContext(
        val spotCheckId: String,
        val platformName: String,
        val launchedAtMillis: Long
    )

    @Volatile
    var lastLaunch: LaunchContext? = null
        private set

    @Volatile
    var lastSpotCheckLaunch: SpotCheckLaunchContext? = null
        private set

    fun record(periodIndex: Int, platformName: String, nowMillis: Long = System.currentTimeMillis()) {
        if (periodIndex < 0) return
        lastLaunch = LaunchContext(periodIndex, platformName, nowMillis)
    }

    fun recordSpotCheck(spotCheckId: String, platformName: String, nowMillis: Long = System.currentTimeMillis()) {
        if (spotCheckId.isBlank()) return
        lastSpotCheckLaunch = SpotCheckLaunchContext(spotCheckId, platformName, nowMillis)
    }

    fun clear() {
        lastLaunch = null
    }

    fun clearSpotCheck() {
        lastSpotCheckLaunch = null
    }
}

class SettingsRepository(private val context: Context) {

    companion object {
        const val DEFAULT_SIGN_APP_PACKAGE = "com.tencent.mm"
        const val SIGN_MODE_MANUAL_ONLY = "daka.sign.manual_only"
        const val SIGN_WEB_PREFIX = "daka.sign.web:"

        private val SIGN_APP_PACKAGE_KEY = stringPreferencesKey("sign_app_package")
        private val LAST_NOTIFIED_TIME_KEY = stringPreferencesKey("last_notified_time")
        private val CHECK_INTERVAL_MINUTES_KEY = intPreferencesKey("check_interval_minutes")
        private val GUARDIAN_ENABLED_KEY = booleanPreferencesKey("guardian_enabled")
        private val GUARDIAN_SEND_KEY = stringPreferencesKey("guardian_send_key")
        private val GUARDIAN_NAME_KEY = stringPreferencesKey("guardian_name")
        private val LAST_GUARDIAN_PUSH_KEY = stringPreferencesKey("last_guardian_push_summary")
        private val ALARM_SOUND_URI_KEY = stringPreferencesKey("alarm_sound_uri")
        private val ALARM_SOUND_NAME_KEY = stringPreferencesKey("alarm_sound_name")
        private val CHECK_IN_RULE_JSON_KEY = stringPreferencesKey("check_in_rule_config_v1")
        private val SPOT_CHECK_CONFIG_JSON_KEY = stringPreferencesKey("spot_check_config_v1")
        private val ruleJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        fun isManualOnly(target: String): Boolean =
            target.isBlank() || target == SIGN_MODE_MANUAL_ONLY

        fun isWebUrl(target: String): Boolean =
            target.startsWith(SIGN_WEB_PREFIX)

        fun extractWebUrl(target: String): String =
            if (isWebUrl(target)) target.removePrefix(SIGN_WEB_PREFIX) else ""

        fun buildWebTarget(rawUrl: String): String? {
            val trimmed = rawUrl.trim()
            if (trimmed.isEmpty()) return null
            val normalized = if (
                trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true)
            ) {
                trimmed
            } else {
                "https://$trimmed"
            }
            val parsed = runCatching { java.net.URI(normalized) }.getOrNull() ?: return null
            val scheme = parsed.scheme?.lowercase() ?: return null
            if (scheme != "http" && scheme != "https") return null
            if (parsed.host.isNullOrBlank()) return null
            return "$SIGN_WEB_PREFIX$normalized"
        }

        fun resolveShortPlatformName(context: Context, target: String): String {
            if (isManualOnly(target)) return "官方平台"
            if (isWebUrl(target)) return "打卡网页"
            return runCatching {
                context.packageManager.getApplicationLabel(
                    context.packageManager.getApplicationInfo(target, 0)
                ).toString()
            }.getOrElse {
                if (target == DEFAULT_SIGN_APP_PACKAGE) "微信" else "打卡平台"
            }
        }

        fun resolveDisplayName(context: Context, target: String): String {
            if (isManualOnly(target)) return "仅提醒，不自动跳转（自行打开官方平台）"
            if (isWebUrl(target)) return "打卡网页（${extractWebUrl(target)}）"
            return runCatching {
                context.packageManager.getApplicationLabel(
                    context.packageManager.getApplicationInfo(target, 0)
                ).toString()
            }.getOrElse {
                if (target == DEFAULT_SIGN_APP_PACKAGE) "微信（未安装）" else "$target（未安装）"
            }
        }

        fun createLaunchIntent(context: Context, target: String): Intent? {
            if (isManualOnly(target)) return null
            if (isWebUrl(target)) {
                val url = extractWebUrl(target)
                if (url.isBlank()) return null
                return Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            return context.packageManager.getLaunchIntentForPackage(target)
        }
    }

    val signAppPackage: Flow<String> = context.dataStore.data.map { preferences ->
        preferences[SIGN_APP_PACKAGE_KEY] ?: DEFAULT_SIGN_APP_PACKAGE
    }

    suspend fun setSignAppPackage(packageName: String) {
        require(packageName.isNotBlank())
        context.dataStore.edit { it[SIGN_APP_PACKAGE_KEY] = packageName }
    }

    val lastNotifiedTime: Flow<String> = context.dataStore.data.map { preferences ->
        preferences[LAST_NOTIFIED_TIME_KEY] ?: ""
    }

    val checkIntervalMinutes: Flow<Int> = context.dataStore.data.map { preferences ->
        preferences[CHECK_INTERVAL_MINUTES_KEY] ?: com.dakareminder.app.util.AppConstants.CHECK_INTERVAL_MINUTES
    }

    val guardianEnabled: Flow<Boolean> = context.dataStore.data.map { preferences ->
        preferences[GUARDIAN_ENABLED_KEY] ?: false
    }

    val guardianSendKey: Flow<String> = context.dataStore.data.map { preferences ->
        preferences[GUARDIAN_SEND_KEY] ?: ""
    }

    val guardianName: Flow<String> = context.dataStore.data.map { preferences ->
        preferences[GUARDIAN_NAME_KEY] ?: ""
    }

    val lastGuardianPushSummary: Flow<String> = context.dataStore.data.map { preferences ->
        preferences[LAST_GUARDIAN_PUSH_KEY] ?: ""
    }

    val alarmSoundUri: Flow<String> = context.dataStore.data.map { preferences ->
        preferences[ALARM_SOUND_URI_KEY] ?: ""
    }

    val alarmSoundName: Flow<String> = context.dataStore.data.map { preferences ->
        preferences[ALARM_SOUND_NAME_KEY] ?: ""
    }

    suspend fun saveLastNotifiedTime(time: String) {
        context.dataStore.edit { preferences ->
            preferences[LAST_NOTIFIED_TIME_KEY] = time
        }
    }

    suspend fun saveCheckIntervalMinutes(minutes: Int) {
        val safeMinutes = minutes.coerceAtLeast(com.dakareminder.app.util.AppConstants.MIN_CHECK_INTERVAL_MINUTES)
        context.dataStore.edit { preferences ->
            preferences[CHECK_INTERVAL_MINUTES_KEY] = safeMinutes
        }
        SettingsCache.updateCheckIntervalMinutes(safeMinutes)
    }

    suspend fun setGuardianEnabled(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[GUARDIAN_ENABLED_KEY] = enabled
        }
        SettingsCache.updateGuardianEnabled(enabled)
    }

    suspend fun saveGuardianSendKey(key: String) {
        context.dataStore.edit { preferences ->
            preferences[GUARDIAN_SEND_KEY] = key
        }
    }

    suspend fun saveGuardianName(name: String) {
        context.dataStore.edit { preferences ->
            preferences[GUARDIAN_NAME_KEY] = name
        }
    }

    suspend fun saveLastGuardianPushSummary(summary: String) {
        context.dataStore.edit { preferences ->
            preferences[LAST_GUARDIAN_PUSH_KEY] = summary
        }
    }

    suspend fun saveAlarmSound(uri: String, name: String) {
        context.dataStore.edit { preferences ->
            preferences[ALARM_SOUND_URI_KEY] = uri
            preferences[ALARM_SOUND_NAME_KEY] = name
        }
    }

    val checkInRuleConfig: Flow<CheckInRuleConfig> = context.dataStore.data.map { preferences ->
        val raw = preferences[CHECK_IN_RULE_JSON_KEY].orEmpty()
        if (raw.isBlank()) {
            CheckInRuleConfig()
        } else {
            runCatching { ruleJson.decodeFromString<CheckInRuleConfig>(raw).sanitized() }
                .getOrDefault(CheckInRuleConfig())
        }
    }

    suspend fun getCheckInRuleConfigOnce(): CheckInRuleConfig = checkInRuleConfig.first()

    suspend fun saveCheckInRuleConfig(config: CheckInRuleConfig) {
        val clean = config.sanitized()
        val encoded = ruleJson.encodeToString(clean)
        context.dataStore.edit { preferences ->
            preferences[CHECK_IN_RULE_JSON_KEY] = encoded
        }
        SettingsCache.updateCheckInRuleConfig(clean)
    }

    val spotCheckConfig: Flow<SpotCheckConfig> = context.dataStore.data.map { preferences ->
        val raw = preferences[SPOT_CHECK_CONFIG_JSON_KEY].orEmpty()
        if (raw.isBlank()) {
            SpotCheckConfig()
        } else {
            runCatching { ruleJson.decodeFromString<SpotCheckConfig>(raw).sanitized() }
                .getOrDefault(SpotCheckConfig())
        }
    }

    suspend fun getSpotCheckConfigOnce(): SpotCheckConfig = spotCheckConfig.first()

    suspend fun saveSpotCheckConfig(config: SpotCheckConfig) {
        val clean = config.sanitized()
        val encoded = ruleJson.encodeToString(clean)
        context.dataStore.edit { preferences ->
            preferences[SPOT_CHECK_CONFIG_JSON_KEY] = encoded
        }
    }

    suspend fun clearAlarmSound() {
        context.dataStore.edit { preferences ->
            preferences.remove(ALARM_SOUND_URI_KEY)
            preferences.remove(ALARM_SOUND_NAME_KEY)
        }
    }
}
