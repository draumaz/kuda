package xyz.draumaz.kuda.tracking

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.Location
import android.os.BatteryManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import xyz.draumaz.kuda.data.EngineMode
import xyz.draumaz.kuda.data.KudaSettings
import xyz.draumaz.kuda.data.LocalQueueDb
import xyz.draumaz.kuda.data.RawPoint
import xyz.draumaz.kuda.data.SettingsStore
import xyz.draumaz.kuda.data.TrackingPreset
import xyz.draumaz.kuda.data.TrackingState

data class TrackerDiagnostics(
    val state: TrackingState = TrackingState.STOPPED,
    val engineName: String = "",
    val lastFixTimeMs: Long = 0L,
    val lastFixLat: Double = 0.0,
    val lastFixLon: Double = 0.0,
    val lastFixAccuracyM: Float = 0f,
    val lastActivity: String = "UNKNOWN",
    val pendingQueueCount: Int = 0,
    val lastSyncTimeMs: Long = 0L,
    val lastSyncStatus: String = "Not synced yet",
)

/** Pure state transition logic extracted for unit testing (red-light guard, sleep, wakeup). */
object TrackerStateMachine {
    const val STILL_CONFIRM_MS = 2 * 60_000L
    const val STATIONARY_CLUSTER_RADIUS_M = 40.0
    const val STATIONARY_FIX_SPAN_MS = 4 * 60_000L
    const val VEHICLE_SPEED_MPS = 6.5f

    data class TransitionInput(
        val currentState: TrackingState,
        val activityType: String,
        val stillSinceMs: Long,
        val nowMs: Long,
        val recentSpeedMps: Float?,
        val stationaryClusterCount: Int,
        val stationaryClusterSpanMs: Long,
    )

    data class TransitionDecision(
        val nextState: TrackingState,
        val enterSleep: Boolean = false,
        val exitSleep: Boolean = false,
    )

    fun evaluate(input: TransitionInput): TransitionDecision {
        // A missed activity exit can leave WALKING latched well after arrival.
        // Require the server's default four-minute dwell before overriding it.
        val clusterConfirmed = input.stationaryClusterCount >= 3 &&
            input.stationaryClusterSpanMs >= STATIONARY_FIX_SPAN_MS &&
            (input.recentSpeedMps ?: 0f) < 1f
        if (clusterConfirmed) {
            return TransitionDecision(
                nextState = TrackingState.STATIONARY_SLEEP,
                enterSleep = input.currentState != TrackingState.STATIONARY_SLEEP,
            )
        }
        // Explicit moving activity wakes from sleep or escalates to vehicle.
        if (input.activityType == "IN_VEHICLE" || (input.recentSpeedMps ?: 0f) >= VEHICLE_SPEED_MPS) {
            return TransitionDecision(
                nextState = TrackingState.MOVING_VEHICLE,
                exitSleep = input.currentState == TrackingState.STATIONARY_SLEEP,
            )
        }
        if (input.activityType == "WALKING" || input.activityType == "RUNNING" || input.activityType == "ON_BICYCLE") {
            val next = if (input.currentState == TrackingState.MOVING_VEHICLE && input.activityType == "WALKING") {
                TrackingState.MOVING_BALANCED
            } else {
                TrackingState.MOVING_BALANCED
            }
            return TransitionDecision(
                nextState = next,
                exitSleep = input.currentState == TrackingState.STATIONARY_SLEEP,
            )
        }
        // Red-light guard: STILL must persist >= 2 min before dropping into geofence sleep.
        val stillConfirmed = input.activityType == "STILL" &&
            input.stillSinceMs > 0L &&
            (input.nowMs - input.stillSinceMs) >= STILL_CONFIRM_MS &&
            input.stationaryClusterCount >= 2 &&
            input.stationaryClusterSpanMs >= STILL_CONFIRM_MS
        if (stillConfirmed && input.currentState != TrackingState.STATIONARY_SLEEP) {
            return TransitionDecision(
                nextState = TrackingState.STATIONARY_SLEEP,
                enterSleep = true,
            )
        }
        return TransitionDecision(nextState = input.currentState)
    }
}

