package app.aaps.pump.apex.scenario

import app.aaps.pump.apex.ApexConst
import app.aaps.core.interfaces.pump.emulator.EmulatedCommand
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout

/** AAPS's basal profile written into the pump, on the JVM against the emulator. */
@Timeout(120)
class ApexProfileScenarioTest {

    private val rig = EmulatorRig()

    @AfterEach
    fun down() = rig.close()

    @Test
    fun aProfileIsWrittenMadeActiveAndReadBack() {
        assertTrue(rig.connect())
        rig.emulator.pump.activeProfile = 3
        val rates = DoubleArray(48) { if (it < 12) 0.5 else 0.825 }
        assertNull(rig.basalProfiles.writeBasalProfile(rates))
        assertEquals(ApexConst.DRIVER_PROFILE_INDEX, rig.emulator.pump.activeProfile)
        // 0.025 U/h a step.
        assertEquals(rates.map { Math.round(it / 0.025).toInt() }, rig.emulator.pump.profiles[ApexConst.DRIVER_PROFILE_INDEX].toList())
        val read = rig.pumpState.profiles!!.rates[ApexConst.DRIVER_PROFILE_INDEX]
        rates.forEachIndexed { slot, rate -> assertEquals(rate, read[slot], 1e-9) }
    }

    /** The pump took the profile and its answer was lost: the read back says so, and it is no failure. */
    @Test
    fun aProfileWhoseAnswerIsLostIsReadBack() {
        assertTrue(rig.connect())
        rig.emulator.pump.activeProfile = ApexConst.DRIVER_PROFILE_INDEX
        rig.emulator.loseAnswer(EmulatedCommand.BASAL_PROFILE)
        val rates = DoubleArray(48) { if (it < 12) 0.5 else 0.825 }
        assertNull(rig.basalProfiles.writeBasalProfile(rates))
        assertEquals(rates.map { Math.round(it / 0.025).toInt() }, rig.emulator.pump.profiles[ApexConst.DRIVER_PROFILE_INDEX].toList())
    }

    /** The command itself was lost: the pump still holds the old profile, and the write is a failure. */
    @Test
    fun aProfileThatNeverReachedThePumpFails() {
        assertTrue(rig.connect())
        rig.emulator.pump.activeProfile = ApexConst.DRIVER_PROFILE_INDEX
        val before = rig.emulator.pump.profiles[ApexConst.DRIVER_PROFILE_INDEX].toList()
        rig.emulator.loseCommand(EmulatedCommand.BASAL_PROFILE)
        assertNotNull(rig.basalProfiles.writeBasalProfile(DoubleArray(48) { 1.225 }))
        assertEquals(before, rig.emulator.pump.profiles[ApexConst.DRIVER_PROFILE_INDEX].toList())
    }
}
