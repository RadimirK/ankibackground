package com.ankibackground.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "settings")

const val MAX_DAILY_NEW_LIMIT = 500

@kotlinx.serialization.Serializable
data class AppSettings(
    val dailyNewLimit: Int = 20,
    val playExamples: Boolean = true,
    val ttsVoice: String = "",
    val ttsRate: Float = 1.0f,
    val sideButtonsEnabled: Boolean = false,
    val volumePercent: Int = 70,
    val volumeKeys: VolumeKeyBindings = VolumeKeyBindings(),
    val fourRatingsEnabled: Boolean = false
)

class SettingsRepository(private val context: Context) {
    private object Keys {
        val dailyNewLimit = intPreferencesKey("daily_new_limit")
        val playExamples = booleanPreferencesKey("play_examples")
        val ttsVoice = stringPreferencesKey("tts_voice")
        val ttsRate = floatPreferencesKey("tts_rate")
        val sideButtonsEnabled = booleanPreferencesKey("side_buttons_enabled")
        val volumePercent = intPreferencesKey("volume_percent")
        val fourRatingsEnabled = booleanPreferencesKey("four_ratings_enabled")
        val volumeKeys = VolumeKeyGesture.entries.associateWith { gesture ->
            stringPreferencesKey("volume_key_${gesture.name.lowercase()}")
        }
    }

    val settings: Flow<AppSettings> = context.dataStore.data.map { prefs ->
        val defaults = VolumeKeyBindings()
        fun binding(gesture: VolumeKeyGesture): VolumeKeyAction = VolumeKeyAction.entries
            .firstOrNull { it.name == prefs[Keys.volumeKeys.getValue(gesture)] } ?: defaults[gesture]

        AppSettings(
            dailyNewLimit = (prefs[Keys.dailyNewLimit] ?: 20).coerceIn(0, MAX_DAILY_NEW_LIMIT),
            playExamples = prefs[Keys.playExamples] ?: true,
            ttsVoice = prefs[Keys.ttsVoice] ?: "",
            ttsRate = (prefs[Keys.ttsRate] ?: 1.0f).coerceIn(0.5f, 2.0f),
            sideButtonsEnabled = prefs[Keys.sideButtonsEnabled] ?: false,
            volumePercent = (prefs[Keys.volumePercent] ?: 70).coerceIn(0, 100),
            volumeKeys = VolumeKeyBindings(
                upPress = binding(VolumeKeyGesture.UP_PRESS),
                downPress = binding(VolumeKeyGesture.DOWN_PRESS),
                upHold = binding(VolumeKeyGesture.UP_HOLD),
                downHold = binding(VolumeKeyGesture.DOWN_HOLD)
            ),
            fourRatingsEnabled = prefs[Keys.fourRatingsEnabled] ?: false
        )
    }

    suspend fun current(): AppSettings = settings.first()

    suspend fun restore(value: AppSettings) {
        context.dataStore.edit { prefs ->
            prefs[Keys.dailyNewLimit] = value.dailyNewLimit.coerceIn(0, MAX_DAILY_NEW_LIMIT)
            prefs[Keys.playExamples] = value.playExamples
            prefs[Keys.ttsVoice] = value.ttsVoice
            prefs[Keys.ttsRate] = value.ttsRate.coerceIn(0.5f, 2f)
            prefs[Keys.sideButtonsEnabled] = value.sideButtonsEnabled
            prefs[Keys.volumePercent] = value.volumePercent.coerceIn(0, 100)
            prefs[Keys.fourRatingsEnabled] = value.fourRatingsEnabled
            VolumeKeyGesture.entries.forEach { prefs[Keys.volumeKeys.getValue(it)] = value.volumeKeys[it].name }
        }
    }

    suspend fun setDailyNewLimit(value: Int) {
        context.dataStore.edit { it[Keys.dailyNewLimit] = value.coerceIn(0, MAX_DAILY_NEW_LIMIT) }
    }

    suspend fun setPlayExamples(value: Boolean) {
        context.dataStore.edit { it[Keys.playExamples] = value }
    }

    suspend fun setTtsVoice(value: String) {
        context.dataStore.edit { it[Keys.ttsVoice] = value }
    }

    suspend fun setTtsRate(value: Float) {
        context.dataStore.edit { it[Keys.ttsRate] = value.coerceIn(0.5f, 2.0f) }
    }

    suspend fun setSideButtonsEnabled(value: Boolean) {
        context.dataStore.edit { it[Keys.sideButtonsEnabled] = value }
    }

    suspend fun setVolumePercent(value: Int) {
        context.dataStore.edit { it[Keys.volumePercent] = value.coerceIn(0, 100) }
    }

    suspend fun setVolumeKeyAction(gesture: VolumeKeyGesture, action: VolumeKeyAction) {
        context.dataStore.edit { it[Keys.volumeKeys.getValue(gesture)] = action.name }
    }

    suspend fun setFourRatingsEnabled(value: Boolean) {
        context.dataStore.edit { it[Keys.fourRatingsEnabled] = value }
    }
}
