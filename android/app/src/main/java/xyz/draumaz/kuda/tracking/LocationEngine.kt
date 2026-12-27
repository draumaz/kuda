package xyz.draumaz.kuda.tracking

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.hardware.TriggerEvent
import android.hardware.TriggerEventListener
import android.location.Location
import android.location.LocationManager
import android.location.LocationRequest
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.location.ActivityRecognition
import com.google.android.gms.location.ActivityTransition
import com.google.android.gms.location.ActivityTransitionRequest
import com.google.android.gms.location.DetectedActivity
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationRequest as GmsLocationRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import xyz.draumaz.kuda.data.EngineMode
import xyz.draumaz.kuda.data.TrackingPreset

interface LocationEngine {
    val name: String
    fun startPassive(preset: TrackingPreset)
    fun startMoving(preset: TrackingPreset, vehicleMode: Boolean)
    fun stopAll()
    fun registerStationaryGeofence(lat: Double, lon: Double, radiusM: Float)
    fun clearGeofence()
    fun startActivityTransitions()
    fun stopActivityTransitions()
    fun requestSingleFix(onResult: (Location?) -> Unit)
}

object LocationEngineFactory {
    fun isGmsAvailable(context: Context): Boolean = runCatching {
        GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS
    }.getOrDefault(false)

    fun create(context: Context, mode: EngineMode): LocationEngine {
        return if (mode == EngineMode.AUTO_GMS && isGmsAvailable(context)) {
            GmsLocationEngine(context.applicationContext)
        } else {
            AospLocationEngine(context.applicationContext)
        }
    }

    fun hasFineLocation(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun hasBackgroundLocation(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun hasActivityRecognition(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED

    internal fun locationPendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, LocationUpdateReceiver::class.java).apply {
            action = LocationUpdateReceiver.ACTION_LOCATION_UPDATE
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        return PendingIntent.getBroadcast(context, 1001, intent, flags)
    }

    internal fun activityPendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, ActivityTransitionReceiver::class.java).apply {
            action = ActivityTransitionReceiver.ACTION_ACTIVITY_TRANSITION
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        return PendingIntent.getBroadcast(context, 1002, intent, flags)
    }

    internal fun geofencePendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, GeofenceReceiver::class.java).apply {
            action = GeofenceReceiver.ACTION_GEOFENCE_EXIT
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        return PendingIntent.getBroadcast(context, 1003, intent, flags)
    }
}

/**
 * Primary engine: Google Play Services Fused Location Provider + hardware-batched
 * PendingIntent delivery + CHRE Activity Recognition transitions + exit Geofencing.
 * Requires zero persistent foreground service.
 */
@SuppressLint("MissingPermission")
class GmsLocationEngine(private val context: Context) : LocationEngine {
    override val name: String = "GMS Fused + Activity + Geofence"

    private val fused by lazy { LocationServices.getFusedLocationProviderClient(context) }
    private val activity by lazy { ActivityRecognition.getClient(context) }
    private val geofencing by lazy { LocationServices.getGeofencingClient(context) }

    override fun startPassive(preset: TrackingPreset) {
        if (!LocationEngineFactory.hasFineLocation(context)) return
        val req = GmsLocationRequest.Builder(Priority.PRIORITY_PASSIVE, 5 * 60_000L)
            .setMinUpdateIntervalMillis(5 * 60_000L)
            .setMaxUpdateDelayMillis(preset.passiveMaxDelayMs)
            .setWaitForAccurateLocation(false)
            .build()
        fused.requestLocationUpdates(req, LocationEngineFactory.locationPendingIntent(context))
            .addOnFailureListener { Log.w(TAG, "passive request failed", it) }
    }

