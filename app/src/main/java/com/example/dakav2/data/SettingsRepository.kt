package com.example.dakav2.data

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
        private val AUTHORIZATION_KEY = stringPreferencesKey("authorization")
        private val LAST_NOTIFIED_TIME_KEY = stringPreferencesKey("last_notified_time")
        private val MANUAL_MODE_KEY = booleanPreferencesKey("manual_mode")
        private val CHECK_INTERVAL_MINUTES_KEY = intPreferencesKey("check_interval_minutes")
        private val GUARDIAN_ENABLED_KEY = booleanPreferencesKey("guardian_enabled")
        private val GUARDIAN_SEND_KEY = stringPreferencesKey("guardian_send_key")
        private val GUARDIAN_NAME_KEY = stringPreferencesKey("guardian_name")
    }

    val authorization: Flow<String> = context.dataStore.data.map { preferences ->
        preferences[AUTHORIZATION_KEY] ?: ""
    }

    val lastNotifiedTime: Flow<String> = context.dataStore.data.map { preferences ->
        preferences[LAST_NOTIFIED_TIME_KEY] ?: ""
    }

    val isManualMode: Flow<Boolean> = context.dataStore.data.map { preferences ->
        preferences[MANUAL_MODE_KEY] ?: true
    }

    val checkIntervalMinutes: Flow<Int> = context.dataStore.data.map { preferences ->
        preferences[CHECK_INTERVAL_MINUTES_KEY] ?: com.example.dakav2.util.AppConstants.CHECK_INTERVAL_MINUTES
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

    suspend fun saveAuthorization(token: String) {
        context.dataStore.edit { preferences ->
            preferences[AUTHORIZATION_KEY] = token
        }
    }

    suspend fun saveLastNotifiedTime(time: String) {
        context.dataStore.edit { preferences ->
            preferences[LAST_NOTIFIED_TIME_KEY] = time
        }
    }

    suspend fun setManualMode(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[MANUAL_MODE_KEY] = enabled
        }
    }

    suspend fun saveCheckIntervalMinutes(minutes: Int) {
        context.dataStore.edit { preferences ->
            preferences[CHECK_INTERVAL_MINUTES_KEY] = minutes
        }
        SettingsCache.setCheckIntervalMinutes(minutes)
    }

    suspend fun setGuardianEnabled(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[GUARDIAN_ENABLED_KEY] = enabled
        }
        // 同步到缓存，供同步读取使用
        SettingsCache.setGuardianEnabled(enabled)
    }

    suspend fun saveGuardianSendKey(key: String) {
        context.dataStore.edit { preferences ->
            preferences[GUARDIAN_SEND_KEY] = key
        }
        SettingsCache.setGuardianSendKey(key)
    }

    suspend fun saveGuardianName(name: String) {
        context.dataStore.edit { preferences ->
            preferences[GUARDIAN_NAME_KEY] = name
        }
        SettingsCache.setGuardianName(name)
    }
}
