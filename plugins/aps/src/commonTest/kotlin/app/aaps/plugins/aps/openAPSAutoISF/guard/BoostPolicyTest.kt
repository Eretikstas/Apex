package app.aaps.plugins.aps.openAPSAutoISF.guard

import kotlin.test.Test
import kotlin.test.assertEquals

class BoostPolicyTest {

    private val none = AutoIsfGuardInput()

    @Test
    fun boostsActWhenNothingHoldsThemBack() {
        assertEquals(BoostPolicy.Block.NONE, BoostPolicy.block(none, CalmReason.NONE, basalStop = false))
        assertEquals(BoostPolicy.Block.NONE, BoostPolicy.block(none.copy(minutesSinceLow = 46), CalmReason.NONE, basalStop = false))
    }

    @Test
    fun aRecentLowStopsTheBoostsWithEveryProtectionSwitchOff() {
        assertEquals(BoostPolicy.Block.RECENT_LOW, BoostPolicy.block(none.copy(minutesSinceLow = 0), CalmReason.NONE, basalStop = false))
        assertEquals(BoostPolicy.Block.RECENT_LOW, BoostPolicy.block(none.copy(minutesSinceLow = 45), CalmReason.NONE, basalStop = false))
    }

    @Test
    fun everyProtectionStopsTheBoosts() {
        // All combinations of the four protections: as soon as one acts, the boosts are off.
        for (calm in CalmReason.entries) for (basalStop in listOf(false, true)) for (stacking in listOf(false, true)) for (low in listOf(null, 10L)) {
            val block = BoostPolicy.block(none.copy(minutesSinceLow = low), calm, basalStop, stacking)
            val anyProtection = calm != CalmReason.NONE || basalStop || stacking || low != null
            assertEquals(anyProtection, block != BoostPolicy.Block.NONE, "calm=$calm basalStop=$basalStop stacking=$stacking low=$low")
        }
    }

    @Test
    fun theBasalCeilingHoldsTheBoostsTogether() {
        // Profile 1.0 U/h, autosens 1.2, AIMI 1.2, NGR 1.1 = 1.58 U/h: held at 1.3 U/h.
        assertEquals(1.3, BoostPolicy.capBasal(1.58, profileBasal = 1.0, autosensBasal = 1.2), 1e-9)
        // Under the ceiling nothing changes.
        assertEquals(1.25, BoostPolicy.capBasal(1.25, profileBasal = 1.0, autosensBasal = 1.0), 1e-9)
        // Autosens alone above x1.3 is stock AutoISF: not cut, but the boosts add nothing on top of it.
        assertEquals(1.4, BoostPolicy.capBasal(1.4, profileBasal = 1.0, autosensBasal = 1.4), 1e-9)
        assertEquals(1.4, BoostPolicy.capBasal(1.6, profileBasal = 1.0, autosensBasal = 1.4), 1e-9)
        // A lower basal is never raised.
        assertEquals(0.5, BoostPolicy.capBasal(0.5, profileBasal = 1.0, autosensBasal = 1.0), 1e-9)
    }
}