    override fun startMoving(preset: TrackingPreset, vehicleMode: Boolean) {
        if (!LocationEngineFactory.hasFineLocation(context)) return
        val priority = when {
            vehicleMode -> Priority.PRIORITY_HIGH_ACCURACY
            preset == TrackingPreset.HIGH_DETAIL -> Priority.PRIORITY_HIGH_ACCURACY
            else -> Priority.PRIORITY_BALANCED_POWER_ACCURACY
        }
        val interval = if (vehicleMode) preset.vehicleIntervalMs else preset.balancedIntervalMs
        val maxDelay = if (vehicleMode) preset.vehicleMaxDelayMs else preset.balancedMaxDelayMs
        val minDist = if (vehicleMode) preset.vehicleMinDistM else preset.balancedMinDistM
        val req = GmsLocationRequest.Builder(priority, interval)
            .setMinUpdateIntervalMillis(interval / 2)
            .setMinUpdateDistanceMeters(minDist)
            .setMaxUpdateDelayMillis(maxDelay)
            .setWaitForAccurateLocation(false)
            .build()
        fused.requestLocationUpdates(req, LocationEngineFactory.locationPendingIntent(context))
            .addOnFailureListener { Log.w(TAG, "moving request failed", it) }
    }

    override fun stopAll() {
        runCatching { fused.removeLocationUpdates(LocationEngineFactory.locationPendingIntent(context)) }
        stopActivityTransitions()
        clearGeofence()
    }

    override fun registerStationaryGeofence(lat: Double, lon: Double, radiusM: Float) {
        if (!LocationEngineFactory.hasFineLocation(context)) return
        val fence = Geofence.Builder()
            .setRequestId(STATIONARY_GEOFENCE_ID)
            .setCircularRegion(lat, lon, radiusM.coerceAtLeast(80f))
            .setExpirationDuration(Geofence.NEVER_EXPIRE)
            .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_EXIT)
            .setLoiteringDelay(0)
            .build()
        val req = GeofencingRequest.Builder()
            .setInitialTrigger(0)
            .addGeofence(fence)
            .build()
        geofencing.removeGeofences(listOf(STATIONARY_GEOFENCE_ID)).addOnCompleteListener {
            geofencing.addGeofences(req, LocationEngineFactory.geofencePendingIntent(context))
                .addOnFailureListener { Log.w(TAG, "geofence register failed", it) }
        }
    }

    override fun clearGeofence() {
        runCatching { geofencing.removeGeofences(listOf(STATIONARY_GEOFENCE_ID)) }
    }

    override fun startActivityTransitions() {
        if (!LocationEngineFactory.hasActivityRecognition(context)) return
        val types = listOf(
            DetectedActivity.STILL,
            DetectedActivity.WALKING,
            DetectedActivity.RUNNING,
            DetectedActivity.ON_BICYCLE,
            DetectedActivity.IN_VEHICLE,
        )
        val transitions = buildList {
            for (t in types) {
                add(ActivityTransition.Builder().setActivityType(t).setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_ENTER).build())
                add(ActivityTransition.Builder().setActivityType(t).setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_EXIT).build())
            }
        }
        activity.requestActivityTransitionUpdates(
            ActivityTransitionRequest(transitions),
            LocationEngineFactory.activityPendingIntent(context),
        ).addOnFailureListener { Log.w(TAG, "activity transitions failed", it) }
    }

    override fun stopActivityTransitions() {
        runCatching { activity.removeActivityTransitionUpdates(LocationEngineFactory.activityPendingIntent(context)) }
    }

    override fun requestSingleFix(onResult: (Location?) -> Unit) {
        if (!LocationEngineFactory.hasFineLocation(context)) {
            onResult(null)
            return
        }
        fused.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, null)
            .addOnSuccessListener { loc -> onResult(loc) }
            .addOnFailureListener { onResult(null) }
    }

    companion object {
        private const val TAG = "GmsLocationEngine"
        const val STATIONARY_GEOFENCE_ID = "kuda_stationary_fence"
    }
}

/**
 * Pure AOSP fallback engine using Android 12+ LocationManager.FUSED_PROVIDER with
 * hardware batching and Sensor.TYPE_SIGNIFICANT_MOTION trigger wakeup.
 */
