package xyz.draumaz.kuda.ui.components

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

object FormatUtils {
    private val timeFmt = DateTimeFormatter.ofPattern("h:mm a", Locale.getDefault())
    private val dateFmt = DateTimeFormatter.ofPattern("EEE, MMM d", Locale.getDefault())

    fun formatTime(ms: Long): String =
        Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(timeFmt)

    fun formatDuration(ms: Long): String {
        val mins = (ms / 60_000L).coerceAtLeast(1L)
        if (mins < 60) return "${mins} min"
        val h = mins / 60
        val m = mins % 60
        return if (m == 0L) "${h} hr" else "${h} hr ${m} min"
    }

    fun formatDistance(meters: Double, imperial: Boolean): String {
        if (imperial) {
            val miles = meters / 1609.344
            return if (miles < 0.2) "${(meters * 3.28084).roundToInt()} ft"
            else String.format(Locale.getDefault(), if (miles >= 10) "%.1f mi" else "%.2f mi", miles)
        }
        return if (meters < 1000) "${meters.roundToInt()} m"
        else {
            val km = meters / 1000.0
            String.format(Locale.getDefault(), if (km >= 10) "%.1f km" else "%.2f km", km)
        }
    }

    fun formatDateLabel(date: LocalDate): String {
        val today = LocalDate.now()
        return when (date) {
            today -> "Today"
            today.minusDays(1) -> "Yesterday"
            else -> date.format(dateFmt)
        }
    }
}
