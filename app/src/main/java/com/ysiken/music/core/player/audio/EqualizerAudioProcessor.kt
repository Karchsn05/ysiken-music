package com.ysiken.music.core.player.audio

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.pow

@OptIn(UnstableApi::class)
class EqualizerAudioProcessor : BaseAudioProcessor() {

    private var sampleRate: Int = 0
    private var channelCount: Int = 0
    private var encoding: Int = C.ENCODING_INVALID
    private var passthrough: Boolean = true

    private var desiredSettings: EqSettings = EqSettings()
    internal var states: Array<Array<BiquadState>> = emptyArray()

    @Volatile
    private var snapshot: Snapshot? = null

    private class Snapshot(
        val enabled: Boolean,
        val preamp: Float,
        val coefficients: Array<Array<BiquadCoefficients>>,
        val bandGainsDb: List<Float>,
        val sampleRate: Int,
        val channelCount: Int,
        val generation: Long,
    )

    private var snapshotGeneration = 0L
    private var processedGeneration = -1L

    private var currentCoeffs: Array<Array<BiquadCoefficients>>? = null
    private var startCoeffs: Array<Array<BiquadCoefficients>>? = null
    private var targetCoeffs: Array<Array<BiquadCoefficients>>? = null
    private var currentPreamp: Float = 1f
    private var startPreamp: Float = 1f
    private var targetPreamp: Float = 1f
    private var rampRemainingFrames: Int = 0
    private var rampTotalFrames: Int = 0

    /**
     * Updates EQ settings. Thread-safe, called from UI or background coroutines.
     * Rebuilds coefficient snapshot atomically so audio thread never encounters tearing or locks.
     */
    @Synchronized
    fun update(settings: EqSettings) {
        desiredSettings = settings.sanitized()
        if (sampleRate > 0 && channelCount > 0) {
            rebuildSnapshot()
        }
    }

    @Synchronized
    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        sampleRate = inputAudioFormat.sampleRate
        channelCount = inputAudioFormat.channelCount
        encoding = inputAudioFormat.encoding

        passthrough = (encoding != C.ENCODING_PCM_16BIT && encoding != C.ENCODING_PCM_FLOAT) ||
            channelCount <= 0 || sampleRate <= 0

        states = if (channelCount > 0) {
            Array(channelCount) {
                Array(EqBands.COUNT) { BiquadState() }
            }
        } else {
            emptyArray()
        }

        currentCoeffs = null
        startCoeffs = null
        targetCoeffs = null
        currentPreamp = 1f
        startPreamp = 1f
        targetPreamp = 1f
        rampRemainingFrames = 0
        rampTotalFrames = 0

        rebuildSnapshot()

        // Always return inputAudioFormat so this processor remains active in AudioProcessingPipeline
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val size = inputBuffer.remaining()
        if (size == 0) return

        val out = replaceOutputBuffer(size)
        val s = snapshot

        if (s != null && s.generation != processedGeneration) {
            // Feature 26: Moving equalizer sliders MUST NOT wipe biquad filter delay registers
            // (z1, z2). Delay registers are preserved to prevent voltage steps and DC pop artifacts.
            // Apply 5ms linear parameter interpolation smoothing across coefficients & preamp.
            val curCoeffs = currentCoeffs
            if (processedGeneration == -1L || curCoeffs == null || curCoeffs.size != s.coefficients.size) {
                currentCoeffs = s.coefficients
                startCoeffs = s.coefficients
                targetCoeffs = s.coefficients
                currentPreamp = s.preamp
                startPreamp = s.preamp
                targetPreamp = s.preamp
                rampRemainingFrames = 0
                rampTotalFrames = 0
            } else {
                // Live coefficient change: initiate 5ms linear interpolation smoothing
                val curP = currentPreamp
                if (rampRemainingFrames > 0 && rampTotalFrames > 0 && startCoeffs != null && targetCoeffs != null) {
                    val progress = (rampTotalFrames - rampRemainingFrames).toFloat() / rampTotalFrames
                    startCoeffs = interpolateCoefficientsSnapshot(startCoeffs!!, targetCoeffs!!, progress)
                    startPreamp = startPreamp + (targetPreamp - startPreamp) * progress
                } else {
                    startCoeffs = curCoeffs
                    startPreamp = curP
                }
                targetCoeffs = s.coefficients
                targetPreamp = s.preamp
                // 5ms ramp at current sample rate: e.g. 48000 * 0.005 = 240 frames
                val totalFrames = (sampleRate * 0.005f).toInt()
                rampTotalFrames = if (totalFrames > 0) totalFrames else 1
                rampRemainingFrames = rampTotalFrames
            }
            processedGeneration = s.generation
        }

