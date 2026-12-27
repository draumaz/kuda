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

    @Test fun respectsTripsGapsAndDifferentAddresses() {
        for (other in listOf(next.copy(startMs = 178 * minute), next.copy(placeAddress = "B"))) {
            assertEquals(2, DayTimeline("test", listOf(first, other)).collapseVisits().items.size)
        }
        val trip = first.copy(id = 3, kind = "move")
        assertEquals(3, DayTimeline("test", listOf(first, trip, next)).collapseVisits().items.size)
    }
}
