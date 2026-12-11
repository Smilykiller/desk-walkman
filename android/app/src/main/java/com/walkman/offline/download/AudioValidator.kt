package com.walkman.offline.download

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.*
import com.walkman.offline.audio.AiffExtractor
import com.walkman.offline.audio.DsdExtractor
import java.io.File

/** Verify a real audio track through the playback extractors, independent of URL/MIME labels. */
@OptIn(UnstableApi::class)
object AudioValidator {
    fun validate(file: File) {
        val candidates=arrayOf(AiffExtractor(),DsdExtractor())+DefaultExtractorsFactory().createExtractors()
        for(extractor in candidates) {
            try {
                file.inputStream().use { stream ->
                    var read=0L
                    val input=DefaultExtractorInput({ buffer,offset,length ->
                        require(read<16L*1024*1024) { "Audio headers exceed the validation limit" }
                        stream.read(buffer,offset,length).also { if(it>0)read+=it }
                    },0,file.length())
                    if(!extractor.sniff(input)) return@use
                    input.resetPeekPosition()
                    var hasAudio=false
                    extractor.init(object : ExtractorOutput {
                        override fun track(id: Int,type: Int): TrackOutput = object : TrackOutput by DummyTrackOutput() {
                            override fun format(format: Format) { if(type==C.TRACK_TYPE_AUDIO && format.sampleMimeType?.startsWith("audio/")==true) hasAudio=true }
                        }
                        override fun endTracks() {}
                        override fun seekMap(seekMap: SeekMap) {}
                    })
                    val position=PositionHolder()
                    repeat(128) {
                        val result=extractor.read(input,position)
                        if(hasAudio) return
                        if(result==Extractor.RESULT_END_OF_INPUT || result==Extractor.RESULT_SEEK) return@use
                    }
                }
            } catch (_: Exception) { /* Try another supported extractor. */ }
            finally { extractor.release() }
        }
        error("No supported audio stream was found; use a direct MP3, FLAC, M4A, Ogg, WAV, AIFF or DSF file")
    }
}
