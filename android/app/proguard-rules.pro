-keepattributes *Annotation*

# Keep tracking receivers, workers, and entry points instantiated by Android/WorkManager.
-keep class xyz.draumaz.kuda.tracking.** { *; }
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# Keep MapLibre native/JNI classes and GeoJSON models.
-keep class org.maplibre.android.** { *; }
-keep class org.maplibre.geojson.** { *; }
-dontwarn org.maplibre.**
-dontwarn com.google.errorprone.annotations.**

# Keep Google Play Services Location & Geofencing callbacks.
-keep class com.google.android.gms.location.** { *; }

# Keep Compose ViewRootForTest hook used by ButtonHaptics.
-keep class androidx.compose.ui.platform.ViewRootForTest { *; }

# Strip debug/verbose/info logging from release builds (warnings and errors kept).
-assumenosideeffects class android.util.Log {
    public static int d(...);
    public static int v(...);
    public static int i(...);
}
