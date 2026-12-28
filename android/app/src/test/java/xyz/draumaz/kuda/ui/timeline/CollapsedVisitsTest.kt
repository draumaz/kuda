package xyz.draumaz.kuda.ui.timeline

import org.junit.Assert.assertEquals
import org.junit.Test
import xyz.draumaz.kuda.data.DayTimeline
import xyz.draumaz.kuda.data.TimelineItem

class CollapsedVisitsTest {
    private val minute = 60_000L
    private val first = TimelineItem(1, "visit", 0, 162 * minute, 1.0, 2.0, placeName = "Home", placeAddress = "A")
    private val next = first.copy(id = 2, startMs = 170 * minute, endMs = 196 * minute, userConfirmed = true)

    @Test fun groupsShortGapsWithoutLosingOriginals() {
        val day = DayTimeline("test", listOf(first, next)).collapseVisits()
        val row = day.items.single()
        assertEquals(1, day.summary.visitCount)
        assertEquals(next.id, row.id)
        assertEquals(196 * minute, row.endMs - row.startMs)
        assertEquals(listOf(first, next), row.visitParts)
    }

    @Test fun groupsConfirmedOvernightStayAcross54MinuteGap() {
        val evening = first.copy(userConfirmed = true)
        val overnight = next.copy(startMs = 216 * minute, endMs = 583 * minute)
        fun rows(vararg items: TimelineItem) = DayTimeline("test", items.toList()).collapseVisits().items
        val row = rows(evening, overnight).single()
        assertEquals(listOf(evening, overnight), row.visitParts)
        assertEquals(overnight.endMs, row.endMs)
        assertEquals(2, rows(evening, overnight.copy(startMs = 223 * minute)).size)
        assertEquals(2, rows(evening, overnight.copy(placeAddress = "B")).size)
        assertEquals(3, rows(evening, first.copy(id = 3, kind = "move"), overnight).size)
    }

    @Test fun respectsTripsGapsAndDifferentAddresses() {
        for (other in listOf(next.copy(startMs = 178 * minute), next.copy(placeAddress = "B"))) {
            assertEquals(2, DayTimeline("test", listOf(first, other)).collapseVisits().items.size)
        }
        val trip = first.copy(id = 3, kind = "move")
        assertEquals(3, DayTimeline("test", listOf(first, trip, next)).collapseVisits().items.size)
    }

    @Test fun previousDayOriginIgnoresTheSameOvernightTripAndStopsAtInterveningTravel() {
        val trip = first.copy(id = 3, kind = "move", startMs = 200 * minute, endMs = 240 * minute)
        val previous = DayTimeline("previous", listOf(first, trip))
        assertEquals("Home", previous.lastPlaceBefore(trip)?.name)
        val away = next.copy(kind = "move")
        assertEquals(null, previous.copy(items = listOf(first, away, trip)).lastPlaceBefore(trip))
    }
}
