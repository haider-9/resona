package dev.haider.resona

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer

@androidx.media3.common.util.UnstableApi
class ReactiveRenderers(context: Context) : DefaultRenderersFactory(context) {
    override fun buildAudioSink(
        context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean
    ): AudioSink? {
        val sink = super.buildAudioSink(context, enableFloatOutput, enableAudioTrackPlaybackParams)
            ?: return null
        return object : ForwardingAudioSink(sink) {
            private val meter = OrganicAudio.INSTANCE
            private var frameSize = 0
            private var sampleRate = 0
            private var consumed = 0L

            override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
                super.configure(inputFormat, specifiedBufferSize, outputChannels)
                val supported = inputFormat.pcmEncoding == C.ENCODING_PCM_16BIT &&
                    inputFormat.channelCount in 1..2 && inputFormat.sampleRate > 0
                sampleRate = if (supported) inputFormat.sampleRate else 0
                frameSize = if (supported) 2 * inputFormat.channelCount else 0
                consumed = 0L
                meter.configure(sampleRate, inputFormat.channelCount)
            }

            override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
                val start = buffer.position()
                val complete = super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
                // Media3 can retry a partially written buffer with the same timestamp.
                if (frameSize > 0 && buffer.position() > start) {
                    val offset = consumed / frameSize * 1_000_000L / sampleRate
                    meter.consume(buffer, start, buffer.position(), presentationTimeUs + offset)
                    consumed += buffer.position() - start
                }
                if (complete) consumed = 0L
                return complete
            }

            override fun getCurrentPositionUs(sourceEnded: Boolean): Long =
                super.getCurrentPositionUs(sourceEnded).also { meter.playhead(it) }

            override fun flush() {
                super.flush()
                consumed = 0L
                meter.clear()
            }

            override fun reset() {
                super.reset()
                consumed = 0L
                meter.clear()
            }
        }
    }
}
