package xyz.draumaz.kuda.ui.timeline

import xyz.draumaz.kuda.data.DayTimeline
import xyz.draumaz.kuda.data.StartingPlace
import xyz.draumaz.kuda.data.TimelineItem

private const val MAX_GAP_MS = 15 * 60 * 1000L
private const val CONFIRMED_GAP_MS = 60 * 60 * 1000L

private fun TimelineItem.samePlace(other: TimelineItem): Boolean =
    (placeId != null && placeId > 0 && placeId == other.placeId) ||
        (placeName.isNotBlank() && placeAddress.isNotBlank() &&
            placeName.trim().equals(other.placeName.trim(), ignoreCase = true) &&
            placeAddress.trim().equals(other.placeAddress.trim(), ignoreCase = true))

// Group for display only. Keep original records for editing and deletion.
internal fun DayTimeline.collapseVisits(): DayTimeline {
    val rows = mutableListOf<TimelineItem>()
    var index = 0
    while (index < items.size) {
        val first = items[index++]
        if (first.kind != "visit") {
            rows.add(first)
            continue
        }
        val start = index - 1
        var latest = first
        while (index < items.size) {
            val next = items[index]
            if (next.kind != "visit" || !first.samePlace(next)) break
            val maxGap = if (latest.userConfirmed && next.userConfirmed) CONFIRMED_GAP_MS else MAX_GAP_MS
            if (next.startMs - latest.endMs > maxGap) break
            if (next.endMs > latest.endMs) latest = next
            index++
        }
        if (index == start + 1) {
            rows.add(first)
        } else {
            val parts = items.subList(start, index).toList()
            val place = parts.firstOrNull { it.userConfirmed } ?: first
            rows.add(place.copy(startMs = first.startMs, endMs = latest.endMs, visitParts = parts))
        }
    }
    return copy(items = rows, summary = summary.copy(visitCount = rows.count { it.kind == "visit" }))
}

// Compatibility with day responses cached or served before starting_place existed.
internal fun DayTimeline.lastPlaceBefore(move: TimelineItem): StartingPlace? {
    val last = items.filter { it.id != move.id && it.endMs <= move.startMs }
        .maxWithOrNull(compareBy<TimelineItem> { it.endMs }.thenBy { it.startMs }.thenBy { it.id })
        ?: return null
    if (last.kind != "visit") return null
    return StartingPlace(last.placeName, last.placeAddress, last.placeCategory, last.lat, last.lon, previousDay = true)
}
