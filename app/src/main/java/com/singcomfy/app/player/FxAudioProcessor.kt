package com.singcomfy.app.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.singcomfy.app.dsp.DspChain
import com.singcomfy.app.dsp.FxParams
import com.singcomfy.app.dsp.FxState
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Applies vocal remover, EQ, and gain to ExoPlayer's 16-bit PCM output.
 * Downmixes multi-channel streams (>2 ch) to stereo so center vocals and surround channels
 * pass through the DSP chain. Pitch is handled by Sonic.
 */
@UnstableApi
class FxAudioProcessor : BaseAudioProcessor() {
    private val chain = DspChain()
    private var floats = FloatArray(0)
    private val bypassParams = FxParams()
    private var inChannels = 0
    private var outChannels = 0
    private var sampleRate = 48000
    private var processedFrames = 0L

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT || inputAudioFormat.channelCount <= 0) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        inChannels = inputAudioFormat.channelCount
        outChannels = if (inChannels > 2) 2 else inChannels
        sampleRate = inputAudioFormat.sampleRate
        chain.configure(inputAudioFormat.sampleRate, outChannels)
        return if (outChannels == inChannels) {
            inputAudioFormat
        } else {
            AudioProcessor.AudioFormat(inputAudioFormat.sampleRate, outChannels, C.ENCODING_PCM_16BIT)
        }
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0 || inChannels <= 0 || outChannels <= 0) return
        val frameBytes = inChannels * 2
        val frames = remaining / frameBytes
        if (frames == 0) return

        val outSamples = frames * outChannels
        if (floats.size < outSamples) floats = FloatArray(outSamples)

        inputBuffer.order(ByteOrder.LITTLE_ENDIAN)
        val startPos = inputBuffer.position()
        downmixToFloat(inputBuffer, startPos, frames)
        inputBuffer.position(startPos + frames * frameBytes)

        // While Live FX is running it captures our own output too, so don't double-process.
        val live = FxState.liveRunning.value
        val params = if (live) bypassParams else FxState.current
        val startPosUs = PlayerHolder.stemBasePosUs + (processedFrames * 1_000_000L) / sampleRate.coerceAtLeast(1)
        processedFrames += frames
        val stemBlended = !live && StemBlendSource.blendInto(
            mediaId = PlayerHolder.currentMediaId.value,
            floats = floats,
            frames = frames,
            channels = outChannels,
            playbackSampleRate = sampleRate,
            startPosUs = startPosUs,
            vocalRemoval = params.vocalRemoval,
        )
        chain.process(floats, frames, params, skipVocalRemover = stemBlended)

        val out = replaceOutputBuffer(outSamples * 2)
        for (i in 0 until outSamples) {
            out.putShort((floats[i] * 32767f).toInt().coerceIn(-32768, 32767).toShort())
        }
        out.flip()
    }

    private fun downmixToFloat(inputBuffer: ByteBuffer, startPos: Int, frames: Int) {
        if (inChannels <= 2) {
            val total = frames * inChannels
            for (i in 0 until total) {
                floats[i] = inputBuffer.getShort(startPos + (i shl 1)) / 32768f
            }
            return
        }

        val frameBytes = inChannels shl 1
        var outIdx = 0
        for (f in 0 until frames) {
            val base = startPos + f * frameBytes
            val lIn = inputBuffer.getShort(base) / 32768f
            val rIn = inputBuffer.getShort(base + 2) / 32768f
            val cIn = inputBuffer.getShort(base + 4) / 32768f
            val cScaled = CENTER_WEIGHT * cIn

            val lOut: Float
            val rOut: Float
            when (inChannels) {
                3 -> { // L, R, C
                    lOut = (lIn + cScaled) * NORM_3_4CH
                    rOut = (rIn + cScaled) * NORM_3_4CH
                }
                4 -> { // FL, FR, BL, BR
                    val bl = inputBuffer.getShort(base + 4) / 32768f
                    val br = inputBuffer.getShort(base + 6) / 32768f
                    lOut = (lIn + CENTER_WEIGHT * bl) * NORM_3_4CH
                    rOut = (rIn + CENTER_WEIGHT * br) * NORM_3_4CH
                }
                5 -> { // FL, FR, C, BL, BR
                    val bl = inputBuffer.getShort(base + 6) / 32768f
                    val br = inputBuffer.getShort(base + 8) / 32768f
                    lOut = (lIn + cScaled + CENTER_WEIGHT * bl) * NORM_5_6CH
                    rOut = (rIn + cScaled + CENTER_WEIGHT * br) * NORM_5_6CH
                }
                6 -> { // FL, FR, C, LFE, BL, BR
                    val bl = inputBuffer.getShort(base + 8) / 32768f
                    val br = inputBuffer.getShort(base + 10) / 32768f
                    lOut = (lIn + cScaled + CENTER_WEIGHT * bl) * NORM_5_6CH
                    rOut = (rIn + cScaled + CENTER_WEIGHT * br) * NORM_5_6CH
                }
                8 -> { // FL, FR, C, LFE, BL, BR, SL, SR
                    val bl = inputBuffer.getShort(base + 8) / 32768f
                    val br = inputBuffer.getShort(base + 10) / 32768f
                    val sl = inputBuffer.getShort(base + 12) / 32768f
                    val sr = inputBuffer.getShort(base + 14) / 32768f
                    lOut = (lIn + cScaled + CENTER_WEIGHT * (bl + sl)) * NORM_8CH
                    rOut = (rIn + cScaled + CENTER_WEIGHT * (br + sr)) * NORM_8CH
                }
                else -> {
                    var sumL = lIn + cScaled
                    var sumR = rIn + cScaled
                    for (ch in 3 until inChannels) {
                        val extra = (inputBuffer.getShort(base + (ch shl 1)) / 32768f) * 0.5f
                        sumL += extra
                        sumR += extra
                    }
                    val norm = 1f / (1f + CENTER_WEIGHT + (inChannels - 3) * 0.5f)
                    lOut = sumL * norm
                    rOut = sumR * norm
                }
            }
            floats[outIdx++] = lOut
            floats[outIdx++] = rOut
        }
    }

    override fun onFlush() {
        processedFrames = 0L
        chain.reset()
    }
    override fun onReset() {
        processedFrames = 0L
        chain.reset()
    }

    companion object {
        private const val CENTER_WEIGHT = 0.70710677f
        private const val NORM_3_4CH = 1f / (1f + CENTER_WEIGHT)
        private const val NORM_5_6CH = 0.5f
        private const val NORM_8CH = 1f / (1f + 3f * CENTER_WEIGHT)
    }
}