@SuppressLint("MissingPermission")
class AospLocationEngine(private val context: Context) : LocationEngine {
    override val name: String = "AOSP Fused + SignificantMotion"

    private val lm by lazy { context.getSystemService(Context.LOCATION_SERVICE) as LocationManager }
    private val sm by lazy { context.getSystemService(Context.SENSOR_SERVICE) as SensorManager }
    private var motionArmed = false

    private val triggerListener = object : TriggerEventListener() {
        override fun onTrigger(event: TriggerEvent?) {
            motionArmed = false
            val app = context.applicationContext as? xyz.draumaz.kuda.KudaApp ?: return
            app.tracker.onMotionWakeup()
        }
    }

    override fun startPassive(preset: TrackingPreset) {
        if (!LocationEngineFactory.hasFineLocation(context)) return
        val req = LocationRequest.Builder(5 * 60_000L)
            .setQuality(LocationRequest.QUALITY_LOW_POWER)
            .setMinUpdateIntervalMillis(5 * 60_000L)
            .setMaxUpdateDelayMillis(preset.passiveMaxDelayMs)
            .build()
        lm.requestLocationUpdates(
            LocationManager.PASSIVE_PROVIDER,
            req,
            LocationEngineFactory.locationPendingIntent(context),
        )
        armSignificantMotion()
    }

    override fun startMoving(preset: TrackingPreset, vehicleMode: Boolean) {
        if (!LocationEngineFactory.hasFineLocation(context)) return
        disarmSignificantMotion()
        val interval = if (vehicleMode) preset.vehicleIntervalMs else preset.balancedIntervalMs
        val maxDelay = if (vehicleMode) preset.vehicleMaxDelayMs else preset.balancedMaxDelayMs
        val minDist = if (vehicleMode) preset.vehicleMinDistM else preset.balancedMinDistM
        val quality = if (vehicleMode || preset == TrackingPreset.HIGH_DETAIL) {
            LocationRequest.QUALITY_HIGH_ACCURACY
        } else {
            LocationRequest.QUALITY_BALANCED_POWER_ACCURACY
        }
        val req = LocationRequest.Builder(interval)
            .setQuality(quality)
            .setMinUpdateIntervalMillis(interval / 2)
            .setMinUpdateDistanceMeters(minDist)
            .setMaxUpdateDelayMillis(maxDelay)
            .build()
        val provider = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            LocationManager.FUSED_PROVIDER
        } else {
            LocationManager.GPS_PROVIDER
        }
        runCatching {
            lm.requestLocationUpdates(provider, req, LocationEngineFactory.locationPendingIntent(context))
        }.onFailure {
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, req, LocationEngineFactory.locationPendingIntent(context))
        }
    }

    override fun stopAll() {
        runCatching { lm.removeUpdates(LocationEngineFactory.locationPendingIntent(context)) }
        disarmSignificantMotion()
    }

    override fun registerStationaryGeofence(lat: Double, lon: Double, radiusM: Float) {
        armSignificantMotion()
    }

    override fun clearGeofence() {
        disarmSignificantMotion()
    }

    override fun startActivityTransitions() = Unit
    override fun stopActivityTransitions() = Unit

    override fun requestSingleFix(onResult: (Location?) -> Unit) {
        if (!LocationEngineFactory.hasFineLocation(context)) {
            onResult(null)
            return
        }
        val provider = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            LocationManager.FUSED_PROVIDER
        } else {
            LocationManager.GPS_PROVIDER
        }
        runCatching {
            lm.getCurrentLocation(provider, null, ContextCompat.getMainExecutor(context)) { onResult(it) }
        }.onFailure {
            onResult(null)
        }
    }

    private fun armSignificantMotion() {
        if (motionArmed) return
        val sensor = sm.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION) ?: return
        motionArmed = sm.requestTriggerSensor(triggerListener, sensor)
    }

    private fun disarmSignificantMotion() {
        if (!motionArmed) return
        val sensor = sm.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION) ?: return
        sm.cancelTriggerSensor(triggerListener, sensor)
        motionArmed = false
    }
}
