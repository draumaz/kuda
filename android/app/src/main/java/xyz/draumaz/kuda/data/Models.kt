package xyz.draumaz.kuda.data

data class RawPoint(
    val id: Long = 0,
    val deviceId: String,
    val recordedAtMs: Long,
    val lat: Double,
    val lon: Double,
    val accuracyM: Float? = null,
    val altitudeM: Double? = null,
    val speedMps: Float? = null,
    val bearingDeg: Float? = null,
    val activityType: String = "UNKNOWN",
    val activityConf: Int? = null,
    val batteryPct: Int? = null,
    val provider: String = "",
    val source: String = "android",
)

data class PlaceCandidate(
    val placeId: Long? = null,
    val name: String,
    val category: String,
    val address: String = "",
    val lat: Double,
    val lon: Double,
    val distanceM: Double = 0.0,
    val score: Double = 0.0,
    val provider: String = "osm",
)

data class TimelineItem(
    val id: Long,
    val kind: String, // "visit" | "move"
    val startMs: Long,
    val endMs: Long,
    val lat: Double,
    val lon: Double,
    val placeId: Long? = null,
    val placeName: String = "",
    val placeCategory: String = "",
    val placeAddress: String = "",
    val placeConfidence: Double = 0.0,
    val userConfirmed: Boolean = false,
    val activityMode: String = "",
    val distanceM: Double = 0.0,
    val polyline: List<Pair<Double, Double>> = emptyList(), // (lon, lat)
    val snappedPolyline: List<Pair<Double, Double>> = emptyList(),
    val pointCount: Int = 0,
    val candidates: List<PlaceCandidate> = emptyList(),
    val retroactiveUpdated: Int = 0,
    val visitParts: List<TimelineItem> = emptyList(),
) {
    val displayPolyline: List<Pair<Double, Double>>
        get() = if (snappedPolyline.size >= 2) snappedPolyline else polyline
}

data class DaySummary(
    val totalDistanceM: Double = 0.0,
    val movingDurationMs: Long = 0L,
    val visitCount: Int = 0,
    val pointCount: Int = 0,
)

data class StartingPlace(
    val name: String,
    val address: String,
    val category: String,
    val lat: Double,
    val lon: Double,
    val previousDay: Boolean,
)

data class DayTimeline(
    val date: String,
    val items: List<TimelineItem> = emptyList(),
    val summary: DaySummary = DaySummary(),
    val rawPointCount: Int = 0,
    val startingPlace: StartingPlace? = null,
)

data class CalendarDayStat(
    val pointCount: Int,
    val visitCount: Int,
    val distanceM: Double,
)

data class Place(
    val id: Long,
    val provider: String,
    val name: String,
    val category: String,
    val address: String = "",
    val lat: Double,
    val lon: Double,
    val radiusM: Double = 60.0,
    val isCustom: Boolean = false,
    val customLabel: String = "",
    val visitCount: Int = 0,
    val totalDwellMs: Long = 0L,
)

data class HeatmapCell(
    val lat: Double,
    val lon: Double,
    val weight: Int,
)

data class GeoBounds(
    val minLat: Double,
    val minLon: Double,
    val maxLat: Double,
    val maxLon: Double,
    val centerLat: Double,
    val centerLon: Double,
)

data class HeatmapData(
    val cells: List<HeatmapCell> = emptyList(),
    val totalPoints: Long = 0L,
    val exploredCells: Long = 0L,
    val cellSizeM: Double = 100.0,
    val recentBounds: GeoBounds? = null,
)

data class PingResult(
    val version: String,
    val totalPoints: Long,
    val totalVisits: Long,
    val totalPlaces: Long,
)

enum class TrackingPreset(
    val label: String,
    val subtitle: String,
    val balancedIntervalMs: Long,
    val balancedMaxDelayMs: Long,
    val balancedMinDistM: Float,
    val vehicleIntervalMs: Long,
    val vehicleMaxDelayMs: Long,
    val vehicleMinDistM: Float,
    val passiveMaxDelayMs: Long,
    val geofenceRadiusM: Float,
) {
    ULTRA_SAVER(
        label = "Ultra-Saver",
        subtitle = "Minimal GPS wakeups, ~0.5–1% daily battery",
        balancedIntervalMs = 120_000L,
        balancedMaxDelayMs = 300_000L,
        balancedMinDistM = 40f,
        vehicleIntervalMs = 45_000L,
        vehicleMaxDelayMs = 180_000L,
        vehicleMinDistM = 75f,
        passiveMaxDelayMs = 1_200_000L,
        geofenceRadiusM = 150f,
    ),
    BALANCED(
        label = "Balanced (Google-Like)",
        subtitle = "Hardware batching + geofence sleep, ~1–2% daily",
        balancedIntervalMs = 45_000L,
        balancedMaxDelayMs = 180_000L,
        balancedMinDistM = 20f,
        vehicleIntervalMs = 20_000L,
        vehicleMaxDelayMs = 120_000L,
        vehicleMinDistM = 40f,
        passiveMaxDelayMs = 900_000L,
        geofenceRadiusM = 120f,
    ),
    HIGH_DETAIL(
        label = "High-Detail",
        subtitle = "Crisper street curves & walks, slightly higher drain",
        balancedIntervalMs = 20_000L,
        balancedMaxDelayMs = 60_000L,
        balancedMinDistM = 10f,
        vehicleIntervalMs = 10_000L,
        vehicleMaxDelayMs = 45_000L,
        vehicleMinDistM = 20f,
        passiveMaxDelayMs = 600_000L,
        geofenceRadiusM = 90f,
    ),
}

enum class EngineMode(val label: String) {
    AUTO_GMS("Auto (Play Services + AOSP fallback)"),
    AOSP_ONLY("AOSP Only (LocationManager + SignificantMotion)"),
}

enum class TrackingState(val label: String) {
    STOPPED("Stopped"),
    STATIONARY_SLEEP("Stationary Sleep"),
    MOVING_BALANCED("Moving (Balanced)"),
    MOVING_VEHICLE("Moving (Vehicle)"),
}

enum class ThemeMode(val label: String) {
    SYSTEM("System"),
    DARK("Dark"),
    LIGHT("Light"),
}

data class KudaSettings(
    val serverUrl: String = "",
    val authToken: String = "",
    val deviceName: String = "",
    val trackingEnabled: Boolean = true,
    val wifiOnlySync: Boolean = false,
    val preset: TrackingPreset = TrackingPreset.BALANCED,
    val engineMode: EngineMode = EngineMode.AUTO_GMS,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = true,
    val imperialUnits: Boolean = true,
    val onboardingDone: Boolean = false,
)
