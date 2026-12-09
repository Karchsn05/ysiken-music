package com.ysiken.music.core.player.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class EqualizerAudioProcessorTest {

    private val format48kStereo16Bit = AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT)

    @Test
    fun `onConfigure returns identical audio format and remains active`() {
        val processor = EqualizerAudioProcessor()
        val outFormat = processor.configure(format48kStereo16Bit)

        assertEquals(format48kStereo16Bit.sampleRate, outFormat.sampleRate)
        assertEquals(format48kStereo16Bit.channelCount, outFormat.channelCount)
        assertEquals(format48kStereo16Bit.encoding, outFormat.encoding)
        assertTrue(processor.isActive)
    }

    @Test
    fun `bypass when disabled outputs exact input bytes`() {
        val processor = EqualizerAudioProcessor()
        processor.configure(format48kStereo16Bit)
        processor.flush()
        processor.update(EqSettings(enabled = false))

        val input = ByteBuffer.allocateDirect(16).order(ByteOrder.nativeOrder())
        for (i in 0 until 8) {
            input.putShort((i * 1000).toShort())
        }
        input.flip()

        processor.queueInput(input)
        val output = processor.output
        assertEquals(16, output.remaining())

        input.rewind()
        for (i in 0 until 8) {
            assertEquals(input.short, output.short)
        }
    }

    @Test
    fun `flat EQ leaves 16-bit PCM samples virtually unchanged`() {
        val processor = EqualizerAudioProcessor()
        processor.configure(format48kStereo16Bit)
        processor.flush()
        processor.update(EqSettings(enabled = true, presetId = EqPresetIds.FLAT))

        val input = ByteBuffer.allocateDirect(16).order(ByteOrder.nativeOrder())
        val originalSamples = shortArrayOf(0, 1000, 5000, -5000, 10000, -10000, 15000, -15000)
        for (s in originalSamples) {
            input.putShort(s)
        }
        input.flip()

        processor.queueInput(input)
        val output = processor.output
        assertEquals(16, output.remaining())

        for (s in originalSamples) {
            val outSample = output.short
            // Due to floating point conversion short <-> float, deviation should be <= 2
            assertEquals(s.toFloat(), outSample.toFloat(), 3f)
        }
    }

    @Test
    fun `flush resets internal filter states`() {
        val processor = EqualizerAudioProcessor()
        processor.configure(format48kStereo16Bit)
        processor.flush()
        processor.update(EqSettings(enabled = true, presetId = EqPresetIds.BASS))

        val input = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder())
        input.putShort(10000)
        input.putShort(10000)
        input.putShort(10000)
        input.putShort(10000)
        input.flip()

        processor.queueInput(input)
        processor.output // drain

        processor.flush()
        // Feed zeros, after flush output must be 0
        val zeroInput = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder())
        zeroInput.putShort(0)
        zeroInput.putShort(0)
        zeroInput.putShort(0)
        zeroInput.putShort(0)
        zeroInput.flip()

        processor.queueInput(zeroInput)
        val output = processor.output
        while (output.hasRemaining()) {
            assertEquals(0.toShort(), output.short)
        }
    }

    @Test
    fun `live coefficient change preserves filter delay registers and avoids DC clicks`() {
        // Feature 26: Moving sliders must NOT wipe biquad filter delay registers (z1, z2).
        val processor = EqualizerAudioProcessor()
        processor.configure(format48kStereo16Bit)
        processor.flush()
        processor.update(EqSettings(enabled = true, bandGainsDb = EqPresets.BASS.gainsDb))

        // Prime the filter registers with signal
        val signal = ByteBuffer.allocateDirect(512).order(ByteOrder.nativeOrder())
        repeat(256) { signal.putShort(10_000) }
        signal.flip()
        processor.queueInput(signal)
        processor.output // drain

        // Verify registers are primed with non-zero energy
        val hasEnergyBefore = processor.states.any { channel ->
            channel.any { state -> state.z1 != 0f || state.z2 != 0f }
        }
        assertTrue("Filter states must be non-zero after signal input", hasEnergyBefore)

        // Live coefficient adjustment: adjust EQ settings while playing
        processor.update(EqSettings(enabled = true, presetId = EqPresetIds.FLAT))

        // Feed silence (0s)
        val silence = ByteBuffer.allocateDirect(512).order(ByteOrder.nativeOrder())
        repeat(256) { silence.putShort(0) }
        silence.flip()
        processor.queueInput(silence)

        val output = processor.output
        // Because delay registers (z1, z2) were preserved rather than wiped,
        // the filter rings down naturally (exponential IIR decay), so output samples are initially non-zero!
        var nonZeroCount = 0
        while (output.hasRemaining()) {
            if (output.short != 0.toShort()) {
                nonZeroCount++
            }
        }
        assertTrue("Filter must ring down naturally with preserved delay registers (no pop/clicks)", nonZeroCount > 0)

        // Delay registers must retain continuity
        val hasEnergyAfter = processor.states.any { channel ->
            channel.any { state -> state.z1 != 0f || state.z2 != 0f }
        }
        assertTrue("Filter states must not be abruptly zeroed", hasEnergyAfter)
    }

    @Test
    fun `live coefficient change applies 5ms linear smoothing without discontinuities`() {
        // Feature 26: 5ms linear smoothing at 48kHz (240 frames) eliminates zipper noise
        val processor = EqualizerAudioProcessor()
        processor.configure(format48kStereo16Bit)
        processor.flush()
        processor.update(EqSettings(enabled = true, presetId = EqPresetIds.FLAT))

        // Feed initial steady state signal
        val chunkFrames = 48 // 1ms chunks
        val chunkBytes = chunkFrames * 4 // stereo 16-bit: 4 bytes/frame
        val input = ByteBuffer.allocateDirect(chunkBytes).order(ByteOrder.nativeOrder())
        repeat(chunkFrames * 2) { input.putShort(15_000) }
        input.flip()
        processor.queueInput(input)
        processor.output

        // Adjust EQ to heavy bass
        processor.update(EqSettings(enabled = true, bandGainsDb = EqPresets.BASS.gainsDb))

        // Process 10ms of audio (5 chunks of 48 frames = 240 frames for 5ms ramp + 5 chunks steady state)
        var previousSample = 0
        var maxDelta = 0
        for (chunk in 0 until 10) {
            val chunkBuf = ByteBuffer.allocateDirect(chunkBytes).order(ByteOrder.nativeOrder())
            repeat(chunkFrames * 2) { chunkBuf.putShort(15_000) }
            chunkBuf.flip()
            processor.queueInput(chunkBuf)
            val out = processor.output
            while (out.hasRemaining()) {
                val s = out.short.toInt()
                if (previousSample != 0) {
                    val delta = kotlin.math.abs(s - previousSample)
                    if (delta > maxDelta) maxDelta = delta
                }
                previousSample = s
            }
        }

        // With 5ms linear smoothing, max sample-to-sample difference is smooth (< 4000)
        assertTrue("Smooth linear interpolation prevents zipper step artifacts: maxDelta=$maxDelta", maxDelta < 4000)
    }

    @Test
    fun `float PCM 32-bit audio processes accurately on Snapdragon Sound UHQA pipeline`() {
        // Feature 27: Snapdragon Sound UHQA 32-bit float PCM
        val formatFloat = AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT)
        val processor = EqualizerAudioProcessor()
        val outFormat = processor.configure(formatFloat)
        assertEquals(C.ENCODING_PCM_FLOAT, outFormat.encoding)
        assertTrue(processor.isActive)

        processor.flush()
        processor.update(EqSettings(enabled = true, presetId = EqPresetIds.FLAT))

        val frameCount = 100
        val input = ByteBuffer.allocateDirect(frameCount * 2 * 4).order(ByteOrder.nativeOrder())
        for (i in 0 until frameCount) {
            val sampleL = (i.toFloat() / frameCount) * 0.8f
            val sampleR = -sampleL
            input.putFloat(sampleL)
            input.putFloat(sampleR)
        }
        input.flip()

        processor.queueInput(input)
        val output = processor.output
        assertEquals(frameCount * 2 * 4, output.remaining())

        // Under flat EQ, float samples should match closely with full float precision
        for (i in 0 until frameCount) {
            val expectedL = (i.toFloat() / frameCount) * 0.8f
            val actualL = output.float
            val actualR = output.float
            assertEquals(expectedL, actualL, 0.05f)
            assertEquals(-expectedL, actualR, 0.05f)
        }

        // Live coefficient adjustment with float PCM and 5ms smoothing
        processor.update(EqSettings(enabled = true, bandGainsDb = EqPresets.BASS.gainsDb))
        val rampInput = ByteBuffer.allocateDirect(240 * 2 * 4).order(ByteOrder.nativeOrder())
        repeat(240 * 2) { rampInput.putFloat(0.5f) }
        rampInput.flip()
        processor.queueInput(rampInput)
        val rampOut = processor.output
        while (rampOut.hasRemaining()) {
            val f = rampOut.float
            assertTrue("Sample must be finite and within range", f.isFinite() && f >= -1f && f <= 1f)
        }
    }

    @Test
    fun `reset clears state and unconfigures`() {
        val processor = EqualizerAudioProcessor()
        processor.configure(format48kStereo16Bit)
        processor.reset()
        assertFalse(processor.isActive)
    }

    private fun feedConstant16Bit(
        processor: EqualizerAudioProcessor,
        frames: Int,
        sample: Short,
    ): List<Int> {
        val input = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.nativeOrder())
        repeat(frames * 2) { input.putShort(sample) }
        input.flip()
        processor.queueInput(input)
        val output = processor.output
        val leftSamples = mutableListOf<Int>()
        while (output.hasRemaining()) {
            val left = output.short.toInt()
            if (output.hasRemaining()) {
                output.short // discard right channel
            }
            leftSamples.add(left)
        }
        return leftSamples
    }

    @Test
    fun `preamp-only change applies minus 6dB gain after 480 frames without step`() {
        val processor = EqualizerAudioProcessor()
        processor.configure(format48kStereo16Bit)
        processor.flush()
        processor.update(
            EqSettings(enabled = true, presetId = EqPresetIds.FLAT, preampDb = 0f),
        )

        // Settle the initial (unity preamp) snapshot/ramp before the live change.
        val primed = feedConstant16Bit(processor, frames = 480, sample = 10_000)
        assertEquals(480, primed.size)
        assertEquals(1f, primed.last() / 10_000f, 0.005f)

        // Preamp-only change: same enabled flag, same (flat) bands, only preampDb differs.
        processor.update(
            EqSettings(enabled = true, presetId = EqPresetIds.FLAT, preampDb = -6f),
        )

        val ramped = feedConstant16Bit(processor, frames = 480, sample = 10_000)
        assertEquals(480, ramped.size)

        // 5ms linear ramp (240 frames at 48kHz): no instantaneous step from ~10000 to ~5011.
        var previousSample = primed.last()
        var maxDelta = 0
        for (sample in ramped) {
            val delta = kotlin.math.abs(sample - previousSample)
            if (delta > maxDelta) maxDelta = delta
            previousSample = sample
        }
        assertTrue(
            "Preamp ramp must be gradual, not a step: maxDelta=$maxDelta",
            maxDelta < 100,
        )

        // -6dB linear gain = 10^(-6/20) ~= 0.501187; settled well within 480 frames.
        assertEquals(0.501f, ramped.last() / 10_000f, 0.005f)
        assertEquals(0.501f, ramped[ramped.lastIndex - 1] / 10_000f, 0.005f)
    }

    @Test
    fun `preamp-only change in bypass mode keeps exact input bytes`() {
        val processor = EqualizerAudioProcessor()
        processor.configure(format48kStereo16Bit)
        processor.flush()
        processor.update(
            EqSettings(enabled = true, presetId = EqPresetIds.FLAT, preampDb = 0f),
        )
        feedConstant16Bit(processor, frames = 48, sample = 10_000)

        // Disable EQ and change only preamp: bypass must remain byte-exact.
        processor.update(EqSettings(enabled = false, preampDb = -6f))

        val samples = shortArrayOf(0, 1000, 5000, -5000, 10000, -10000, 15000, -15000)
        val input = ByteBuffer.allocateDirect(samples.size * 2).order(ByteOrder.nativeOrder())
        for (s in samples) {
            input.putShort(s)
        }
        input.flip()

        processor.queueInput(input)
        val output = processor.output
        assertEquals(samples.size * 2, output.remaining())

        input.rewind()
        for (s in samples) {
            assertEquals(s.toInt(), output.short.toInt())
        }
    }

    @Test
    fun `flush after preamp-only change applies new gain immediately`() {
        val processor = EqualizerAudioProcessor()
        processor.configure(format48kStereo16Bit)
        processor.flush()
        processor.update(
            EqSettings(enabled = true, presetId = EqPresetIds.FLAT, preampDb = 0f),
        )
        val primed = feedConstant16Bit(processor, frames = 480, sample = 10_000)
        assertEquals(1f, primed.last() / 10_000f, 0.005f)

        processor.update(
            EqSettings(enabled = true, presetId = EqPresetIds.FLAT, preampDb = -6f),
        )
        // Flush before any frame is processed under the new snapshot: onFlush must
        // adopt the snapshot preamp directly, with no ramp starting at unity gain.
        processor.flush()

        val afterFlush = feedConstant16Bit(processor, frames = 48, sample = 10_000)
        assertEquals(48, afterFlush.size)
        assertEquals(0.501f, afterFlush.first() / 10_000f, 0.005f)
        for (sample in afterFlush) {
            assertEquals(0.501f, sample / 10_000f, 0.005f)
        }
    }
}
