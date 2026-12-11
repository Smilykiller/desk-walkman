package com.walkman.offline.audio

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import com.walkman.offline.data.AudioTrack
import com.walkman.offline.data.SmartTempoMode
import com.walkman.offline.data.TempoTier
import com.walkman.offline.data.TempoTierClassifier
import com.walkman.offline.data.WalkmanPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.withContext
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.random.Random

data class TempoAnalysisResult(
    val energyScore: Float, // 0.0 (Calm) .. 1.0 (Peak)
    val estimatedBpm: Int,
    val tier: TempoTier
)

object TempoAnalyzer {

    /**
     * Pure JVM-testable DSP estimator from mono/interleaved 16-bit PCM samples.
     * Computes RMS energy, onset transient density (BPM proxy), and zero-crossing rate.
     */
    fun analyzePcmFrameStats(samples: ShortArray, sampleRate: Int, channels: Int = 1): TempoAnalysisResult {
        if (samples.isEmpty() || sampleRate <= 0) {
            return TempoAnalysisResult(0.45f, 96, TempoTier.GROOVE)
        }

        val ch = channels.coerceAtLeast(1)
        val monoCount = samples.size / ch
        if (monoCount < 256) {
            return TempoAnalysisResult(0.45f, 96, TempoTier.GROOVE)
        }

        val windowSize = (sampleRate / 20).coerceAtLeast(256) // 50ms energy windows
        val windowEnergies = ArrayList<Double>(monoCount / windowSize + 1)

        var totalSq = 0.0
        var zeroCrossings = 0
        var prevSign = 0

        var windowSq = 0.0
        var windowCount = 0

        for (i in 0 until monoCount) {
            val s = samples[i * ch].toDouble() / 32768.0
            totalSq += s * s
            windowSq += s * s
            windowCount++

            val sign = if (s >= 0.0) 1 else -1
            if (prevSign != 0 && sign != prevSign) zeroCrossings++
            prevSign = sign

            if (windowCount == windowSize) {
                windowEnergies.add(sqrt(windowSq / windowCount))
                windowSq = 0.0
                windowCount = 0
            }
        }

        val globalRms = sqrt(totalSq / monoCount)
        val zcrPerSec = zeroCrossings.toDouble() / (monoCount.toDouble() / sampleRate.toDouble())

        // Count strong positive energy jumps (transient beats)
        var onsets = 0
        val avgWindow = windowEnergies.average().coerceAtLeast(0.005)
        var lastOnsetIdx = -4
        for (i in 1 until windowEnergies.size) {
            val delta = windowEnergies[i] - windowEnergies[i - 1]
            if (delta > avgWindow * 0.42 && (i - lastOnsetIdx) >= 4) {
                onsets++
                lastOnsetIdx = i
            }
        }

        val durationSec = monoCount.toDouble() / sampleRate.toDouble()
        val rawBpm = ((onsets / durationSec) * 60.0).toInt().coerceIn(62, 178)

        val rmsNorm = (globalRms / 0.32).coerceIn(0.0, 1.0)
        val bpmNorm = ((rawBpm - 62) / 116.0).coerceIn(0.0, 1.0)
        val brightnessNorm = (zcrPerSec / 3200.0).coerceIn(0.0, 1.0)

        val energy = (0.48 * rmsNorm + 0.37 * bpmNorm + 0.15 * brightnessNorm).toFloat().coerceIn(0.02f, 0.99f)
        return TempoAnalysisResult(
            energyScore = energy,
            estimatedBpm = rawBpm,
            tier = TempoTierClassifier.classify(energy)
        )
    }

    suspend fun analyzeTrack(
        context: Context,
        track: AudioTrack,
        preferences: WalkmanPreferences
    ): TempoAnalysisResult = withContext(Dispatchers.IO) {
        val cacheKey = "${track.uri}|${track.sizeBytes}|${track.lastModifiedSec}"
        preferences.getCachedTempo(cacheKey)?.let { cached ->
            return@withContext TempoAnalysisResult(
                energyScore = cached.energyScore,
                estimatedBpm = cached.estimatedBpm,
                tier = TempoTierClassifier.classify(cached.energyScore)
            )
        }

        val analysisContext=coroutineContext
        val decoded = decodeSampledPcm(context, track) { analysisContext.ensureActive() }
        val result = if (decoded != null) {
            analyzePcmFrameStats(decoded.samples, decoded.sampleRate, decoded.channels)
        } else {
            fallbackHeuristic(track)
        }

        if(decoded!=null) preferences.putCachedTempo(cacheKey, result.energyScore, result.estimatedBpm)
        result
    }

