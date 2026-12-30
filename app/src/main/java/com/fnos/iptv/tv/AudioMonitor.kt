package com.fnos.iptv.tv

import androidx.media3.common.C
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Observe decoded audio only. No microphone or retained audio data. */
class AudioMonitor : TeeAudioProcessor.AudioBufferSink {
    private var rate = 0
    private var silentFrames = 0L
    @Volatile var silent = false
        private set
    @Volatile var heard = false
        private set

    @Synchronized fun reset() {
        silentFrames = 0
        silent = false
        heard = false
    }

    @Synchronized override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
        rate = if (encoding == C.ENCODING_PCM_16BIT) sampleRateHz * channelCount else 0
        reset()
    }

    @Synchronized override fun handleBuffer(buffer: ByteBuffer) {
        if (rate <= 0) return
        val audio = buffer.duplicate().order(ByteOrder.nativeOrder())
        val samples = audio.remaining() / 2
        while (audio.remaining() >= 2) {
            if (kotlin.math.abs(audio.short.toInt()) > 8) {
                silentFrames = 0
                silent = false
                heard = true
                return
            }
        }
        silentFrames += samples
        silent = silentFrames >= 22L * rate
    }
}