class BatterySmartTracker(
    private val context: Context,
    private val db: LocalQueueDb,
    private val settingsStore: SettingsStore,
) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var activeEngine: LocationEngine? = null
    private val _diagnostics = MutableStateFlow(loadDiagnostics())
    val diagnostics: StateFlow<TrackerDiagnostics> = _diagnostics.asStateFlow()

    @Synchronized
    private fun engineFor(mode: EngineMode): LocationEngine {
        val current = activeEngine
        val wantGms = mode == EngineMode.AUTO_GMS && LocationEngineFactory.isGmsAvailable(context)
        if (current != null) {
            val isGms = current is GmsLocationEngine
            if (isGms == wantGms) return current
            current.stopAll()
        }
        return LocationEngineFactory.create(context, mode).also { activeEngine = it }
    }

    // Serialize callbacks and reconfiguration so a late motion event cannot
    // restart the engine after Off has stopped it.
    private val trackingMutex = Mutex()

    private fun withTracking(
        onDisabled: () -> Unit = {},
        action: suspend (KudaSettings) -> Unit,
    ): Job =
        scope.launch {
            trackingMutex.withLock {
                val st = settingsStore.current()
                if (st.onboardingDone && st.trackingEnabled && LocationEngineFactory.hasFineLocation(context)) {
                    action(st)
                } else {
                    onDisabled()
                }
            }
        }

    fun startOrReconfigure() {
        withTracking(onDisabled = ::stop) { st ->
            val engine = engineFor(st.engineMode)
            engine.startActivityTransitions()
            val curState = currentState()
            when (curState) {
                TrackingState.STATIONARY_SLEEP -> {
                    engine.startPassive(st.preset)
                    val lat = prefs.getFloat(KEY_LAST_LAT, 0f).toDouble()
                    val lon = prefs.getFloat(KEY_LAST_LON, 0f).toDouble()
                    if (lat != 0.0 || lon != 0.0) {
                        engine.registerStationaryGeofence(lat, lon, st.preset.geofenceRadiusM)
                    }
                }
                TrackingState.MOVING_VEHICLE -> engine.startMoving(st.preset, vehicleMode = true)
                else -> {
                    setState(TrackingState.MOVING_BALANCED)
                    engine.startMoving(st.preset, vehicleMode = false)
                }
            }
            SyncWorker.ensurePeriodicScheduled(context, st.wifiOnlySync)
            refreshDiagnostics(engine.name)
        }
    }

    fun stop() {
        activeEngine?.stopAll()
        setState(TrackingState.STOPPED)
        SyncWorker.cancelPeriodic(context)
        refreshDiagnostics()
    }

    fun onLocationsReceived(locations: List<Location>): Job =
        withTracking { st ->
            val deviceId = settingsStore.getOrCreateDeviceId()
            val battery = readBatteryPct()
            val lastAct = prefs.getString(KEY_LAST_ACT, "UNKNOWN") ?: "UNKNOWN"

            var lastFix = readLastFix()
            var clusterCount = prefs.getInt(KEY_CLUSTER_COUNT, 0)
            var clusterStartMs = prefs.getLong(KEY_CLUSTER_START_MS, 0L)
            var anchorLat = prefs.getFloat(KEY_ANCHOR_LAT, 0f).toDouble()
            var anchorLon = prefs.getFloat(KEY_ANCHOR_LON, 0f).toDouble()
            var newestSpeed: Float? = null
            var acceptedAny = false
            val minDistance = when (currentState()) {
                TrackingState.MOVING_VEHICLE -> st.preset.vehicleMinDistM
                TrackingState.MOVING_BALANCED -> st.preset.balancedMinDistM
                else -> 0f
            }

            for (loc in locations.sortedBy { it.time }) {
                val cand = CandidateFix(
                    recordedAtMs = loc.time,
                    lat = loc.latitude,
                    lon = loc.longitude,
                    accuracyM = if (loc.hasAccuracy()) loc.accuracy else null,
                    speedMps = if (loc.hasSpeed()) loc.speed else null,
                )
                if (!PointFilter.shouldAccept(cand, lastFix, minDistance)) continue
                db.enqueue(
                    RawPoint(
                        deviceId = deviceId,
                        recordedAtMs = loc.time,
                        lat = loc.latitude,
                        lon = loc.longitude,
                        accuracyM = cand.accuracyM,
                        altitudeM = if (loc.hasAltitude()) loc.altitude else null,
                        speedMps = cand.speedMps,
                        bearingDeg = if (loc.hasBearing()) loc.bearing else null,
                        activityType = lastAct,
                        batteryPct = battery,
                        provider = loc.provider.orEmpty(),
                    )
                )
                acceptedAny = true
                lastFix = cand
                newestSpeed = cand.speedMps

                if (clusterCount == 0 || PointFilter.haversineMeters(anchorLat, anchorLon, loc.latitude, loc.longitude) > TrackerStateMachine.STATIONARY_CLUSTER_RADIUS_M) {
                    anchorLat = loc.latitude
                    anchorLon = loc.longitude
                    clusterStartMs = loc.time
                    clusterCount = 1
                } else {
                    clusterCount++
                }
            }

            if (acceptedAny && lastFix != null) {
                prefs.edit()
                    .putLong(KEY_LAST_FIX_MS, lastFix.recordedAtMs)
                    .putFloat(KEY_LAST_LAT, lastFix.lat.toFloat())
                    .putFloat(KEY_LAST_LON, lastFix.lon.toFloat())
                    .putFloat(KEY_LAST_ACC, lastFix.accuracyM ?: 0f)
                    .putInt(KEY_CLUSTER_COUNT, clusterCount)
                    .putLong(KEY_CLUSTER_START_MS, clusterStartMs)
                    .putFloat(KEY_ANCHOR_LAT, anchorLat.toFloat())
                    .putFloat(KEY_ANCHOR_LON, anchorLon.toFloat())
                    .apply()

                val decision = TrackerStateMachine.evaluate(
                    TrackerStateMachine.TransitionInput(
                        currentState = currentState(),
                        activityType = lastAct,
                        stillSinceMs = prefs.getLong(KEY_STILL_SINCE_MS, 0L),
                        nowMs = lastFix.recordedAtMs,
                        recentSpeedMps = newestSpeed,
                        stationaryClusterCount = clusterCount,
                        stationaryClusterSpanMs = if (clusterStartMs > 0) lastFix.recordedAtMs - clusterStartMs else 0L,
                    )
                )
                applyDecision(decision, st.preset, st.engineMode, st.wifiOnlySync, lastFix.lat, lastFix.lon)

                if (!decision.enterSleep) {
                    SyncWorker.scheduleUpload(context, st.wifiOnlySync, immediate = db.pendingCount() >= 200)
                }
            }
            refreshDiagnostics()
        }

    fun onActivityTransition(activityType: String, entered: Boolean) {
        withTracking { st ->
            val nowMs = System.currentTimeMillis()
            val editor = prefs.edit()
            if (entered) {
                editor.putString(KEY_LAST_ACT, activityType)
                editor.putLong(KEY_STILL_SINCE_MS, if (activityType == "STILL") nowMs else 0L)
                // Measure dwell from fresh samples, never the preceding walk or drive.
                editor.putInt(KEY_CLUSTER_COUNT, 0)
            } else if (prefs.getString(KEY_LAST_ACT, null) == activityType) {
                editor.putString(KEY_LAST_ACT, "UNKNOWN")
                editor.putLong(KEY_STILL_SINCE_MS, 0L)
            }
            editor.apply()

            val lastFix = readLastFix()
            val decision = TrackerStateMachine.evaluate(
                TrackerStateMachine.TransitionInput(
                    currentState = currentState(),
                    activityType = if (entered) activityType else "UNKNOWN",
                    stillSinceMs = prefs.getLong(KEY_STILL_SINCE_MS, 0L),
                    nowMs = nowMs,
                    recentSpeedMps = null,
                    stationaryClusterCount = prefs.getInt(KEY_CLUSTER_COUNT, 0),
                    stationaryClusterSpanMs = 0L,
                )
            )
            applyDecision(
                decision,
                st.preset,
                st.engineMode,
                st.wifiOnlySync,
                lastFix?.lat ?: 0.0,
                lastFix?.lon ?: 0.0,
            )
            refreshDiagnostics()
        }
    }

    fun onMotionWakeup() {
        withTracking { st ->
            val engine = engineFor(st.engineMode)
            engine.clearGeofence()
            prefs.edit().putLong(KEY_STILL_SINCE_MS, 0L).putInt(KEY_CLUSTER_COUNT, 0).apply()
            setState(TrackingState.MOVING_BALANCED)
            engine.startMoving(st.preset, vehicleMode = false)
            refreshDiagnostics(engine.name)
        }
    }

    fun forceSingleFix(onDone: (Boolean) -> Unit = {}) {
        withTracking(onDisabled = { onDone(false) }) { st ->
            val engine = engineFor(st.engineMode)
            engine.requestSingleFix { loc ->
                if (loc != null) {
                    onLocationsReceived(listOf(loc))
                    onDone(true)
                } else {
                    onDone(false)
                }
            }
        }
    }

    private fun applyDecision(
        decision: TrackerStateMachine.TransitionDecision,
        preset: TrackingPreset,
        engineMode: EngineMode,
        wifiOnly: Boolean,
        lat: Double,
        lon: Double,
    ) {
        val current = currentState()
        if (decision.nextState == current && !decision.enterSleep && !decision.exitSleep) return
        val engine = engineFor(engineMode)
        setState(decision.nextState)
        when {
            decision.enterSleep -> {
                engine.startPassive(preset)
                if (lat != 0.0 || lon != 0.0) {
                    engine.registerStationaryGeofence(lat, lon, preset.geofenceRadiusM)
                }
                // Upload the completed trip immediately on arriving at a stop.
                SyncWorker.enqueueNow(context, wifiOnly)
            }
            decision.exitSleep || decision.nextState == TrackingState.MOVING_VEHICLE -> {
                engine.clearGeofence()
                engine.startMoving(preset, vehicleMode = decision.nextState == TrackingState.MOVING_VEHICLE)
            }
            decision.nextState == TrackingState.MOVING_BALANCED -> {
                engine.startMoving(preset, vehicleMode = false)
            }
        }
    }

    fun recordSyncResult(success: Boolean, message: String) {
        prefs.edit()
            .putLong(KEY_LAST_SYNC_MS, if (success) System.currentTimeMillis() else prefs.getLong(KEY_LAST_SYNC_MS, 0L))
            .putString(KEY_LAST_SYNC_STATUS, message)
            .apply()
        refreshDiagnostics()
    }

    fun refreshDiagnostics(engineNameOverride: String? = null) {
        val base = loadDiagnostics()
        _diagnostics.value = base.copy(
            engineName = engineNameOverride ?: activeEngine?.name ?: base.engineName,
            pendingQueueCount = runCatching { db.pendingCount() }.getOrDefault(0),
        )
    }

    private fun currentState(): TrackingState {
        val raw = prefs.getString(KEY_STATE, TrackingState.STOPPED.name)
        return runCatching { TrackingState.valueOf(raw ?: TrackingState.STOPPED.name) }.getOrDefault(TrackingState.STOPPED)
    }

    private fun setState(state: TrackingState) {
        prefs.edit().putString(KEY_STATE, state.name).apply()
    }

    private fun readLastFix(): CandidateFix? {
        val ms = prefs.getLong(KEY_LAST_FIX_MS, 0L)
        if (ms <= 0L) return null
        return CandidateFix(
            recordedAtMs = ms,
            lat = prefs.getFloat(KEY_LAST_LAT, 0f).toDouble(),
            lon = prefs.getFloat(KEY_LAST_LON, 0f).toDouble(),
            accuracyM = prefs.getFloat(KEY_LAST_ACC, 0f).takeIf { it > 0f },
            speedMps = null,
        )
    }

    private fun loadDiagnostics(): TrackerDiagnostics = TrackerDiagnostics(
        state = currentState(),
        engineName = activeEngine?.name.orEmpty(),
        lastFixTimeMs = prefs.getLong(KEY_LAST_FIX_MS, 0L),
        lastFixLat = prefs.getFloat(KEY_LAST_LAT, 0f).toDouble(),
        lastFixLon = prefs.getFloat(KEY_LAST_LON, 0f).toDouble(),
        lastFixAccuracyM = prefs.getFloat(KEY_LAST_ACC, 0f),
        lastActivity = prefs.getString(KEY_LAST_ACT, "UNKNOWN") ?: "UNKNOWN",
        pendingQueueCount = runCatching { db.pendingCount() }.getOrDefault(0),
        lastSyncTimeMs = prefs.getLong(KEY_LAST_SYNC_MS, 0L),
        lastSyncStatus = prefs.getString(KEY_LAST_SYNC_STATUS, "Not synced yet") ?: "Not synced yet",
    )

    private fun readBatteryPct(): Int? {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        return if (level >= 0 && scale > 0) (level * 100) / scale else null
    }

    companion object {
        private const val PREFS_NAME = "kuda_tracker_state"
        private const val KEY_STATE = "state"
        private const val KEY_LAST_FIX_MS = "last_fix_ms"
        private const val KEY_LAST_LAT = "last_lat"
        private const val KEY_LAST_LON = "last_lon"
        private const val KEY_LAST_ACC = "last_acc"
        private const val KEY_LAST_ACT = "last_act"
        private const val KEY_STILL_SINCE_MS = "still_since_ms"
        private const val KEY_CLUSTER_COUNT = "cluster_count"
        private const val KEY_CLUSTER_START_MS = "cluster_start_ms"
        private const val KEY_ANCHOR_LAT = "anchor_lat"
        private const val KEY_ANCHOR_LON = "anchor_lon"
        private const val KEY_LAST_SYNC_MS = "last_sync_ms"
        private const val KEY_LAST_SYNC_STATUS = "last_sync_status"
    }
}
