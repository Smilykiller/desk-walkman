package com.walkman.offline.audio

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.ParserException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput
import kotlin.math.abs

/**
 * Custom Media3 Extractor for uncompressed Studio AIFF / AIF / AIFF-C files (8/16/24/32-bit & fl32 PCM).
 * Normalizes Big-Endian AIFF PCM samples to Little-Endian PCM in-place so Android AudioTrack, EQ,
 * and Visualizer work identically without device-specific big-endian sink quirks.
 */
@UnstableApi
class AiffExtractor : Extractor {

    private lateinit var output: ExtractorOutput
    private lateinit var trackOutput: TrackOutput

    private var channels: Int = 2
    private var sampleRateHz: Int = 44_100
    private var bitsPerSample: Int = 16
    private var pcmEncoding: Int = C.ENCODING_PCM_16BIT
    private var frameSizeBytes: Int = 4
    private var bigEndian: Boolean = true
    private var eightBitSignedToUnsigned: Boolean = false

    private var dataStartPos: Long = -1L
    private var dataEndPos: Long = -1L
    private var hasComm: Boolean = false
    private var hasSsnd: Boolean = false
    private var emittedFormat: Boolean = false

    private val scratch = ByteArray(4096)
    private val parsable = ParsableByteArray(scratch)

    override fun sniff(input: ExtractorInput): Boolean {
        val hdr = ByteArray(12)
        input.peekFully(hdr, 0, 12)
        val isForm = hdr[0] == 'F'.code.toByte() && hdr[1] == 'O'.code.toByte() &&
            hdr[2] == 'R'.code.toByte() && hdr[3] == 'M'.code.toByte()
        if (!isForm) return false
        val isAiff = hdr[8] == 'A'.code.toByte() && hdr[9] == 'I'.code.toByte() &&
            hdr[10] == 'F'.code.toByte() && (hdr[11] == 'F'.code.toByte() || hdr[11] == 'C'.code.toByte())
        return isAiff
    }

    override fun init(output: ExtractorOutput) {
        this.output = output
        this.trackOutput = output.track(0, C.TRACK_TYPE_AUDIO)
    }

    override fun seek(position: Long, timeUs: Long) {
        if (!emittedFormat) {
            hasComm = false
            hasSsnd = false
            dataStartPos = -1L
            dataEndPos = -1L
        }
    }

    override fun release() = Unit

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        if (!emittedFormat) {
            return readHeaders(input, seekPosition)
        }

        val curPos = input.position
        val remaining = (dataEndPos - curPos).coerceAtLeast(0L)
        if (remaining == 0L) {
            return Extractor.RESULT_END_OF_INPUT
        }

        val maxAlignedRead = ((scratch.size / frameSizeBytes).coerceAtLeast(1)) * frameSizeBytes
        val toRead = minOf(remaining, maxAlignedRead.toLong()).toInt()
        val alignedToRead = ((toRead / frameSizeBytes) * frameSizeBytes).takeIf { it > 0 } ?: toRead
        if (alignedToRead % frameSizeBytes != 0) throw ParserException.createForMalformedContainer("Truncated AIFF PCM frame", null)
        val bytesRead = alignedToRead
        input.readFully(scratch, 0, bytesRead)
        if (bytesRead == C.RESULT_END_OF_INPUT) {
            return Extractor.RESULT_END_OF_INPUT
        }

        if (eightBitSignedToUnsigned) {
            biasSigned8ToUnsignedInPlace(scratch, bytesRead)
        } else if (bigEndian && bitsPerSample > 8) {
            convertBigEndianPcmToLittleEndianInPlace(scratch, bytesRead, bitsPerSample / 8)
        }

        parsable.reset(scratch, bytesRead)
        trackOutput.sampleData(parsable, bytesRead)

