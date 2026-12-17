package ua.ppsmonitor

import org.junit.Assert.assertEquals
import org.junit.Test

class AlertsTest {
    private val levels = listOf(30, 15, 5)

    /** Feeds charge readings in order and returns the levels announced. */
    private fun run(vararg socs: Double): List<Int> {
        var announced = Alerts.NONE
        val out = mutableListOf<Int>()
        for (soc in socs) {
            val (level, next) = Alerts.battery(levels, soc, announced)
            if (level != null) out += level
            announced = next
        }
        return out
    }

    @Test fun eachLevelOnceOnTheWayDown() = assertEquals(listOf(30, 15, 5), run(50.0, 31.0, 30.0, 29.0, 20.0, 15.0, 14.0, 6.0, 5.0, 1.0))

    @Test fun startingLowAnnouncesOnlyTheLowestReached() = assertEquals(listOf(15), run(12.0, 11.0))

    @Test fun smallBounceDoesNotRepeat() = assertEquals(listOf(30, 15), run(16.0, 15.0, 17.0, 19.0, 15.0, 14.0))

    @Test fun reArmsAfterCharging() = assertEquals(listOf(15, 15, 30), run(15.0, 21.0, 15.0, 40.0, 30.0))

    @Test fun noLevelsNoAlerts() = assertEquals(Alerts.NONE, Alerts.battery(emptyList(), 3.0, Alerts.NONE).second)

    @Test fun linkGrace() {
        assertEquals(3 * 60000L, Alerts.linkGraceMs(0))
        assertEquals(12 * 60000L, Alerts.linkGraceMs(10))
    }
}
