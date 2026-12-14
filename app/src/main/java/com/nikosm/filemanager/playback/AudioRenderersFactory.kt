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
        m.putChannelMixingMatrix(stereoDownmixMatrix(inputFormat.channelCount))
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

/**
 * Row-major channel mixing matrix to stereo: coefficient [in * 2 + out], out 0 = left, 1 = right
 * (ChannelMixingMatrix.getMixingCoefficient reads `input * outputCount + output`).
 *
 * We build it ourselves because media3's createForConstantPower stops at 6 channels (12 -> 2, the
 * 7.1.4 PCM a Dolby E-AC3/Atmos decoder outputs, throws "… for 12->2 are not implemented"), and
 * its stereo tables are written output-row-first so reading them row-major transposes the mix
 * (e.g. 5.1's centre lands only on the left). Channel orders are the usual PCM ones:
 * 5.1 FL FR FC LFE BL BR, 7.1 FL FR FC LFE BL BR SL SR, 7.1.4 the same + TFL TFR TBL TBR.
 */
private fun stereoDownmixMatrix(inputChannels: Int): ChannelMixingMatrix {
    val c = FloatArray(inputChannels * 2)
    fun set(ch: Int, l: Float, r: Float) {
        c[ch * 2] = l
        c[ch * 2 + 1] = r
    }
    val centre = 0.7071f
    when (inputChannels) {
        3 -> { // FL FR FC
            set(0, 1f, 0f); set(1, 0f, 1f); set(2, centre, centre)
        }
        4 -> { // FL FR BL BR
            set(0, 1f, 0f); set(1, 0f, 1f); set(2, centre, 0f); set(3, 0f, centre)
        }
        5 -> { // FL FR FC BL BR
            set(0, 1f, 0f); set(1, 0f, 1f); set(2, centre, centre)
            set(3, centre, 0f); set(4, 0f, centre)
        }
        6 -> { // FL FR FC LFE BL BR
            set(0, 1f, 0f); set(1, 0f, 1f); set(2, centre, centre); set(3, 0.5f, 0.5f)
            set(4, centre, 0f); set(5, 0f, centre)
        }
        7 -> { // FL FR FC LFE BC SL SR
            set(0, 1f, 0f); set(1, 0f, 1f); set(2, centre, centre); set(3, 0.5f, 0.5f)
            set(4, centre, centre); set(5, centre, 0f); set(6, 0f, centre)
        }
        8 -> { // FL FR FC LFE BL BR SL SR
            set(0, 1f, 0f); set(1, 0f, 1f); set(2, centre, centre); set(3, 0.5f, 0.5f)
            set(4, centre, 0f); set(5, 0f, centre); set(6, centre, 0f); set(7, 0f, centre)
        }
        12 -> { // 7.1.4: FL FR FC LFE BL BR SL SR TFL TFR TBL TBR
            set(0, 1f, 0f); set(1, 0f, 1f); set(2, centre, centre); set(3, 0.5f, 0.5f)
            set(4, centre, 0f); set(5, 0f, centre); set(6, centre, 0f); set(7, 0f, centre)
            set(8, 0.5f, 0f); set(9, 0f, 0.5f); set(10, 0.5f, 0f); set(11, 0f, 0.5f)
        }
        else -> { // unknown layout: alternate the channels between left and right
            for (i in 0 until inputChannels) {
                if (i % 2 == 0) set(i, centre, 0f) else set(i, 0f, centre)
            }
        }
    }
    return ChannelMixingMatrix(inputChannels, 2, c)
}