    /**
     * Arranges tracks along the selected tempo arc while adding fresh per-run jitter
     * and intra-tier shuffling so repeated Smart Tempo builds don't replay the exact same order.
     */
    fun sortSmartTempoQueue(
        tracks: List<AudioTrack>,
        mode: SmartTempoMode,
        random: Random = Random.Default
    ): List<AudioTrack> {
        val n = tracks.size
        if (n <= 1) return tracks

        val indices = IntArray(n) { it }
        for (i in n - 1 downTo 1) {
            val j = random.nextInt(i + 1)
            val tmp = indices[i]
            indices[i] = indices[j]
            indices[j] = tmp
        }
        val scores = FloatArray(n) { idx ->
            val base = tracks[idx].energyScore ?: 0.5f
            val jitter = (random.nextFloat() * 0.24f) - 0.12f
            (base + jitter).coerceIn(0f, 1f)
        }
        val sortedIdx = indices.sortedBy { scores[it] }.toIntArray()

        val bandSize = (n / 3).coerceAtLeast(1)
        var start = 0
        while (start < n) {
            val end = minOf(start + bandSize, n)
            for (i in end - 1 downTo start + 1) {
                val j = start + random.nextInt(i - start + 1)
                val tmp = sortedIdx[i]
                sortedIdx[i] = sortedIdx[j]
                sortedIdx[j] = tmp
            }
            start = end
        }

        val out = ArrayList<AudioTrack>(n)
        when (mode) {
            SmartTempoMode.CALM_TO_ENERGETIC -> {
                for (i in 0 until n) out.add(tracks[sortedIdx[i]])
            }
            SmartTempoMode.ENERGETIC_TO_CALM -> {
                for (i in n - 1 downTo 0) out.add(tracks[sortedIdx[i]])
            }
            SmartTempoMode.WAVE -> {
                var i = 0
                while (i < n) {
                    out.add(tracks[sortedIdx[i]])
                    i += 2
                }
                var rev = if (n % 2 == 0) n - 1 else n - 2
                while (rev >= 1) {
                    out.add(tracks[sortedIdx[rev]])
                    rev -= 2
                }
            }
        }
        return out
    }

    private data class DecodedPcm(val samples: ShortArray, val sampleRate: Int, val channels: Int)

    private fun decodeSampledPcm(context: Context, track: AudioTrack, checkCancelled: () -> Unit): DecodedPcm? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        return try {
            extractor.setDataSource(context, track.uri, null)
            var audioTrackIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    format = f
                    break
                }
            }
            if (audioTrackIndex < 0 || format == null) return null

            extractor.selectTrack(audioTrackIndex)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
            val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                format.getLong(MediaFormat.KEY_DURATION)
            } else {
                track.durationMs * 1000L
            }
            // Seek to ~35% into the track to sample representative groove/chorus
            if (durationUs > 15_000_000L) {
                extractor.seekTo((durationUs * 0.35).toLong(), MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            }

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            } else {
                2
            }

            val maxSamples = (sampleRate * channels * 4).coerceAtMost(384_000) // ~4 seconds sampled PCM
            val collected = ShortArray(maxSamples)
            var collectedCount = 0
            var pcmEncoding=android.media.AudioFormat.ENCODING_PCM_16BIT
            val deadline=android.os.SystemClock.elapsedRealtime()+8_000

            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var iterations = 0

            while (!outputDone && collectedCount < maxSamples && iterations < 600) {
                checkCancelled()
                if(android.os.SystemClock.elapsedRealtime()>deadline) break
                iterations++
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(5_000)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        val sampleSize = if (inBuf != null) extractor.readSampleData(inBuf, 0) else -1
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(bufferInfo, 5_000)
                if(outIdx==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val output=codec.outputFormat
                    sampleRate=output.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels=output.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    pcmEncoding=if(output.containsKey(MediaFormat.KEY_PCM_ENCODING)) output.getInteger(MediaFormat.KEY_PCM_ENCODING) else android.media.AudioFormat.ENCODING_PCM_16BIT
                    if(sampleRate !in 8_000..384_000 || channels !in 1..8 || pcmEncoding !in listOf(android.media.AudioFormat.ENCODING_PCM_16BIT,android.media.AudioFormat.ENCODING_PCM_FLOAT)) return null
                    collectedCount=0
                }
                if (outIdx >= 0) {
                    val outBuf = codec.getOutputBuffer(outIdx)
                    if (outBuf != null && bufferInfo.size > 0) {
                        outBuf.position(bufferInfo.offset)
                        outBuf.limit(bufferInfo.offset + bufferInfo.size)
                        outBuf.order(ByteOrder.LITTLE_ENDIAN)
                        if(pcmEncoding==android.media.AudioFormat.ENCODING_PCM_FLOAT) {
                            while(outBuf.remaining()>=4 && collectedCount<maxSamples) {
                                val f=outBuf.float
                                collected[collectedCount++]=((if(f.isFinite()) f.coerceIn(-1f,1f) else 0f)*32767).toInt().toShort()
                            }
                        } else {
                            val shorts=outBuf.asShortBuffer()
                            val n=minOf(shorts.remaining(),maxSamples-collectedCount)
                            shorts.get(collected,collectedCount,n);collectedCount+=n
                        }
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputDone = true
                    }
                }
            }

            if (collectedCount < 1024) null else DecodedPcm(collected.copyOf(collectedCount), sampleRate, channels)
        } catch (e: CancellationException) { throw e
        } catch (_: Exception) {
            null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun fallbackHeuristic(track: AudioTrack): TempoAnalysisResult {
        val titleLower = "${track.title} ${track.album}".lowercase()
        val base = when {
            listOf("ambient", "chill", "lullaby", "piano", "acoustic", "sleep", "slow").any { it in titleLower } -> 0.24f
            listOf("rock", "metal", "edm", "dance", "remix", "fast", "run", "power").any { it in titleLower } -> 0.82f
            else -> {
                val hashOffset = (abs(track.title.hashCode()) % 50) / 100f
                (0.28f + hashOffset).coerceIn(0.25f, 0.78f)
            }
        }
        val bpm = (68 + (base * 95)).toInt()
        return TempoAnalysisResult(base, bpm, TempoTierClassifier.classify(base))
    }
}