        val offsetFrames = (curPos - dataStartPos).coerceAtLeast(0L) / frameSizeBytes
        val timeUs = (offsetFrames * C.MICROS_PER_SECOND) / sampleRateHz
        trackOutput.sampleMetadata(timeUs, C.BUFFER_FLAG_KEY_FRAME, bytesRead, 0, null)
        return Extractor.RESULT_CONTINUE
    }

    private fun readHeaders(input: ExtractorInput, seekPosition: PositionHolder): Int {
        if (input.position == 0L) {
            val formHdr = ByteArray(12)
            input.readFully(formHdr, 0, 12)
        }

        val chunkHdr = ByteArray(8)
        while (!(hasComm && hasSsnd)) {
            if (!input.readFully(chunkHdr, 0, 8, /* allowEndOfInput= */ true)) {
                throw ParserException.createForMalformedContainer("Incomplete AIFF header", null)
            }
            val chunkId = String(chunkHdr, 0, 4, Charsets.US_ASCII)
            val chunkSize = ((chunkHdr[4].toLong() and 0xFF) shl 24) or
                ((chunkHdr[5].toLong() and 0xFF) shl 16) or
                ((chunkHdr[6].toLong() and 0xFF) shl 8) or
                (chunkHdr[7].toLong() and 0xFF)

            if (chunkSize > Int.MAX_VALUE - 1L || (input.length != C.LENGTH_UNSET.toLong() && chunkSize > input.length - input.position)) {
                throw ParserException.createForMalformedContainer("Invalid AIFF chunk size", null)
            }

            when (chunkId) {
                "COMM" -> {
                    if (chunkSize < 18L) throw ParserException.createForMalformedContainer("AIFF COMM is too short", null)
                    val readLen = minOf(chunkSize, 64L).toInt()
                    val comm = ByteArray(readLen)
                    input.readFully(comm, 0, readLen)
                    if (chunkSize > readLen) input.skipFully((chunkSize - readLen).toInt())

                    channels = (((comm[0].toInt() and 0xFF) shl 8) or (comm[1].toInt() and 0xFF))
                    if (channels !in 1..8) throw ParserException.createForUnsupportedContainerFeature("Unsupported AIFF channel count")
                    bitsPerSample = (((comm[6].toInt() and 0xFF) shl 8) or (comm[7].toInt() and 0xFF))
                    if (bitsPerSample !in listOf(8,16,24,32)) throw ParserException.createForUnsupportedContainerFeature("Unsupported AIFF bit depth")
                    sampleRateHz = parseIeee80ExtendedSampleRate(comm, 8)
                    if (sampleRateHz !in 8_000..384_000) throw ParserException.createForUnsupportedContainerFeature("Unsupported AIFF sample rate")

                    var isFloat = false
                    bigEndian = true
                    if (readLen >= 22) {
                        val comp = String(comm, 18, 4, Charsets.US_ASCII)
                        when (comp) {
                            "NONE" -> bigEndian = true
                            "sowt" -> bigEndian = false
                            "fl32", "FL32" -> {
                                isFloat = true
                                bigEndian = comp == "FL32" || comp == "fl32"
                                bitsPerSample = 32
                            }
                            else -> throw ParserException.createForUnsupportedContainerFeature(
                                "Unsupported AIFF-C compression: $comp"
                            )
                        }
                    }

                    eightBitSignedToUnsigned = bitsPerSample == 8
                    val bytesPerSample = (bitsPerSample / 8).coerceIn(1, 4)
                    frameSizeBytes = channels * bytesPerSample
                    pcmEncoding = when {
                        isFloat -> C.ENCODING_PCM_FLOAT
                        bitsPerSample <= 8 -> C.ENCODING_PCM_8BIT
                        bitsPerSample <= 16 -> C.ENCODING_PCM_16BIT
                        bitsPerSample <= 24 -> C.ENCODING_PCM_24BIT
                        else -> C.ENCODING_PCM_32BIT
                    }
                    hasComm = true
                    if (chunkSize % 2L == 1L) input.skipFully(1)
                }

                "SSND" -> {
                    if (chunkSize < 8L) throw ParserException.createForMalformedContainer("AIFF SSND is too short", null)
                    val ssnd = ByteArray(8)
                    input.readFully(ssnd, 0, 8)
                    val offset = ((ssnd[0].toLong() and 0xFF) shl 24) or
                        ((ssnd[1].toLong() and 0xFF) shl 16) or
                        ((ssnd[2].toLong() and 0xFF) shl 8) or
                        (ssnd[3].toLong() and 0xFF)
                    if (offset > chunkSize - 8L) throw ParserException.createForMalformedContainer("Invalid AIFF SSND offset", null)
                    if (offset > 0) input.skipFully(offset.toInt())
                    dataStartPos = input.position
                    val audioBytes = (chunkSize - 8L - offset).coerceAtLeast(0L)
                    dataEndPos = dataStartPos + audioBytes
                    hasSsnd = true
                    // Do not skip SSND audio payload if COMM was already seen
                    if (!hasComm) {
                        val remChunk = chunkSize - 8L - offset + (chunkSize and 1L)
                        if (remChunk > 0L) input.skipFully(remChunk.toInt())
                    }
                }

                else -> {
                    val skipBytes = chunkSize + (chunkSize and 1L)
                    if (skipBytes > 0L) input.skipFully(skipBytes.toInt())
                }
            }
        }

        val totalAudioBytes = (dataEndPos - dataStartPos).coerceAtLeast(0L)
        val totalFrames = totalAudioBytes / frameSizeBytes.coerceAtLeast(1)
        val durationUs = (totalFrames * C.MICROS_PER_SECOND) / sampleRateHz.coerceAtLeast(1)

        val format = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setChannelCount(channels)
            .setSampleRate(sampleRateHz)
            .setPcmEncoding(pcmEncoding)
            .setAverageBitrate(sampleRateHz * frameSizeBytes * 8)
            .build()
        trackOutput.format(format)
        output.endTracks()
        output.seekMap(
            object : SeekMap {
                override fun isSeekable(): Boolean = true
                override fun getDurationUs(): Long = durationUs
                override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
                    val clampedUs = timeUs.coerceIn(0L, durationUs)
                    val targetFrame = (clampedUs * sampleRateHz) / C.MICROS_PER_SECOND
                    val byteOffset = (targetFrame * frameSizeBytes).coerceIn(0L, totalAudioBytes)
                    val point = SeekPoint(clampedUs, dataStartPos + byteOffset)
                    return SeekMap.SeekPoints(point)
                }
            }
        )
        emittedFormat = true

        if (input.position != dataStartPos) {
            seekPosition.position = dataStartPos
            return Extractor.RESULT_SEEK
        }
        return Extractor.RESULT_CONTINUE
    }

    companion object {
        /** Decodes an 80-bit IEEE 754 extended float (used in AIFF COMM sampleRate) into Hz. */
        fun parseIeee80ExtendedSampleRate(bytes: ByteArray, offset: Int = 0): Int {
            if (offset + 10 > bytes.size) return 44_100
            val expHigh = bytes[offset].toInt() and 0x7F
            val expLow = bytes[offset + 1].toInt() and 0xFF
            val exponent = (expHigh shl 8) or expLow
            if (exponent == 0) return 44_100

            var mantissa = 0L
            for (i in 2 until 10) {
                mantissa = (mantissa shl 8) or (bytes[offset + i].toLong() and 0xFF)
            }
            val sign = if ((bytes[offset].toInt() and 0x80) != 0) -1.0 else 1.0
            val expUnbiased = exponent - 16383 - 63
            // unsigned 64-bit mantissa conversion
            val hi = ((mantissa ushr 1).toDouble()) * 2.0 + (mantissa and 1L).toDouble()
            val value = abs(sign * java.lang.Math.scalb(hi, expUnbiased))
            return if (value.isFinite() && value > 1000.0) value.toInt() else 44_100
        }

        /** Swaps Big-Endian PCM sample bytes to Little-Endian in-place inside [buf]. */
        fun convertBigEndianPcmToLittleEndianInPlace(buf: ByteArray, length: Int, bytesPerSample: Int) {
            when (bytesPerSample) {
                2 -> {
                    var i = 0
                    while (i + 1 < length) {
                        val b0 = buf[i]
                        buf[i] = buf[i + 1]
                        buf[i + 1] = b0
                        i += 2
                    }
                }
                3 -> {
                    var i = 0
                    while (i + 2 < length) {
                        val b0 = buf[i]
                        buf[i] = buf[i + 2]
                        buf[i + 2] = b0
                        i += 3
                    }
                }
                4 -> {
                    var i = 0
                    while (i + 3 < length) {
                        val b0 = buf[i]
                        val b1 = buf[i + 1]
                        buf[i] = buf[i + 3]
                        buf[i + 1] = buf[i + 2]
                        buf[i + 2] = b1
                        buf[i + 3] = b0
                        i += 4
                    }
                }
            }
        }

        private fun biasSigned8ToUnsignedInPlace(buf: ByteArray, length: Int) {
            for (i in 0 until length) {
                buf[i] = ((buf[i].toInt()) + 128).toByte()
            }
        }
    }
}

