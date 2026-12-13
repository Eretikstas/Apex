package app.aaps.ui.compose.overview.ring

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RingClockLogicTest {

    private val midnight = 1_000_000_000L
    private fun at(minute: Int) = midnight + minute * 60_000L

    @Test
    fun midnightIsAtTheTopAndTheDayRunsClockwise() {
        assertEquals(-90.0, RingClockLogic.angleDeg(0.0))
        assertEquals(0.0, RingClockLogic.angleDeg(6 * 60.0))
        assertEquals(90.0, RingClockLogic.angleDeg(12 * 60.0))
    }

    @Test
    fun higherGlucoseIsFurtherOutAndTheEdgesHold() {
        assertEquals(100f, RingClockLogic.radius(20.0, 100f, 200f))
        assertEquals(200f, RingClockLogic.radius(400.0, 100f, 200f))
        assertTrue(RingClockLogic.radius(180.0, 100f, 200f) > RingClockLogic.radius(70.0, 100f, 200f))
    }

    @Test
    fun aTapGivesTheHourUnderIt() {
        // Middle at (100, 100): straight up is 0 h, right 6 h, down 12 h, left 18 h.
        assertEquals(0, RingClockLogic.hourAt(101f, 10f, 100f, 100f))
        assertEquals(6, RingClockLogic.hourAt(190f, 101f, 100f, 100f))
        assertEquals(12, RingClockLogic.hourAt(99f, 190f, 100f, 100f))
        assertEquals(18, RingClockLogic.hourAt(10f, 99f, 100f, 100f))
        assertEquals(23, RingClockLogic.hourAt(99f, 10f, 100f, 100f))
    }

    @Test
    fun onlyTodaysValuesInTimeOrder() {
        val points = RingClockLogic.points(
            listOf(at(30) to 120.0, at(-5) to 100.0, at(10) to 110.0, at(20) to 0.0, at(24 * 60) to 90.0),
            midnight
        )
        assertEquals(listOf(ClockPoint(10, 110.0), ClockPoint(30, 120.0)), points)
    }

    @Test
    fun predictionTakesTheCarbLineFirstAndOnlyTwoHours() {
        val now = at(600)
        val series = mapOf(
            "IOBPrediction" to listOf(at(605) to 100.0),
            "COBPrediction" to listOf(at(605) to 150.0, at(720) to 160.0, at(725) to 170.0, at(590) to 140.0)
        )
        assertEquals(listOf(ClockPoint(605, 150.0), ClockPoint(720, 160.0)), RingClockLogic.prediction(series, now, midnight))
        assertEquals(listOf(ClockPoint(605, 100.0)), RingClockLogic.prediction(series - "COBPrediction", now, midnight))
        assertEquals(emptyList(), RingClockLogic.prediction(emptyMap(), now, midnight))
    }

    @Test
    fun hourWindowIsOneHour() {
        assertEquals(at(14 * 60) to at(15 * 60), RingClockLogic.hourWindow(14, midnight))
    }
}
