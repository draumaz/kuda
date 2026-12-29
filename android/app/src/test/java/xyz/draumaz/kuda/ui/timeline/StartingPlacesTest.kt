package xyz.draumaz.kuda.ui.timeline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import xyz.draumaz.kuda.data.Place
import xyz.draumaz.kuda.data.TimelineItem

class StartingPlacesTest {
    private val trip = TimelineItem(1, "move", 0, 1000, 4.0, 5.0, polyline = listOf(2.0 to 1.0, 5.0 to 4.0))
    private val home = Place(1, "custom", "Home", "home", lat = 1.001, lon = 2.0, isCustom = true)

    @Test fun findsNearestKnownPlaceAtDepartureIgnoringUnusedSuggestions() {
        val shop = home.copy(id = 2, name = "Shop", lat = 1.0, isCustom = false)
        val park = shop.copy(id = 3, name = "Park", lat = 1.002, visitCount = 1)
        assertEquals("Home", trip.nearestStart(listOf(park, shop, home))?.name)
        assertEquals("Park", trip.nearestStart(listOf(shop, park))?.name)
    }

    @Test fun doesNotGuessFromTripMidpointOrDistantPlaces() {
        assertNull(trip.nearestStart(listOf(home.copy(lat = 1.003))))
        assertNull(trip.copy(polyline = emptyList()).nearestStart(listOf(home.copy(lat = 4.0, lon = 5.0))))
    }
}
