package com.walkman.offline.audio

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

data class VisualizerSnapshot(
    val bars: List<Float> = List(12) { 0f },
    val leftVu: Float = 0f,
    val rightVu: Float = 0f
)

enum class DeckVisualMode(val label: String) {
    ARTWORK("Cover"),
    SPECTRUM("Bars"),
    VU_METER("VU")
}

/**
 * Zero-permission, battery-safe PCM audio analyzer plugged into ExoPlayer's TeeAudioProcessor.
 * Does zero work (instant early return) whenever the Deck visualizer UI is hidden, paused,
 * or the screen is off.
 */
@UnstableApi
object WalkmanVisualizerBridge {

    const val BAR_COUNT = 12
    private val ZERO_SNAPSHOT = VisualizerSnapshot()

    @Volatile
    var isUiConsumerActive: Boolean = false
        private set

    @Volatile
    private var sampleRateHz: Int = 44100

    @Volatile
    private var channelCount: Int = 2

    @Volatile
    private var pcmEncoding: Int = C.ENCODING_PCM_16BIT

    @Volatile
    private var lastEmitMs: Long = 0L

    private const val MAX_SAMPLE_N = 16_384
    private val BAND_FREQS = floatArrayOf(60f, 120f, 220f, 380f, 650f, 1000f, 1600f, 2500f, 4000f, 6400f, 9600f, 13000f)

    private val smoothedBars = FloatArray(BAR_COUNT)
    private var smoothedLeft = 0f
    private var smoothedRight = 0f
    private val pcmScratch = FloatArray(MAX_SAMPLE_N)
    @Volatile private var consumerGeneration=0L
    private var bufferGeneration=-1L
    private var accumulated=0
    private var accumulatedLeft=0.0
    private var accumulatedRight=0.0

    @Volatile
    private var cachedCoeffRateHz = -1f
    @Volatile
    private var cachedCoeffN = -1
    private val cachedCoeffs = DoubleArray(BAR_COUNT)

    private val _snapshot = MutableStateFlow(ZERO_SNAPSHOT)
    val snapshot: StateFlow<VisualizerSnapshot> = _snapshot.asStateFlow()

    fun setUiActive(active: Boolean) {
        isUiConsumerActive = active
        consumerGeneration++
        if (!active) {
            _snapshot.value = ZERO_SNAPSHOT
        }
    }

    val audioBufferSink = object : TeeAudioProcessor.AudioBufferSink {
        override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
            WalkmanVisualizerBridge.sampleRateHz = sampleRateHz.coerceAtLeast(8000)
            WalkmanVisualizerBridge.channelCount = channelCount.coerceAtLeast(1)
            WalkmanVisualizerBridge.pcmEncoding = encoding
            accumulated=0;accumulatedLeft=0.0;accumulatedRight=0.0
        }

