package com.dakareminder.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

class SettingsRepository(private val context: Context) {

    companion object {
        const val DEFAULT_SIGN_APP_PACKAGE = "com.tencent.mm"
        private val SIGN_APP_PACKAGE_KEY = stringPreferencesKey("sign_app_package")
        private val LAST_NOTIFIED_TIME_KEY = stringPreferencesKey("last_notified_time")
        private val CHECK_INTERVAL_MINUTES_KEY = intPreferencesKey("check_interval_minutes")
        private val GUARDIAN_ENABLED_KEY = booleanPreferencesKey("guardian_enabled")
        private val GUARDIAN_SEND_KEY = stringPreferencesKey("guardian_send_key")
        private val GUARDIAN_NAME_KEY = stringPreferencesKey("guardian_name")
        private val ALARM_SOUND_URI_KEY = stringPreferencesKey("alarm_sound_uri")
        private val ALARM_SOUND_NAME_KEY = stringPreferencesKey("alarm_sound_name")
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
        context.dataStore.edit { preferences ->
            preferences[CHECK_INTERVAL_MINUTES_KEY] = minutes
        }
        SettingsCache.updateCheckIntervalMinutes(minutes)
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

    suspend fun saveAlarmSound(uri: String, name: String) {
        context.dataStore.edit { preferences ->
            preferences[ALARM_SOUND_URI_KEY] = uri
            preferences[ALARM_SOUND_NAME_KEY] = name
        }
    }

    suspend fun clearAlarmSound() {
        context.dataStore.edit { preferences ->
            preferences.remove(ALARM_SOUND_URI_KEY)
            preferences.remove(ALARM_SOUND_NAME_KEY)
        }
    }
}
