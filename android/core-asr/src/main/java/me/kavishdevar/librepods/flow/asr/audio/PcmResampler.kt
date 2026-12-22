package me.kavishdevar.librepods.flow.asr.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Turns sound of any rate (AirPods send 48 kHz) into the 16 kHz mono the speech engines want, piece
 * by piece without a seam between pieces.
 *
 * Sounds above 8 kHz do not fit in 16 kHz audio. Picking every third sample without removing them
 * first folds them back into the voice as a harsh hiss, which blurs s, f and t sounds. So each output
 * sample is a weighted average (a windowed-sinc low-pass filter) of the input around it.
 */
class StreamingResampler {
    private var rate = 0
    private var ratio = 1.0
    private var reach = 0
    private var weights: Array<FloatArray> = emptyArray()
    private var held = FloatArray(0)
    private var position = 0.0

    fun reset() {
        rate = 0
        held = FloatArray(0)
    }

    /** Converts one piece. With [last], also gives out the few samples still waiting for what comes next. */
    fun process(pcm16Le: ByteArray, inputSampleRate: Int, inputChannels: Int, last: Boolean = false): ByteArray {
        val mono = toMono(pcm16Le, inputChannels.coerceIn(1, 2))
        val sourceRate = inputSampleRate.coerceIn(8_000, 192_000)
        if (sourceRate == AudioFormatSpec.SAMPLE_RATE) return toBytes(mono, mono.size)
        if (sourceRate != rate) prepare(sourceRate)

        val realEnd = held.size + mono.size
        val input = held.copyOf(realEnd + if (last) reach + 1 else 0)
        mono.copyInto(input, held.size)

        val out = FloatArray(max(0, ceil((realEnd - position) / ratio).toInt()) + 1)
        var count = 0
        while (position < realEnd && position + reach < input.size) {
            var whole = position.toInt()
            var phase = ((position - whole) * PHASES).roundToInt()
            if (phase == PHASES) {
                phase = 0
                whole++
            }
            val row = weights[phase]
            var sum = 0f
            for (k in row.indices) {
                val at = whole - reach + 1 + k
                if (at >= 0 && at < input.size) sum += input[at] * row[k]
            }
            out[count++] = sum
            position += ratio
        }

        val keepFrom = max(0, min(realEnd, position.toInt() - reach))
        held = input.copyOfRange(keepFrom, realEnd)
        position -= keepFrom
        return toBytes(out, count)
    }

    private fun prepare(sourceRate: Int) {
        rate = sourceRate
        ratio = sourceRate.toDouble() / AudioFormatSpec.SAMPLE_RATE
        val cutoff = 0.45 * min(sourceRate, AudioFormatSpec.SAMPLE_RATE) / sourceRate
        reach = ceil(16 * max(1.0, ratio)).toInt()
        weights = Array(PHASES) { phase ->
            val row = FloatArray(reach * 2) { k ->
                val distance = (k - reach + 1) - phase.toDouble() / PHASES
                val x = 2 * PI * cutoff * distance
                val sinc = if (x == 0.0) 1.0 else sin(x) / x
                val window = 0.5 + 0.5 * cos(PI * (distance / reach).coerceIn(-1.0, 1.0))
                (sinc * window).toFloat()
            }
            val total = row.sum()
            FloatArray(row.size) { row[it] / total }
        }
        held = FloatArray(0)
        position = 0.0
    }

    private fun toMono(pcm16Le: ByteArray, channels: Int): FloatArray {
        val samples = ByteBuffer.wrap(pcm16Le).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        return FloatArray(samples.remaining() / channels) { i ->
            if (channels == 1) samples[i].toFloat() else (samples[2 * i] + samples[2 * i + 1]) * 0.5f
        }
    }

    private fun toBytes(samples: FloatArray, count: Int): ByteArray {
        val out = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until count) {
            out.putShort(samples[i].roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
        }
        return out.array()
    }

    private companion object {
        const val PHASES = 256
    }
}

/** Converts one complete piece of sound to 16 kHz mono. */
object PcmResampler {
    fun to16kMono(inputPcm16Le: ByteArray, inputSampleRate: Int, inputChannels: Int): ByteArray =
        StreamingResampler().process(inputPcm16Le, inputSampleRate, inputChannels, last = true)
}
