package xyz.draumaz.kuda.ui.timeline

import xyz.draumaz.kuda.data.DayTimeline
import xyz.draumaz.kuda.data.TimelineItem

private const val MAX_GAP_MS = 15 * 60 * 1000L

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
        var end = first.endMs
        while (index < items.size) {
            val next = items[index]
            if (next.kind != "visit" || next.startMs - end > MAX_GAP_MS || !first.samePlace(next)) break
            end = maxOf(end, next.endMs)
            index++
        }
        if (index == start + 1) {
            rows.add(first)
        } else {
            val parts = items.subList(start, index).toList()
            val place = parts.firstOrNull { it.userConfirmed } ?: first
            rows.add(place.copy(startMs = first.startMs, endMs = end, visitParts = parts))
        }
    }
    return copy(items = rows, summary = summary.copy(visitCount = rows.count { it.kind == "visit" }))
}