/**
 * Native Sony/Philips DSF (DSD64 / DSD128 / DSD256) extractor with fast integer LUT FIR/CIC
 * DSD-to-HiRes-PCM (88.2 kHz / 176.4 kHz 16-bit LE) decimation for zero-driver Android playback.
 */
@UnstableApi
class DsdExtractor : Extractor {

    private lateinit var output: ExtractorOutput
    private lateinit var trackOutput: TrackOutput

    private var channels: Int = 2
    private var dsdSampleRateHz: Int = 2_822_400
    private var pcmSampleRateHz: Int = 88_200
    private var bytesPerOutSample: Int = 4
    private var blockSizePerChannel: Int = 4096
    private var dsdSampleCountPerChannel: Long = 0L

    private var dataStartPos: Long = -1L
    private var dataEndPos: Long = -1L
    private var emittedFormat: Boolean = false
    private var emittedPcmFrames: Long = 0L

    private var blockBuf = ByteArray(8192)
    private var pcmOutBuf = ByteArray(4096)
    private val parsable = ParsableByteArray()

    // Per-channel running integrator state for smooth ultra-fast DSD noise filtering
    private var lpState = FloatArray(8)

    override fun sniff(input: ExtractorInput): Boolean {
        val hdr = ByteArray(4)
        input.peekFully(hdr, 0, 4)
        return hdr[0] == 'D'.code.toByte() && hdr[1] == 'S'.code.toByte() &&
            hdr[2] == 'D'.code.toByte() && hdr[3] == ' '.code.toByte()
    }

