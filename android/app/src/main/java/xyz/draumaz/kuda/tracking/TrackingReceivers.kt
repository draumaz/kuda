package xyz.draumaz.kuda.tracking

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.location.Location
import com.google.android.gms.location.ActivityTransition
import com.google.android.gms.location.ActivityTransitionResult
import com.google.android.gms.location.DetectedActivity
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingEvent
import com.google.android.gms.location.LocationResult
import xyz.draumaz.kuda.KudaApp

class LocationUpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as? KudaApp ?: return
        val locations = mutableListOf<Location>()
        if (LocationResult.hasResult(intent)) {
            LocationResult.extractResult(intent)?.locations?.let { locations.addAll(it) }
        }
        if (locations.isEmpty()) {
            @Suppress("DEPRECATION")
            val legacy = intent.getParcelableExtra<Location>("location")
            if (legacy != null) locations.add(legacy)
        }
        if (locations.isNotEmpty()) {
            // Keep the process alive until the batch is queued and sync is scheduled.
            val pending = goAsync()
            app.tracker.onLocationsReceived(locations).invokeOnCompletion { pending.finish() }
        }
    }

    companion object {
        const val ACTION_LOCATION_UPDATE = "xyz.draumaz.kuda.action.LOCATION_UPDATE"
    }
}

class ActivityTransitionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as? KudaApp ?: return
        if (!ActivityTransitionResult.hasResult(intent)) return
        val result = ActivityTransitionResult.extractResult(intent) ?: return
        for (ev in result.transitionEvents) {
            val type = when (ev.activityType) {
                DetectedActivity.STILL -> "STILL"
                DetectedActivity.WALKING -> "WALKING"
                DetectedActivity.RUNNING -> "RUNNING"
                DetectedActivity.ON_BICYCLE -> "ON_BICYCLE"
                DetectedActivity.IN_VEHICLE -> "IN_VEHICLE"
                else -> "UNKNOWN"
            }
            val entered = ev.transitionType == ActivityTransition.ACTIVITY_TRANSITION_ENTER
            app.tracker.onActivityTransition(type, entered)
        }
    }

    companion object {
        const val ACTION_ACTIVITY_TRANSITION = "xyz.draumaz.kuda.action.ACTIVITY_TRANSITION"
    }
}

class GeofenceReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as? KudaApp ?: return
        val event = GeofencingEvent.fromIntent(intent) ?: return
        if (event.hasError()) return
        if (event.geofenceTransition == Geofence.GEOFENCE_TRANSITION_EXIT) {
            app.tracker.onMotionWakeup()
        }
    }

    companion object {
        const val ACTION_GEOFENCE_EXIT = "xyz.draumaz.kuda.action.GEOFENCE_EXIT"
    }
}

class BootRestartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            val app = context.applicationContext as? KudaApp ?: return
            app.tracker.startOrReconfigure()
        }
    }
}
