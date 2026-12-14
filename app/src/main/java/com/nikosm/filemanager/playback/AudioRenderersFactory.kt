package com.nikosm.filemanager.playback

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import java.nio.ByteBuffer

/**
 * Renderers like [DefaultRenderersFactory], plus a stereo downmix in front of the audio sink.
 *
 * A 5.1 PCM track (EAC3 decoded by FFmpeg) goes to a DIRECT output thread on this phone, and the
 * STREAM_MUSIC index does not attenuate that path — the system volume and the player's volume
 * swipe did nothing audible. Downmixed to stereo the audio plays on the normal mixer, where the
 * media stream volume works. Stereo and mono tracks pass through untouched.
 */
@OptIn(UnstableApi::class)
class AudioRenderersFactory(context: Context) : DefaultRenderersFactory(context) {

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioOutputPlaybackParameters: Boolean,
    ): AudioSink {
        return DefaultAudioSink.Builder(context)
            .setAudioProcessors(arrayOf(StereoDownmixAudioProcessor()))
            .setEnableFloatOutput(enableFloatOutput)
            .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParameters)
            .build()
    }
}

/** Downmixes PCM with more than two channels to stereo using media3's constant-power matrix. */
class StereoDownmixAudioProcessor : BaseAudioProcessor() {

    private var mixer: ChannelMixingAudioProcessor? = null

    override fun onConfigure(inputFormat: AudioFormat): AudioFormat {
        if (inputFormat.channelCount <= 2) {
            mixer = null
            return AudioFormat.NOT_SET
        }
        val m = ChannelMixingAudioProcessor()
        m.putChannelMixingMatrix(
            ChannelMixingMatrix.createForConstantPower(inputFormat.channelCount, 2),
        )
        mixer = m
        return m.configure(inputFormat)
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val m = mixer
        if (m == null) {
            inputBuffer.position(inputBuffer.limit())
            return
        }
        if (!inputBuffer.hasRemaining()) {
            replaceOutputBuffer(0).flip()
            return
        }
        m.queueInput(inputBuffer)
        val out = m.output
        val size = out.remaining()
        val buffer = replaceOutputBuffer(size)
        if (size > 0) buffer.put(out)
        buffer.flip()
    }

    override fun onFlush() {
        mixer?.flush()
    }

    override fun onReset() {
        mixer = null
    }
}