    override fun init(output: ExtractorOutput) {
        this.output = output
        this.trackOutput = output.track(0, C.TRACK_TYPE_AUDIO)
    }

    override fun seek(position: Long, timeUs: Long) {
        if (emittedFormat) {
            emittedPcmFrames = (timeUs * pcmSampleRateHz) / C.MICROS_PER_SECOND
            lpState.fill(0f)
        }
    }

    override fun release() = Unit

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        if (!emittedFormat) {
            return readHeaders(input, seekPosition)
        }

        val curPos = input.position
        val blockBytesTotal = blockSizePerChannel * channels
        val remaining = (dataEndPos - curPos).coerceAtLeast(0L)
        if (remaining < blockBytesTotal.coerceAtLeast(1)) {
            return Extractor.RESULT_END_OF_INPUT
        }

        if (blockBuf.size < blockBytesTotal) {
            blockBuf = ByteArray(blockBytesTotal)
        }
        val got = input.readFully(blockBuf, 0, blockBytesTotal, /* allowEndOfInput= */ true)
        if (!got) return Extractor.RESULT_END_OF_INPUT

        val pcmFramesInBlock = blockSizePerChannel / bytesPerOutSample
        val pcmBytesNeeded = pcmFramesInBlock * channels * 2
        if (pcmOutBuf.size < pcmBytesNeeded) {
            pcmOutBuf = ByteArray(pcmBytesNeeded)
        }

        val decodedBytes = decimateDsfBlockToPcm16(
            dsfBlock = blockBuf,
            channels = channels,
            blockSizePerChannel = blockSizePerChannel,
            bytesPerOutSample = bytesPerOutSample,
            pcmOut = pcmOutBuf,
            lpState = lpState
        )