        if (passthrough || s == null || !s.enabled) {
            out.put(inputBuffer)
        } else {
            when (encoding) {
                C.ENCODING_PCM_16BIT -> process16(inputBuffer, out, s)
                C.ENCODING_PCM_FLOAT -> processFloat(inputBuffer, out, s)
                else -> out.put(inputBuffer)
            }
        }
        out.flip()
    }

    private fun process16(input: ByteBuffer, output: ByteBuffer, s: Snapshot) {
        val chCount = channelCount
        val targets = targetCoeffs ?: s.coefficients
        val starts = startCoeffs ?: targets
        val filterStates = states

        if (chCount <= 0 || filterStates.size < chCount || targets.size < chCount || starts.size < chCount) {
            output.put(input)
            return
        }

        val bytesAvailable = input.remaining()
        val frameSize = chCount * 2
        val fullFramesCount = bytesAvailable / frameSize

        for (f in 0 until fullFramesCount) {
            val isRamping = rampRemainingFrames > 0 && rampTotalFrames > 0
            val t = if (isRamping) {
                val progress = (rampTotalFrames - rampRemainingFrames).toFloat() / rampTotalFrames
                rampRemainingFrames--
                progress
            } else {
                1f
            }

            val pPreamp = if (isRamping) {
                startPreamp + (targetPreamp - startPreamp) * t
            } else {
                targetPreamp
            }

            val invT = 1f - t

            for (ch in 0 until chCount) {
                val sampleShort = input.short
                val x = sampleShort / 32768f
                var y = x
                val chState = filterStates[ch]

                if (isRamping) {
                    val sCh = starts[ch]
                    val tCh = targets[ch]
                    for (b in 0 until EqBands.COUNT) {
                        val sc = sCh[b]
                        val tc = tCh[b]
                        val b0 = sc.b0 * invT + tc.b0 * t
                        val b1 = sc.b1 * invT + tc.b1 * t
                        val b2 = sc.b2 * invT + tc.b2 * t
                        val a1 = sc.a1 * invT + tc.a1 * t
                        val a2 = sc.a2 * invT + tc.a2 * t
                        y = chState[b].process(y, b0, b1, b2, a1, a2)
                    }
                } else {
                    val tCh = targets[ch]
                    for (b in 0 until EqBands.COUNT) {
                        y = chState[b].process(y, tCh[b])
                    }
                }

                val scaled = (y * pPreamp).coerceIn(-1f, 1f)
                val outShort = (scaled * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                output.putShort(outShort)
            }

            if (isRamping && rampRemainingFrames == 0) {
                currentCoeffs = targets
                currentPreamp = targetPreamp
            }
        }

        // Pass-through any unaligned trailing bytes
        if (input.hasRemaining()) {
            output.put(input)
        }
    }

    private fun processFloat(input: ByteBuffer, output: ByteBuffer, s: Snapshot) {
        val chCount = channelCount
        val targets = targetCoeffs ?: s.coefficients
        val starts = startCoeffs ?: targets
        val filterStates = states

        if (chCount <= 0 || filterStates.size < chCount || targets.size < chCount || starts.size < chCount) {
            output.put(input)
            return
        }

        val bytesAvailable = input.remaining()
        val frameSize = chCount * 4
        val fullFramesCount = bytesAvailable / frameSize

        for (f in 0 until fullFramesCount) {
            val isRamping = rampRemainingFrames > 0 && rampTotalFrames > 0
            val t = if (isRamping) {
                val progress = (rampTotalFrames - rampRemainingFrames).toFloat() / rampTotalFrames
                rampRemainingFrames--
                progress
            } else {
                1f
            }

            val pPreamp = if (isRamping) {
                startPreamp + (targetPreamp - startPreamp) * t
            } else {
                targetPreamp
            }

            val invT = 1f - t

            for (ch in 0 until chCount) {
                val x = input.float
                var y = if (x.isFinite()) x else 0f
                val chState = filterStates[ch]

                if (isRamping) {
                    val sCh = starts[ch]
                    val tCh = targets[ch]
                    for (b in 0 until EqBands.COUNT) {
                        val sc = sCh[b]
                        val tc = tCh[b]
                        val b0 = sc.b0 * invT + tc.b0 * t
                        val b1 = sc.b1 * invT + tc.b1 * t
                        val b2 = sc.b2 * invT + tc.b2 * t
                        val a1 = sc.a1 * invT + tc.a1 * t
                        val a2 = sc.a2 * invT + tc.a2 * t
                        y = chState[b].process(y, b0, b1, b2, a1, a2)
                    }
                } else {
                    val tCh = targets[ch]
                    for (b in 0 until EqBands.COUNT) {
                        y = chState[b].process(y, tCh[b])
                    }
                }

                val scaled = (y * pPreamp).coerceIn(-1f, 1f)
                output.putFloat(scaled)
            }

            if (isRamping && rampRemainingFrames == 0) {
                currentCoeffs = targets
                currentPreamp = targetPreamp
            }
        }

        // Pass-through any unaligned trailing bytes
        if (input.hasRemaining()) {
            output.put(input)
        }
    }

    private fun interpolateCoefficientsSnapshot(
        from: Array<Array<BiquadCoefficients>>,
        to: Array<Array<BiquadCoefficients>>,
        t: Float,
    ): Array<Array<BiquadCoefficients>> {
        val invT = 1f - t
        return Array(from.size) { ch ->
            Array(EqBands.COUNT) { b ->
                val f = from[ch][b]
                val tgt = to[ch][b]
                BiquadCoefficients(
                    b0 = f.b0 * invT + tgt.b0 * t,
                    b1 = f.b1 * invT + tgt.b1 * t,
                    b2 = f.b2 * invT + tgt.b2 * t,
                    a1 = f.a1 * invT + tgt.a1 * t,
                    a2 = f.a2 * invT + tgt.a2 * t,
                )
            }
        }
    }

    @Synchronized
    private fun rebuildSnapshot() {
        if (sampleRate <= 0 || channelCount <= 0) {
            snapshot = null
            return
        }

        val nyquistLimit = sampleRate * 0.45f
        val gains = desiredSettings.bandGainsDb

        val coefficients = Array(channelCount) {
            Array(EqBands.COUNT) { i ->
                val centerHz = EqBands.CENTER_HZ[i].toFloat()
                if (centerHz >= nyquistLimit) {
                    BiquadCoefficients.identity()
                } else {
                    BiquadCoefficients.peaking(
                        sampleRate = sampleRate,
                        centerHz = centerHz,
                        gainDb = gains.getOrElse(i) { 0f },
                        q = EqBands.Q,
                    )
                }
            }
        }

        val peakDb = EqGainCalculator.peakGainDb(gains, sampleRate)
        val autoPreampDb = if (peakDb > 0f) -peakDb - 0.5f else 0f
        val totalPreampDb = (desiredSettings.preampDb + autoPreampDb).coerceIn(-30f, 0f)
        val preampGain = 10.0.pow(totalPreampDb.toDouble() / 20.0).toFloat()

        val previous = snapshot
        if (previous == null ||
            previous.enabled != desiredSettings.enabled ||
            previous.preamp != preampGain ||
            previous.bandGainsDb != gains ||
            previous.sampleRate != sampleRate ||
            previous.channelCount != channelCount
        ) {
            snapshotGeneration++
        }

        snapshot = Snapshot(
            enabled = desiredSettings.enabled,
            preamp = preampGain,
            coefficients = coefficients,
            bandGainsDb = gains.toList(),
            sampleRate = sampleRate,
            channelCount = channelCount,
            generation = snapshotGeneration,
        )
    }

    override fun onFlush() {
        for (channel in states) {
            for (state in channel) {
                state.reset()
            }
        }
        rampRemainingFrames = 0
        rampTotalFrames = 0
        val s = snapshot
        if (s != null) {
            currentCoeffs = s.coefficients
            startCoeffs = s.coefficients
            targetCoeffs = s.coefficients
            currentPreamp = s.preamp
            startPreamp = s.preamp
            targetPreamp = s.preamp
            processedGeneration = s.generation
        } else {
            processedGeneration = -1L
        }
    }

    @Synchronized
    override fun onReset() {
        states = emptyArray()
        snapshot = null
        sampleRate = 0
        channelCount = 0
        encoding = C.ENCODING_INVALID
        passthrough = true
        processedGeneration = -1L
        rampRemainingFrames = 0
        rampTotalFrames = 0
        currentCoeffs = null
        startCoeffs = null
        targetCoeffs = null
        currentPreamp = 1f
        startPreamp = 1f
        targetPreamp = 1f
    }
}
