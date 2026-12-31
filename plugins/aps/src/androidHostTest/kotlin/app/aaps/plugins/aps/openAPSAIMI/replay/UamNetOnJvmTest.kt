package app.aaps.plugins.aps.openAPSAIMI.replay

import app.aaps.plugins.aps.openAPSAIMI.ml.UamTfliteCorpus
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The model run in Kotlin must give what TensorFlow Lite gave on a real phone.
 *
 * The corpus is the one captured from Android arm64: 67 vectors of eighteen inputs and the word the
 * phone answered. A replay is only worth reading if this holds, so the bench asserts it here rather
 * than trusting the arithmetic.
 */
class UamNetOnJvmTest {

    @Test
    fun itAnswersWhatThePhoneAnswered() {
        val net = UamNetOnJvm(UamTfliteCorpus.modelBytes)
        var worst = 0.0f
        var worstRow = -1
        for ((index, row) in UamTfliteCorpus.rows.withIndex()) {
            val inputs = FloatArray(UamTfliteCorpus.INPUTS) { Float.fromBits(row[it]) }
            val expected = Float.fromBits(row[UamTfliteCorpus.INPUTS])
            val gap = abs(net.predict(inputs) - expected)
            if (gap > worst) {
                worst = gap
                worstRow = index
            }
        }
        // The gap is only the order the sums are added in: a dose is rounded to the pump's step,
        // which is 0.05 U, so a millionth of a unit cannot change what is given.
        assertTrue(worst < 1e-4f, "vector $worstRow is off by $worst U")
    }
}
