package com.thelightphone.sample

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.lifecycle.viewModelScope
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SimpleLightScreen
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max
import kotlin.random.Random

class HomeScreenViewModel(
    dataStore: DataStore<Preferences>
) : LightViewModel<Unit>() {

    private val repository = FlappyRepository(dataStore)

    private val _uiState = MutableStateFlow(FlappyUiState())
    val uiState: StateFlow<FlappyUiState> = _uiState.asStateFlow()

    private var playTimerJob: Job? = null
    private var cooldownTickerJob: Job? = null
    private var cooldownEndEpochMillis: Long = 0L

    private var velocityY = 0f

    // Snappy physics + progressive difficulty ramp
    private val gravity = 4.1f
    private val flapImpulse = -1.04f
    private val maxFallSpeed = 1.65f
    private val pipeWidth = 0.14f
    private val groundY = 1.0f
    private val birdX = 0.28f
    private val birdRadius = 0.021f

    private var lastGapY = 0.48f

    init {
        viewModelScope.launch {
            val savedBest = repository.bestScoreFlow.first()
            val savedRemaining = repository.remainingPlayMillisFlow.first()
            cooldownEndEpochMillis = repository.cooldownEndEpochMillisFlow.first()

            _uiState.update {
                it.copy(
                    bestScore = savedBest,
                    remainingPlayMillis = savedRemaining
                )
            }
            refreshTimerState()
        }
    }

    override fun onScreenShow(screen: SimpleLightScreen<Unit>) {
        super.onScreenShow(screen)
        refreshTimerState()
    }

    override fun onScreenHide(screen: SimpleLightScreen<Unit>) {
        super.onScreenHide(screen)
        if (_uiState.value.status == GameState.PLAYING) {
            stopPlayTimerAndPersist()
            _uiState.update { it.copy(status = GameState.READY) }
        } else {
            persistTimerNow()
        }
    }

    fun refreshTimerState() {
        val now = System.currentTimeMillis()
        if (cooldownEndEpochMillis > 0L) {
            val left = cooldownEndEpochMillis - now
            if (left > 0L) {
                _uiState.update {
                    it.copy(
                        remainingPlayMillis = 0L,
                        cooldownRemainingMillis = left
                    )
                }
                startCooldownTicker()
            } else {
                cooldownEndEpochMillis = 0L
                cooldownTickerJob?.cancel()
                _uiState.update {
                    it.copy(
                        remainingPlayMillis = MAX_PLAY_MILLIS,
                        cooldownRemainingMillis = 0L
                    )
                }
                persistTimerNow()
            }
        } else {
            cooldownTickerJob?.cancel()
            _uiState.update { it.copy(cooldownRemainingMillis = 0L) }
        }
    }

    private fun startCooldownTicker() {
        if (cooldownTickerJob?.isActive == true) return
        cooldownTickerJob = viewModelScope.launch {
            while (cooldownEndEpochMillis > 0L) {
                delay(15_000L)
                refreshTimerState()
            }
        }
    }

    private fun startPlayTimer() {
        playTimerJob?.cancel()
        playTimerJob = viewModelScope.launch {
            var lastTick = System.currentTimeMillis()
            var unsavedElapsed = 0L

            while (_uiState.value.status == GameState.PLAYING) {
                delay(1_000L)
                if (_uiState.value.status != GameState.PLAYING) break

                val now = System.currentTimeMillis()
                val delta = (now - lastTick).coerceAtLeast(0L)
                lastTick = now
                unsavedElapsed += delta

                val updatedRemaining = (_uiState.value.remainingPlayMillis - delta).coerceAtLeast(0L)
                if (updatedRemaining == 0L) {
                    cooldownEndEpochMillis = now + COOLDOWN_MILLIS
                    _uiState.update {
                        it.copy(
                            remainingPlayMillis = 0L,
                            cooldownRemainingMillis = COOLDOWN_MILLIS,
                            status = GameState.READY
                        )
                    }
                    persistTimerNow()
                    startCooldownTicker()
                    break
                } else {
                    _uiState.update { it.copy(remainingPlayMillis = updatedRemaining) }
                    if (unsavedElapsed >= 5_000L) {
                        unsavedElapsed = 0L
                        persistTimerNow()
                    }
                }
            }
        }
    }

    private fun stopPlayTimerAndPersist() {
        playTimerJob?.cancel()
        persistTimerNow()
    }

    private fun persistTimerNow() {
        val rem = _uiState.value.remainingPlayMillis
        val cdEnd = cooldownEndEpochMillis
        viewModelScope.launch {
            repository.saveTimerState(rem, cdEnd)
        }
    }

    private fun difficultyFor(score: Int): Float = (score / 40f).coerceIn(0f, 1f)
    private fun gapHeightFor(score: Int): Float = lerp(0.32f, 0.22f, difficultyFor(score))
    private fun pipeSpeedFor(score: Int): Float = lerp(0.38f, 0.52f, difficultyFor(score))
    private fun spawnThresholdFor(score: Int): Float = lerp(0.44f, 0.54f, difficultyFor(score))
    private fun lerp(start: Float, end: Float, t: Float): Float = start + (end - start) * t

    fun onTap() {
        if (_uiState.value.status != GameState.PLAYING) return
        velocityY = flapImpulse
        _uiState.update { it.copy(birdRotation = -26f) }
    }

    fun startNewGame() {
        refreshTimerState()
        if (_uiState.value.isInCooldown || _uiState.value.remainingPlayMillis <= 0L) return

        lastGapY = 0.48f
        velocityY = flapImpulse
        val initialGap = gapHeightFor(0)

        _uiState.update {
            it.copy(
                status = GameState.PLAYING,
                score = 0,
                birdY = 0.45f,
                birdRotation = -26f,
                gapHeight = initialGap,
                groundY = groundY,
                pipes = listOf(Pipe(x = 1.15f, gapCenterY = nextGapY(0)))
            )
        }
        startPlayTimer()
    }

    fun updatePhysics(dtSeconds: Float) {
        val state = _uiState.value
        if (state.status != GameState.PLAYING) return
        val dt = dtSeconds.coerceAtMost(0.05f)

        velocityY = (velocityY + gravity * dt).coerceAtMost(maxFallSpeed)
        val nextBirdY = state.birdY + velocityY * dt
        val nextRotation = (velocityY * 32f).coerceIn(-26f, 55f)

        if (nextBirdY + birdRadius >= groundY || nextBirdY - birdRadius <= 0.02f) {
            stopPlayTimerAndPersist()
            _uiState.update {
                it.copy(
                    birdY = nextBirdY,
                    birdRotation = nextRotation,
                    status = GameState.GAME_OVER
                )
            }
            return
        }

        val currentPipes = state.pipes.toMutableList()
        if (currentPipes.isEmpty() || currentPipes.last().x < spawnThresholdFor(state.score)) {
            currentPipes.add(Pipe(x = 1.15f, gapCenterY = nextGapY(state.score)))
        }

        val speed = pipeSpeedFor(state.score)
        val currentGap = gapHeightFor(state.score)
        val halfGap = currentGap * 0.5f
        var newScore = state.score

        val updatedPipes = ArrayList<Pipe>(currentPipes.size)
        for (pipe in currentPipes) {
            val newX = pipe.x - speed * dt
            if (newX + pipeWidth < -0.1f) continue

            val nowPassed = pipe.passed || (newX + pipeWidth * 0.5f < birdX)
            if (nowPassed && !pipe.passed) {
                newScore += 1
            }

            updatedPipes.add(pipe.copy(x = newX, passed = nowPassed))

            val inPipeX = (birdX + birdRadius > newX) && (birdX - birdRadius < newX + pipeWidth)
            val gapTop = pipe.gapCenterY - halfGap
            val gapBottom = pipe.gapCenterY + halfGap
            if (inPipeX && (nextBirdY - birdRadius < gapTop || nextBirdY + birdRadius > gapBottom)) {
                val newBest = max(state.bestScore, newScore)
                if (newBest > state.bestScore) {
                    viewModelScope.launch { repository.saveBestScore(newBest) }
                }
                stopPlayTimerAndPersist()
                _uiState.update {
                    it.copy(
                        birdY = nextBirdY,
                        birdRotation = nextRotation,
                        pipes = updatedPipes,
                        score = newScore,
                        bestScore = newBest,
                        status = GameState.GAME_OVER
                    )
                }
                return
            }
        }

        val newBest = max(state.bestScore, newScore)
        if (newBest > state.bestScore) {
            viewModelScope.launch { repository.saveBestScore(newBest) }
        }

        _uiState.update {
            it.copy(
                birdY = nextBirdY,
                birdRotation = nextRotation,
                pipes = updatedPipes,
                score = newScore,
                bestScore = newBest,
                gapHeight = gapHeightFor(newScore)
            )
        }
    }

    private fun nextGapY(currentScore: Int): Float {
        val minY = 0.24f
        val maxY = 0.72f
        val minStep = lerp(0.10f, 0.24f, difficultyFor(currentScore))

        var candidate = Random.nextFloat() * (maxY - minY) + minY
        if (abs(candidate - lastGapY) < minStep) {
            candidate = if (lastGapY < 0.48f) {
                (lastGapY + minStep).coerceAtMost(maxY)
            } else {
                (lastGapY - minStep).coerceAtLeast(minY)
            }
        }
        lastGapY = candidate
        return candidate
    }

    override fun onCleared() {
        playTimerJob?.cancel()
        cooldownTickerJob?.cancel()
        super.onCleared()
    }
}