package cat.alysis.vhscam

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

class AudioDspTest {
    @Test
    fun lowPassPassesOneKilohertzAndAttenuatesTwelveKilohertz() {
        val inputRms = 0.5 / sqrt(2.0)
        val oneKhz = rms(processTone(1_000.0))
        val twelveKhz = rms(processTone(12_000.0))
        val twelveKhzAttenuationDb = 20.0 * log10(twelveKhz / inputRms)

        assertTrue("1 kHz should retain at least 70% amplitude, got $oneKhz", oneKhz > inputRms * 0.7)
        assertTrue("12 kHz attenuation must be at least 20 dB, got $twelveKhzAttenuationDb dB", twelveKhzAttenuationDb <= -20.0)
    }

    private fun processTone(frequency: Double): ShortArray {
        val sampleRate = 48_000
        val samples = ShortArray(sampleRate) { i ->
            (sin(2.0 * PI * frequency * i / sampleRate) * 0.5 * Short.MAX_VALUE).toInt().toShort()
        }
        return AudioDsp(sampleRate, wobbleDepth = 0f, hissLevel = 0f).process(samples)
    }

    private fun rms(samples: ShortArray): Double {
        val settled = samples.drop(2_000)
        return sqrt(settled.sumOf { (it / 32768.0) * (it / 32768.0) } / settled.size)
    }
}