        override fun handleBuffer(buffer: ByteBuffer) {
            if(!isUiConsumerActive) return
            val generation=consumerGeneration
            if(bufferGeneration!=generation) {
                bufferGeneration=generation;accumulated=0;accumulatedLeft=0.0;accumulatedRight=0.0
                smoothedBars.fill(0f);smoothedLeft=0f;smoothedRight=0f
            }
            val bytes=when(pcmEncoding) { C.ENCODING_PCM_8BIT->1;C.ENCODING_PCM_16BIT->2;C.ENCODING_PCM_24BIT->3;C.ENCODING_PCM_32BIT,C.ENCODING_PCM_FLOAT->4;else->return }
            val channels=channelCount.coerceAtLeast(1)
            val input=buffer.asReadOnlyBuffer().order(ByteOrder.LITTLE_ENDIAN)
            val frameBytes=channels*bytes
            val window=(sampleRateHz/25).coerceIn(256,MAX_SAMPLE_N)
            var base=input.position()
            while(base+frameBytes<=input.limit()) {
                val left=readNormalizedPcmSample(input,base,pcmEncoding)
                val right=if(channels>=2)readNormalizedPcmSample(input,base+bytes,pcmEncoding)else left
                pcmScratch[accumulated++]=(left+right)*0.5f
                accumulatedLeft+=(left*left).toDouble();accumulatedRight+=(right*right).toDouble()
                base+=frameBytes
                if(accumulated==window) {
                    val now=System.nanoTime()/1_000_000
                    if(now-lastEmitMs>=62 && isUiConsumerActive && generation==consumerGeneration) {
                        lastEmitMs=now
                        val next=computeSpectrumFromPcm(pcmScratch,accumulatedLeft,accumulatedRight,window)
                        if(isUiConsumerActive && generation==consumerGeneration) _snapshot.value=next
                    }
                    accumulated=0;accumulatedLeft=0.0;accumulatedRight=0.0
                }
            }
        }
    }

    private fun readNormalizedPcmSample(buf: ByteBuffer, offset: Int, encoding: Int): Float {
        return when (encoding) {
            C.ENCODING_PCM_16BIT -> buf.getShort(offset) / 32768f
            C.ENCODING_PCM_24BIT -> {
                val b0 = buf.get(offset).toInt() and 0xFF
                val b1 = buf.get(offset + 1).toInt() and 0xFF
                val b2 = buf.get(offset + 2).toInt() // sign-preserving high byte
                ((b2 shl 16) or (b1 shl 8) or b0) / 8388608f
            }
            C.ENCODING_PCM_32BIT -> buf.getInt(offset) / 2147483648f
            C.ENCODING_PCM_FLOAT -> buf.getFloat(offset).let { if(it.isFinite())it.coerceIn(-1f,1f)else 0f }
            C.ENCODING_PCM_8BIT -> ((buf.get(offset).toInt() and 0xFF) - 128) / 128f
            else -> 0f
        }
    }

    private fun ensureCoeffs(effectiveRate: Float, n: Int): DoubleArray {
        if (cachedCoeffRateHz == effectiveRate && cachedCoeffN == n) {
            return cachedCoeffs
        }
        val nHalf = (n / 2f).coerceAtLeast(1f)
        for (b in 0 until BAR_COUNT) {
            val k = ((BAND_FREQS[b] * n) / effectiveRate).coerceIn(1f, nHalf)
            val omega = (2.0 * Math.PI * k / n)
            cachedCoeffs[b] = 2.0 * cos(omega)
        }
        cachedCoeffRateHz = effectiveRate
        cachedCoeffN = n
        return cachedCoeffs
    }

    /** Pure JVM-testable Goertzel-band spectrum & VU calculator with cached coefficients. */
    fun computeSpectrumFromPcm(
        monoSamples: FloatArray,
        leftSqSum: Double,
        rightSqSum: Double,
        count: Int
    ): VisualizerSnapshot {
        if (count <= 0 || monoSamples.isEmpty()) return ZERO_SNAPSHOT
        val rawLeft = (sqrt(leftSqSum / count) * 2.4).toFloat().coerceIn(0f, 1f)
        val rawRight = (sqrt(rightSqSum / count) * 2.4).toFloat().coerceIn(0f, 1f)
        smoothedLeft = smoothedLeft * 0.45f + rawLeft * 0.55f
        smoothedRight = smoothedRight * 0.45f + rawRight * 0.55f

        val effectiveRate = sampleRateHz.toFloat().coerceAtLeast(8000f)
        val n = monoSamples.size.coerceAtMost(count)
        val coeffs = ensureCoeffs(effectiveRate, n)
        val barsOut = ArrayList<Float>(BAR_COUNT)

        for (b in 0 until BAR_COUNT) {
            val coeff = coeffs[b]
            var q0 = 0.0
            var q1 = 0.0
            var q2 = 0.0
            for (i in 0 until n) {
                q0 = coeff * q1 - q2 + monoSamples[i]
                q2 = q1
                q1 = q0
            }
            val magSq = (q1 * q1 + q2 * q2 - q1 * q2 * coeff).coerceAtLeast(0.0)
            val normalized = (sqrt(magSq) / (n * 0.14)).toFloat().coerceIn(0f, 1f)
            val prev = smoothedBars[b]
            val decayed = if (normalized > prev) normalized else (prev * 0.78f + normalized * 0.22f)
            smoothedBars[b] = decayed
            barsOut.add(decayed)
        }
        return VisualizerSnapshot(bars = barsOut, leftVu = smoothedLeft, rightVu = smoothedRight)
    }
}