        val totalFrames = dsdSampleCountPerChannel / (bytesPerOutSample * 8L)
        val remainingFrames = (totalFrames - emittedPcmFrames).coerceAtLeast(0L)
        val producedBytes = minOf(decodedBytes.toLong(), remainingFrames * channels * 2L).toInt()
        if (producedBytes == 0) return Extractor.RESULT_END_OF_INPUT
        if (producedBytes > 0) {
            parsable.reset(pcmOutBuf, producedBytes)
            trackOutput.sampleData(parsable, producedBytes)
            val timeUs = (emittedPcmFrames * C.MICROS_PER_SECOND) / pcmSampleRateHz.coerceAtLeast(1)
            emittedPcmFrames += (producedBytes / (channels * 2))
            trackOutput.sampleMetadata(timeUs, C.BUFFER_FLAG_KEY_FRAME, producedBytes, 0, null)
        }
        return Extractor.RESULT_CONTINUE
    }

    private fun readHeaders(input: ExtractorInput, seekPosition: PositionHolder): Int {
        // 1. "DSD " chunk (28 bytes LE)
        val dsdHdr = ByteArray(28)
        input.readFully(dsdHdr, 0, 28)

        // 2. "fmt " chunk (52 bytes minimum LE)
        val fmtHdr = ByteArray(52)
        input.readFully(fmtHdr, 0, 52)
        if (fmtHdr[0] != 'f'.code.toByte() || fmtHdr[1] != 'm'.code.toByte() || fmtHdr[2] != 't'.code.toByte()) {
            throw ParserException.createForMalformedContainer("Missing DSF fmt chunk", null)
        }
        val fmtChunkSize = readLeLong(fmtHdr, 4)
        if (fmtChunkSize !in 52L..65536L) throw ParserException.createForMalformedContainer("Invalid DSF fmt size", null)
        if (fmtChunkSize > 52L) {
            input.skipFully((fmtChunkSize - 52L).toInt())
        }

        val formatId = readLeInt(fmtHdr, 16)
        if (formatId != 0) {
            throw ParserException.createForUnsupportedContainerFeature("Unsupported DSF formatId=$formatId")
        }
        channels = readLeInt(fmtHdr, 24)
        if (channels !in 1..6) throw ParserException.createForUnsupportedContainerFeature("Unsupported DSF channels")
        if (readLeInt(fmtHdr, 32) !in listOf(1,8)) throw ParserException.createForUnsupportedContainerFeature("Unsupported DSF bit order")
        dsdSampleRateHz = readLeInt(fmtHdr, 28)
        if (dsdSampleRateHz !in listOf(2_822_400,5_644_800,11_289_600)) throw ParserException.createForUnsupportedContainerFeature("Unsupported DSD sample rate")
        dsdSampleCountPerChannel = readLeLong(fmtHdr, 36)
        if (dsdSampleCountPerChannel <= 0 || dsdSampleCountPerChannel > Long.MAX_VALUE / C.MICROS_PER_SECOND) throw ParserException.createForMalformedContainer("Invalid DSF sample count", null)
        blockSizePerChannel = readLeInt(fmtHdr, 44)
        if (blockSizePerChannel !in 64..65536 || blockSizePerChannel % 16 != 0) throw ParserException.createForMalformedContainer("Invalid DSF block size", null)

        bytesPerOutSample = when {
            dsdSampleRateHz >= 10_000_000 -> 16 // DSD256 -> 88.2 kHz
            dsdSampleRateHz >= 5_000_000 -> 8   // DSD128 -> 88.2 kHz
            else -> 4                           // DSD64  -> 88.2 kHz
        }
        pcmSampleRateHz = (dsdSampleRateHz / (bytesPerOutSample * 8)).coerceIn(8_000, 192_000)

        // 3. "data" chunk header (12 bytes LE)
        val dataHdr = ByteArray(12)
        input.readFully(dataHdr, 0, 12)
        if (dataHdr[0] != 'd'.code.toByte() || dataHdr[1] != 'a'.code.toByte() ||
            dataHdr[2] != 't'.code.toByte() || dataHdr[3] != 'a'.code.toByte()
        ) {
            throw ParserException.createForMalformedContainer("Missing DSF data chunk", null)
        }
        val dataChunkSize = readLeLong(dataHdr, 4)
        dataStartPos = input.position
        if (dataChunkSize < 12L || dataChunkSize - 12L > Long.MAX_VALUE - dataStartPos || (input.length != C.LENGTH_UNSET.toLong() && dataChunkSize - 12L > input.length - dataStartPos)) throw ParserException.createForMalformedContainer("Invalid DSF data size", null)
        dataEndPos = dataStartPos + dataChunkSize - 12L

        val totalBlockBytes = (blockSizePerChannel * channels).toLong().coerceAtLeast(1L)
        val totalAudioBytes = (dataEndPos - dataStartPos).coerceAtLeast(0L)
        val totalBlocks = totalAudioBytes / totalBlockBytes
        val durationUs = if (dsdSampleCountPerChannel > 0L) {
            (dsdSampleCountPerChannel * C.MICROS_PER_SECOND) / dsdSampleRateHz
        } else {
            (totalAudioBytes * C.MICROS_PER_SECOND) / ((dsdSampleRateHz / 8L) * channels).coerceAtLeast(1L)
        }

        lpState = FloatArray(channels)
        val format = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setChannelCount(channels)
            .setSampleRate(pcmSampleRateHz)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .setAverageBitrate(pcmSampleRateHz * channels * 16)
            .build()
        trackOutput.format(format)
        output.endTracks()
        output.seekMap(
            object : SeekMap {
                override fun isSeekable(): Boolean = true
                override fun getDurationUs(): Long = durationUs
                override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
                    val clampedUs = timeUs.coerceIn(0L, durationUs)
                    val targetBlock = if (durationUs > 0L) {
                        ((clampedUs / 1_000_000.0 * dsdSampleRateHz / 8.0 / blockSizePerChannel).toLong()).coerceIn(0L, (totalBlocks - 1).coerceAtLeast(0L))
                    } else 0L
                    val bytePos = dataStartPos + (targetBlock * totalBlockBytes)
                    val alignedUs = targetBlock * blockSizePerChannel * 8L * C.MICROS_PER_SECOND / dsdSampleRateHz
                    return SeekMap.SeekPoints(SeekPoint(alignedUs, bytePos))
                }
            }
        )
        emittedFormat = true
        if (input.position != dataStartPos) {
            seekPosition.position = dataStartPos
            return Extractor.RESULT_SEEK
        }
        return Extractor.RESULT_CONTINUE
    }

    private fun readLeInt(b: ByteArray, off: Int): Int {
        return (b[off].toInt() and 0xFF) or
            ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or
            ((b[off + 3].toInt() and 0xFF) shl 24)
    }

    private fun readLeLong(b: ByteArray, off: Int): Long {
        var v = 0L
        for (i in 7 downTo 0) {
            v = (v shl 8) or (b[off + i].toLong() and 0xFFL)
        }
        return v
    }

    companion object {
        // Signed 1-bit delta sum for every byte value (-8 .. +8)
        private val BYTE_PDM_SUM_LUT = IntArray(256) { byteVal ->
            2 * Integer.bitCount(byteVal) - 8
        }

        /**
         * Decimates one planar DSF block ([blockSizePerChannel] bytes per channel) into interleaved 16-bit LE PCM.
         */
        fun decimateDsfBlockToPcm16(
            dsfBlock: ByteArray,
            channels: Int,
            blockSizePerChannel: Int,
            bytesPerOutSample: Int,
            pcmOut: ByteArray,
            lpState: FloatArray
        ): Int {
            val frames = blockSizePerChannel / bytesPerOutSample.coerceAtLeast(1)
            val maxSum = (bytesPerOutSample * 8).toFloat()
            val scale = 26_000f / maxSum
            var outIdx = 0

            for (f in 0 until frames) {
                val sampleByteOffset = f * bytesPerOutSample
                for (ch in 0 until channels) {
                    val chBase = ch * blockSizePerChannel + sampleByteOffset
                    var bitSum = 0
                    for (k in 0 until bytesPerOutSample) {
                        bitSum += BYTE_PDM_SUM_LUT[dsfBlock[chBase + k].toInt() and 0xFF]
                    }
                    // Gentle 1-pole ultrasonic noise attenuation filter
                    val prev = lpState[ch]
                    val raw = bitSum * scale
                    val filtered = prev * 0.35f + raw * 0.65f
                    lpState[ch] = filtered
                    val sample16 = filtered.toInt().coerceIn(-32768, 32767)
                    if (outIdx + 1 < pcmOut.size) {
                        pcmOut[outIdx] = (sample16 and 0xFF).toByte()
                        pcmOut[outIdx + 1] = ((sample16 ushr 8) and 0xFF).toByte()
                        outIdx += 2
                    }
                }
            }
            return outIdx
        }
    }
}
