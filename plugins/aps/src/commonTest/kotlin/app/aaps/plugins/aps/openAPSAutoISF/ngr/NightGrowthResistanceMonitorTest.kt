package app.aaps.plugins.aps.openAPSAutoISF.ngr

import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlin.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NightGrowthResistanceMonitorTest {

    private val zone = TimeZone.UTC

    private fun config(enabled: Boolean = true, age: Int = 14) = NGRConfig(
        enabled = enabled,
        pediatricAgeYears = age,
        nightStart = LocalTime(22, 0),
        nightEnd = LocalTime(6, 0),
        minRiseSlope = 4.0,
        minDurationMin = 30,
        minEventualOverTarget = 15,
        allowSMBBoostFactor = 1.3,
        allowBasalBoostFactor = 1.2,
        maxSMBClampU = 0.5,
        extraIobPer30Min = 0.5,
        decayMinutes = 30
    )

    /** A slow rise of 5 mg/dL per 5 min without carbs, starting at the given hour. Returns every result. */
    private fun rise(monitor: DefaultNightGrowthResistanceMonitor, hour: Int, steps: Int, cfg: NGRConfig): List<NGRResult> {
        val start = LocalDateTime(2026, 1, 10, hour, 0).toInstant(zone).toEpochMilliseconds()
        return (0 until steps).map { i ->
            val bg = 130.0 + 5.0 * i
            monitor.evaluate(
                now = Instant.fromEpochMilliseconds(start + i * 300_000L),
                bg = bg, delta = 5.0, shortAvgDelta = 5.0, longAvgDelta = 5.0,
                eventualBG = bg + 60.0, targetBG = 100.0, iob = 0.5, cob = 0.0, react = bg,
                isMealActive = false, config = cfg
            )
        }
    }

    @Test
    fun nightRiseIsConfirmedAndBoosts() {
        val last = rise(DefaultNightGrowthResistanceMonitor(zone), 1, 10, config()).last()
        assertEquals(NGRState.CONFIRMED, last.state)
        assertTrue(last.smbMultiplier > 1.0)
        assertTrue(last.basalMultiplier > 1.0)
        assertTrue(last.extraIOBHeadroomU > 0.0)
    }

    @Test
    fun dayRiseDoesNothing() {
        val results = rise(DefaultNightGrowthResistanceMonitor(zone), 14, 10, config())
        assertTrue(results.all { it.state == NGRState.INACTIVE && it.smbMultiplier == 1.0 && it.basalMultiplier == 1.0 })
    }

    @Test
    fun offOrAdultDoesNothing() {
        assertTrue(rise(DefaultNightGrowthResistanceMonitor(zone), 1, 10, config(enabled = false)).all { it.state == NGRState.INACTIVE })
        assertTrue(rise(DefaultNightGrowthResistanceMonitor(zone), 1, 10, config(age = 18)).all { it.state == NGRState.INACTIVE })
    }

    @Test
    fun boostFadesWhenRiseStops() {
        val monitor = DefaultNightGrowthResistanceMonitor(zone)
        val cfg = config()
        val active = rise(monitor, 1, 10, cfg).last()
        val t = LocalDateTime(2026, 1, 10, 1, 55).toInstant(zone).toEpochMilliseconds()
        val flat = monitor.evaluate(
            now = Instant.fromEpochMilliseconds(t), bg = 180.0, delta = 0.0, shortAvgDelta = 0.0, longAvgDelta = 1.0,
            eventualBG = 180.0, targetBG = 100.0, iob = 1.0, cob = 0.0, react = 180.0, isMealActive = false, config = cfg
        )
        assertEquals(NGRState.DECAY, flat.state)
        assertTrue(flat.smbMultiplier in 1.0..active.smbMultiplier)
        val later = monitor.evaluate(
            now = Instant.fromEpochMilliseconds(t + 40 * 60_000L), bg = 180.0, delta = 0.0, shortAvgDelta = 0.0, longAvgDelta = 0.0,
            eventualBG = 180.0, targetBG = 100.0, iob = 1.0, cob = 0.0, react = 180.0, isMealActive = false, config = cfg
        )
        assertEquals(NGRState.INACTIVE, later.state)
        assertEquals(1.0, later.smbMultiplier)
    }
}
