package cat.alysis.vhscam

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/** Stateful mono VHS microphone treatment. One instance belongs to one recording. */
class AudioDsp(
    private val sampleRate: Int = 48_000,
    cutoffHz: Float = 6_000f,
    private val wobbleDepth: Float = 0.0015f,
    private val wobbleHz: Float = 0.7f,
    private val hissLevel: Float = 0.004f,
    seed: Int = 0x564853,
) {
    private val alpha = (1.0 - exp(-2.0 * PI * cutoffHz / sampleRate)).toFloat()
    private val stages = FloatArray(4)
    private val random = Random(seed)
    private var phase = 0.0

    fun process(input: ShortArray, count: Int = input.size): ShortArray {
        val filtered = FloatArray(count)
        for (i in 0 until count) {
            var value = input[i] / 32768f
            for (stage in stages.indices) {
                stages[stage] += alpha * (value - stages[stage])
                value = stages[stage]
            }
            filtered[i] = value
        }

        val output = ShortArray(count)
        for (i in 0 until count) {
            val rate = 1.0 + wobbleDepth * sin(phase)
            val source = (i * rate).coerceIn(0.0, (count - 1).toDouble())
            val left = source.toInt()
            val fraction = (source - left).toFloat()
            val pitched = filtered[left] * (1f - fraction) + filtered[minOf(left + 1, count - 1)] * fraction
            val hiss = (random.nextFloat() * 2f - 1f) * hissLevel
            output[i] = ((pitched + hiss).coerceIn(-1f, 1f) * 32767f).toInt().toShort()
            phase += 2.0 * PI * wobbleHz / sampleRate
            if (phase >= 2.0 * PI) phase -= 2.0 * PI
        }
        return output
    }
}
