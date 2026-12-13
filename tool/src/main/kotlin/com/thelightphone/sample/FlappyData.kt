package com.thelightphone.sample

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlin.math.ceil

const val MAX_PLAY_MILLIS = 15 * 60 * 1000L      // 15 minutes of play time
const val COOLDOWN_MILLIS = 4 * 60 * 60 * 1000L  // 4 hours cooldown

enum class GameState { READY, PLAYING, GAME_OVER }

data class Pipe(
    val x: Float,
    val gapCenterY: Float,
    val passed: Boolean = false
)

data class FlappyUiState(
    val status: GameState = GameState.READY,
    val birdY: Float = 0.45f,
    val birdRotation: Float = 0f,
    val score: Int = 0,
    val bestScore: Int = 0,
    val gapHeight: Float = 0.32f,
    val groundY: Float = 1.0f,
    val pipes: List<Pipe> = emptyList(),
    val remainingPlayMillis: Long = MAX_PLAY_MILLIS,
    val cooldownRemainingMillis: Long = 0L
) {
    val isInCooldown: Boolean
        get() = cooldownRemainingMillis > 0L || remainingPlayMillis <= 0L

    val timerStatusLabel: String
        get() = if (cooldownRemainingMillis > 0L) {
            val totalMins = ceil(cooldownRemainingMillis / 60_000.0).toInt().coerceAtLeast(1)
            val hours = totalMins / 60
            val mins = totalMins % 60
            if (hours > 0) "Available in ${hours}h ${mins}m" else "Available in ${mins}m"
        } else {
            val minsLeft = ceil(remainingPlayMillis / 60_000.0).toInt().coerceAtLeast(0)
            "$minsLeft min left"
        }
}

class FlappyRepository(private val dataStore: DataStore<Preferences>) {
    private val bestScoreKey = intPreferencesKey("best_score")
    private val remainingPlayMillisKey = longPreferencesKey("remaining_play_millis")
    private val cooldownEndEpochMillisKey = longPreferencesKey("cooldown_end_epoch_millis")

    val bestScoreFlow: Flow<Int> = dataStore.data
        .map { prefs -> prefs[bestScoreKey] ?: 0 }

    val remainingPlayMillisFlow: Flow<Long> = dataStore.data
        .map { prefs -> prefs[remainingPlayMillisKey] ?: MAX_PLAY_MILLIS }

    val cooldownEndEpochMillisFlow: Flow<Long> = dataStore.data
        .map { prefs -> prefs[cooldownEndEpochMillisKey] ?: 0L }

    suspend fun saveBestScore(score: Int) {
        dataStore.edit { prefs ->
            val current = prefs[bestScoreKey] ?: 0
            if (score > current) {
                prefs[bestScoreKey] = score
            }
        }
    }

    suspend fun saveTimerState(remainingPlayMillis: Long, cooldownEndEpochMillis: Long) {
        dataStore.edit { prefs ->
            prefs[remainingPlayMillisKey] = remainingPlayMillis
            prefs[cooldownEndEpochMillisKey] = cooldownEndEpochMillis
        }
    }
}