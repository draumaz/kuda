package xyz.draumaz.kuda.ui.timeline

import xyz.draumaz.kuda.data.Place
import xyz.draumaz.kuda.data.StartingPlace
import xyz.draumaz.kuda.data.TimelineItem
import xyz.draumaz.kuda.tracking.PointFilter

internal fun TimelineItem.routeStart() = polyline.firstOrNull() ?: snappedPolyline.firstOrNull()

internal fun TimelineItem.knownStarts(places: List<Place>): List<Pair<Place, Double>> {
    val start = routeStart()
    return places.filter { it.isCustom || it.visitCount > 0 }.map { place ->
        val distance = start?.let { (lon, lat) ->
            PointFilter.haversineMeters(lat, lon, place.lat, place.lon)
        } ?: Double.POSITIVE_INFINITY
        place to distance
    }.sortedBy { it.second }
}

internal fun TimelineItem.nearestStart(places: List<Place>): StartingPlace? {
    val place = knownStarts(places).firstOrNull { it.second <= 250.0 }?.first ?: return null
    return StartingPlace(place.name, place.address, place.customLabel.ifBlank { place.category },
        place.lat, place.lon, previousDay = false)
}
