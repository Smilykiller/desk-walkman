package com.walkman.offline.audio

import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class EqPreset(
    val name: String,
    val bandLevelsMb: List<Int>,
    val bassBoostStrength: Int
)

data class EqState(
    val enabled: Boolean = true,
    val bandCenterHz: List<Int> = listOf(60, 230, 910, 3600, 14000),
    val minLevelMb: Int = -1500,
    val maxLevelMb: Int = 1500,
    val bandLevelsMb: List<Int> = listOf(200, 100, 0, 150, 250),
    val bassBoostStrength: Int = 250,
    val presetIndex: Int = 1,
    val attachedSessionId: Int = 0,
    val equalizerAvailable: Boolean = false,
    val bassBoostAvailable: Boolean = false
)

class EqualizerController {

    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null
    private var currentSessionId: Int = 0

    private val _eqState = MutableStateFlow(EqState())
    val eqState: StateFlow<EqState> = _eqState.asStateFlow()

    val presets: List<EqPreset> = listOf(
        EqPreset("Flat", listOf(0, 0, 0, 0, 0), 0),
        EqPreset("Walkman Warm", listOf(250, 150, 0, 150, 300), 300),
        EqPreset("Bass Heavy", listOf(550, 350, 50, 100, 200), 700),
        EqPreset("Vocal Clarity", listOf(-150, 0, 350, 450, 200), 100),
        EqPreset("Rock", listOf(400, 200, -100, 300, 450), 350),
        EqPreset("Electronic", listOf(450, 250, 50, 250, 500), 550)
    )

    fun attachToSession(
        audioSessionId: Int,
        enabled: Boolean,
        bandLevelsMb: List<Int>,
        bassBoostStrength: Int,
        presetIndex: Int
    ) {
        if (audioSessionId == 0) return
        if (audioSessionId == currentSessionId) {
            applyConfig(enabled, bandLevelsMb, bassBoostStrength, presetIndex)
            return
        }

        release()
        currentSessionId = audioSessionId

        equalizer = runCatching { Equalizer(0, audioSessionId) }.getOrNull()
        bassBoost = runCatching { BassBoost(0, audioSessionId) }.getOrNull()
        runCatching {
            val eq = equalizer ?: return@runCatching
            val bandCount = eq.numberOfBands.toInt()
            require(bandCount in 1..32)
            val range = eq.bandLevelRange
            val minMb = range[0].toInt()
            val maxMb = range[1].toInt()
            val centers = (0 until bandCount).map { idx ->
                eq.getCenterFreq(idx.toShort()) / 1000
            }

            _eqState.value = _eqState.value.copy(
                bandCenterHz = centers,
                minLevelMb = minMb,
                maxLevelMb = maxMb,
                attachedSessionId = audioSessionId
            )

        }.onFailure { err ->
            Log.w(TAG, "AudioFX attach failed for session $audioSessionId: ${err.message}")
            runCatching { equalizer?.release() }
            equalizer = null
        }
        _eqState.value = _eqState.value.copy(attachedSessionId=audioSessionId,
            equalizerAvailable=equalizer!=null,bassBoostAvailable=bassBoost!=null)
        applyConfig(enabled, bandLevelsMb, bassBoostStrength, presetIndex)
    }

    fun applyConfig(
        enabled: Boolean,
        bandLevelsMb: List<Int>,
        bassBoostStrength: Int,
        presetIndex: Int
    ) {
        val eq = equalizer
        val bb = bassBoost
        val minMb = _eqState.value.minLevelMb
        val maxMb = _eqState.value.maxLevelMb

        val normalizedBands = if (eq != null) {
            val bandCount = runCatching { eq.numberOfBands.toInt() }.getOrDefault(0)
            (0 until bandCount).map { idx ->
                val raw = bandLevelsMb.getOrElse(idx) { 0 }
                raw.coerceIn(minMb, maxMb)
            }
        } else {
            bandLevelsMb
        }

        runCatching {
            eq?.let {
                it.enabled = enabled
                normalizedBands.forEachIndexed { idx, level ->
                    it.setBandLevel(idx.toShort(), level.toShort())
                }
            }
        }.onFailure { err -> Log.w(TAG, "Equalizer apply failed: ${err.message}") }
        runCatching {
            bb?.let {
                val clamped = bassBoostStrength.coerceIn(0, 1000)
                it.enabled = enabled && clamped > 0
                if (it.strengthSupported) {
                    it.setStrength(clamped.toShort())
                }
            }
        }.onFailure { err ->
            Log.w(TAG, "AudioFX apply failed: ${err.message}")
        }

        _eqState.value = _eqState.value.copy(
            enabled = enabled,
            bandLevelsMb = normalizedBands,
            bassBoostStrength = bassBoostStrength.coerceIn(0, 1000),
            presetIndex = presetIndex
        )
    }

    fun release() {
        runCatching { equalizer?.release() }
        runCatching { bassBoost?.release() }
        equalizer = null
        bassBoost = null
        currentSessionId = 0
        _eqState.value = _eqState.value.copy(attachedSessionId = 0,equalizerAvailable=false,bassBoostAvailable=false)
    }

    companion object {
        private const val TAG = "EqualizerController"
    }
}
