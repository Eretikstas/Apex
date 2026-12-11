package app.aaps.plugins.learner

import app.aaps.plugins.learner.pkpd.ExponentialKernel
import app.aaps.plugins.learner.pkpd.PkPdParams
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

/**
 * The peak / DIA card on made-up nights: the basal runs as in the profile, one correction bolus at 01:00, glucose falls
 * by what the bolus does in a body with a given insulin curve. No meals unless a test adds them.
 */
class PeakDiaCardEngineTest {

    private val isf = 150.0
    private val basal = DoubleArray(24) { 0.30 }
    private val profilePeak = 35.0
    private val profileDia = 5.0

    private fun history(days: Int = 14, bolusU: Double = 0.5, body: PkPdParams = PkPdParams(profileDia, profilePeak), mealWithBolus: Double = 0.0): List<LearnerStep> {
        val kernel = ExponentialKernel()
        val n = days * 288
        val dose = DoubleArray(n)
        val meal = DoubleArray(n)
        for (d in 0 until days) {
            dose[d * 288 + 12] = bolusU
            meal[d * 288 + 12] = mealWithBolus
        }
        val steps = ArrayList<LearnerStep>(n)
        var bg = 180.0
        for (k in 0 until n) {
            if (k % 288 == 0) bg = 180.0
            var drop = 0.0
            for (j in 0..minOf(k, 72)) drop += dose[k - j] * kernel.actionAt(j * 5.0, body) * 5.0
            bg -= drop * isf
            val h = (k / 12) % 24
            steps += LearnerStep(
                time = 1_700_000_000_000L + k * 300_000L, hour = h, minute = (k % 12) * 5, bgMgdl = bg,
                insulinU = basal[h] * 5 / 60 + dose[k], mealG = meal[k], hypoG = 0.0, cannulaAgeH = 24.0
            )
        }
        return steps
    }

    private fun card(steps: List<LearnerStep>) = PeakDiaCardEngine.card(steps, basal, isf, profilePeak, profileDia)

    @Test
    fun `no bolus, nothing learned`() {
        val r = card(history(bolusU = 0.0))
        assertThat(r.accepted).isEqualTo(0L)
        assertThat(r.peakMin).isEqualTo(profilePeak)
        assertThat(r.diaH).isEqualTo(profileDia)
        assertThat(r.worthALook).isFalse()
    }

    @Test
    fun `corrections in clean windows teach it, within the bounds and the daily pace`() {
        val r = card(history(body = PkPdParams(6.0, 55.0)))
        assertThat(r.accepted).isGreaterThan(0L)
        assertThat(r.cleanSteps).isGreaterThan(0)
        assertThat(r.peakMin).isAtLeast(30.0)
        assertThat(r.peakMin).isAtMost(profilePeak + 20.0 * 14)
        assertThat(r.diaH).isAtLeast(3.0)
        assertThat(r.diaH).isAtMost(8.0)
    }

    @Test
    fun `a meal with the bolus blocks the window`() {
        val r = card(history(mealWithBolus = 20.0))
        assertThat(r.accepted).isEqualTo(0L)
        assertThat(r.peakMin).isEqualTo(profilePeak)
    }
}
