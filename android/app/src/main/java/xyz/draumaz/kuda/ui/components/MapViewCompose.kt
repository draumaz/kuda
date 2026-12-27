package xyz.draumaz.kuda.ui.components

import android.annotation.SuppressLint
import android.view.MotionEvent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.HeatmapLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import xyz.draumaz.kuda.data.GeoBounds
import xyz.draumaz.kuda.data.HeatmapCell
import xyz.draumaz.kuda.data.TimelineItem
import xyz.draumaz.kuda.ui.theme.ModeColors
import java.time.LocalDate
import kotlin.math.cos

private const val STYLE_DARK = "https://tiles.openfreemap.org/styles/dark"
private const val STYLE_LIGHT = "https://tiles.openfreemap.org/styles/liberty"

private class ManagedMapViewState(val mapView: MapView) {
    var isStarted = false
        private set
    var isResumed = false
        private set
    var isDestroyed = false
        private set

    fun onStart() {
        if (isStarted || isDestroyed) return
        isStarted = true
        mapView.onStart()
    }

    fun onResume() {
        if (isDestroyed) return
        onStart()
        if (!isResumed) {
            isResumed = true
            mapView.onResume()
        }
    }

    fun onPause() {
        if (!isResumed || isDestroyed) return
        isResumed = false
        mapView.onPause()
    }

    fun onStop() {
        if (!isStarted || isDestroyed) return
        onPause()
        isStarted = false
        mapView.onStop()
    }

    fun destroy() {
        if (isDestroyed) return
        isDestroyed = true
        if (isResumed) {
            isResumed = false
            mapView.onPause()
        }
        if (isStarted) {
            isStarted = false
            mapView.onStop()
        }
        mapView.onDestroy()
    }
}

@Composable
private fun rememberManagedMapView(): ManagedMapViewState {
    val context = LocalContext.current
    return remember(context) {
        MapLibre.getInstance(context)
        // Keep both maps in Compose's drawing order during predictive back.
        // Separate SurfaceViews can punch through the outgoing screen.
        val options = MapLibreMapOptions.createFromAttributes(context).textureMode(true)
        ManagedMapViewState(MapView(context, options).apply { onCreate(null) })
    }
}

private data class BoundsResult(
    val bounds: LatLngBounds?,
    val singlePoint: LatLng?,
)

private fun computeBounds(points: Iterable<LatLng>): BoundsResult {
    var count = 0
    var minLat = Double.POSITIVE_INFINITY
    var maxLat = Double.NEGATIVE_INFINITY
    var minLon = Double.POSITIVE_INFINITY
    var maxLon = Double.NEGATIVE_INFINITY
    var last: LatLng? = null
    for (pt in points) {
        if (pt.latitude < minLat) minLat = pt.latitude
        if (pt.latitude > maxLat) maxLat = pt.latitude
        if (pt.longitude < minLon) minLon = pt.longitude
        if (pt.longitude > maxLon) maxLon = pt.longitude
        last = pt
        count++
    }
    return when {
        count == 0 -> BoundsResult(null, null)
        count >= 2 && (minLat < maxLat || minLon < maxLon) -> {
            val builder = LatLngBounds.Builder()
            for (pt in points) builder.include(pt)
            BoundsResult(runCatching { builder.build() }.getOrNull(), last)
        }
        else -> BoundsResult(null, last)
    }
}

// Observe touch-down only. MapView still consumes gestures and dispatches clicks itself.
@SuppressLint("ClickableViewAccessibility")
private fun MapView.interruptFlightOnTouch(camera: DayCamera) {
    setOnTouchListener { _, event ->
        if (event.actionMasked == MotionEvent.ACTION_DOWN) camera.cancel()
        false
    }
}

@Composable
fun TimelineMapView(
    date: LocalDate,
    items: List<TimelineItem>,
    selectedItemId: Long?,
    darkTheme: Boolean,
    modifier: Modifier = Modifier,
    onSelectItem: (Long) -> Unit = {},
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val mapState = rememberManagedMapView()
    val dayCamera = remember { DayCamera(date) }
    DisposableEffect(date, selectedItemId, darkTheme) {
        dayCamera.selectDate(date)
        onDispose { dayCamera.reset() }
    }
    val latestOnSelectItem by rememberUpdatedState(onSelectItem)
    var mapRef by remember { mutableStateOf<MapLibreMap?>(null) }
    var styleReady by remember { mutableStateOf(false) }

    DisposableEffect(lifecycle, mapState) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mapState.onStart()
                Lifecycle.Event.ON_RESUME -> mapState.onResume()
                Lifecycle.Event.ON_PAUSE -> {
                    dayCamera.cancel()
                    mapState.onPause()
                }
                Lifecycle.Event.ON_STOP -> mapState.onStop()
                Lifecycle.Event.ON_DESTROY -> mapState.destroy()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            mapRef = null
            styleReady = false
            mapState.destroy()
        }
    }

    LaunchedEffect(mapRef, darkTheme) {
        val map = mapRef ?: return@LaunchedEffect
        if (mapState.isDestroyed) return@LaunchedEffect
        styleReady = false
        map.setStyle(if (darkTheme) STYLE_DARK else STYLE_LIGHT) { style ->
            if (mapState.isDestroyed || !style.isFullyLoaded) return@setStyle
            ensureTimelineLayers(style, darkTheme)
            styleReady = true
        }
    }

    LaunchedEffect(mapRef, styleReady, date, items, selectedItemId) {
        val map = mapRef ?: return@LaunchedEffect
        if (mapState.isDestroyed || !styleReady) return@LaunchedEffect

        val (routeCollection, visitCollection, boundsResult) = withContext(Dispatchers.Default) {
            val routeFeatures = items.filter { it.kind == "move" && it.displayPolyline.size >= 2 }.map { mv ->
                val pts = mv.displayPolyline.map { (lon, lat) -> Point.fromLngLat(lon, lat) }
                Feature.fromGeometry(LineString.fromLngLats(pts)).apply {
                    addStringProperty("color", ModeColors.hex(mv.activityMode))
                    addBooleanProperty("selected", mv.id == selectedItemId)
                }
            }
            val visitFeatures = items.filter { it.kind == "visit" }.map { v ->
                Feature.fromGeometry(Point.fromLngLat(v.lon, v.lat)).apply {
                    addNumberProperty("id", v.id)
                    addBooleanProperty("selected", v.id == selectedItemId)
                    addBooleanProperty("confirmed", v.userConfirmed)
                }
            }
            val coords = buildList {
                items.forEach { it ->
                    if (it.kind == "visit") {
                        add(LatLng(it.lat, it.lon))
                    } else {
                        it.displayPolyline.forEach { (lon, lat) ->
                            add(LatLng(lat, lon))
                        }
                    }
                }
            }
            Triple(
                FeatureCollection.fromFeatures(routeFeatures),
                FeatureCollection.fromFeatures(visitFeatures),
                computeBounds(coords),
            )
        }

        if (mapState.isDestroyed) return@LaunchedEffect
        val style = map.style?.takeIf { it.isFullyLoaded } ?: return@LaunchedEffect
        style.getSourceAs<GeoJsonSource>("kuda-routes")?.setGeoJson(routeCollection)
        style.getSourceAs<GeoJsonSource>("kuda-visits")?.setGeoJson(visitCollection)

        if (selectedItemId != null) {
            val target = items.firstOrNull { it.id == selectedItemId }
            if (target != null && target.kind == "visit") {
                map.animateCamera(
                    CameraUpdateFactory.newCameraPosition(
                        CameraPosition.Builder().target(LatLng(target.lat, target.lon)).zoom(15.2).build()
                    ),
                    500,
                )
            }
        } else {
            val bounds = boundsResult.bounds
            val single = boundsResult.singlePoint
            val camera = when {
                bounds != null -> runCatching {
                    map.getCameraForLatLngBounds(bounds, IntArray(4) { 120 })
                }.getOrNull()
                single != null -> CameraPosition.Builder(map.cameraPosition).target(single).zoom(14.0).build()
                else -> null
            }
            if (camera != null) {
                val view = mapState.mapView
                val viewport = maxOf(view.width, view.height, 1) / view.resources.displayMetrics.density
                dayCamera.focus(map, camera, viewport.toDouble(), if (bounds == null) 500 else 600)
            }
        }
    }

    AndroidView(
        modifier = modifier,
        factory = {
            mapState.mapView.apply {
                interruptFlightOnTouch(dayCamera)
                getMapAsync { map ->
                    if (mapState.isDestroyed) return@getMapAsync
                    map.uiSettings.isCompassEnabled = false
                    map.uiSettings.isRotateGesturesEnabled = false
                    map.addOnMapClickListener { point ->
                        if (mapState.isDestroyed) return@addOnMapClickListener false
                        val px = map.projection.toScreenLocation(point)
                        val hit = map.queryRenderedFeatures(px, "kuda-visits-layer").firstOrNull()
                        val id = hit?.getNumberProperty("id")?.toLong()
                        if (id != null) {
                            latestOnSelectItem(id)
                            true
                        } else false
                    }
                    mapRef = map
                }
            }
        },
    )
}

@Composable
fun ExploreMapView(
    cells: List<HeatmapCell>,
    fogMode: Boolean,
    darkTheme: Boolean,
    modifier: Modifier = Modifier,
    recentBounds: GeoBounds? = null,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val mapState = rememberManagedMapView()
    val latestFogMode by rememberUpdatedState(fogMode)
    var mapRef by remember { mutableStateOf<MapLibreMap?>(null) }
    var styleReady by remember { mutableStateOf(false) }
    var fogTick by remember { mutableIntStateOf(0) }

    DisposableEffect(lifecycle, mapState) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mapState.onStart()
                Lifecycle.Event.ON_RESUME -> mapState.onResume()
                Lifecycle.Event.ON_PAUSE -> mapState.onPause()
                Lifecycle.Event.ON_STOP -> mapState.onStop()
                Lifecycle.Event.ON_DESTROY -> mapState.destroy()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            mapRef = null
            styleReady = false
            mapState.destroy()
        }
    }

    LaunchedEffect(mapRef, darkTheme) {
        val map = mapRef ?: return@LaunchedEffect
        if (mapState.isDestroyed) return@LaunchedEffect
        styleReady = false
        map.setStyle(if (darkTheme) STYLE_DARK else STYLE_LIGHT) { style ->
            if (mapState.isDestroyed || !style.isFullyLoaded) return@setStyle
            ensureHeatmapLayers(style)
            styleReady = true
        }
    }

    LaunchedEffect(mapRef, styleReady, cells, recentBounds) {
        val map = mapRef ?: return@LaunchedEffect
        if (mapState.isDestroyed || !styleReady) return@LaunchedEffect

        val (heatCollection, boundsResult) = withContext(Dispatchers.Default) {
            val features = cells.take(15_000).map { c ->
                Feature.fromGeometry(Point.fromLngLat(c.lon, c.lat)).apply {
                    addNumberProperty("weight", c.weight)
                }
            }
            val boundsCoords = cells.take(2000).map { LatLng(it.lat, it.lon) }
            FeatureCollection.fromFeatures(features) to computeBounds(boundsCoords)
        }

        if (mapState.isDestroyed) return@LaunchedEffect
        val style = map.style?.takeIf { it.isFullyLoaded } ?: return@LaunchedEffect
        style.getSourceAs<GeoJsonSource>("kuda-heat")?.setGeoJson(heatCollection)

        if (recentBounds != null) {
            val latSpan = recentBounds.maxLat - recentBounds.minLat
            val lonSpan = recentBounds.maxLon - recentBounds.minLon
            if (latSpan >= 0.004 || lonSpan >= 0.004) {
                val rbBounds = runCatching {
                    LatLngBounds.Builder()
                        .include(LatLng(recentBounds.minLat, recentBounds.minLon))
                        .include(LatLng(recentBounds.maxLat, recentBounds.maxLon))
                        .build()
                }.getOrNull()
                if (rbBounds != null) {
                    runCatching { map.animateCamera(CameraUpdateFactory.newLatLngBounds(rbBounds, 120), 500) }
                } else {
                    map.animateCamera(
                        CameraUpdateFactory.newLatLngZoom(LatLng(recentBounds.centerLat, recentBounds.centerLon), 13.5),
                        500,
                    )
                }
            } else {
                map.animateCamera(
                    CameraUpdateFactory.newLatLngZoom(LatLng(recentBounds.centerLat, recentBounds.centerLon), 13.5),
                    500,
                )
            }
        } else {
            val bounds = boundsResult.bounds
            val single = boundsResult.singlePoint
            if (bounds != null) {
                runCatching { map.animateCamera(CameraUpdateFactory.newLatLngBounds(bounds, 100), 500) }
            } else if (single != null) {
                map.animateCamera(CameraUpdateFactory.newLatLngZoom(single, 13.0), 500)
            }
        }
        fogTick++
    }

    LaunchedEffect(mapRef, styleReady, fogMode) {
        val map = mapRef ?: return@LaunchedEffect
        if (mapState.isDestroyed || !styleReady) return@LaunchedEffect
        val style = map.style?.takeIf { it.isFullyLoaded } ?: return@LaunchedEffect
        style.getLayer("kuda-heat-layer")?.setProperties(
            PropertyFactory.visibility(if (fogMode) Property.NONE else Property.VISIBLE)
        )
        fogTick++
    }

    Box(modifier) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = {
                mapState.mapView.apply {
                    getMapAsync { map ->
                        if (mapState.isDestroyed) return@getMapAsync
                        map.uiSettings.isCompassEnabled = false
                        map.addOnCameraMoveListener {
                            if (!mapState.isDestroyed && latestFogMode) {
                                fogTick++
                            }
                        }
                        mapRef = map
                    }
                }
            },
        )
        if (fogMode) {
            val veil = if (darkTheme) Color(0xCC060C0B) else Color(0x9E101D1A)
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen),
            ) {
                @Suppress("UNUSED_EXPRESSION")
                fogTick
                drawRect(veil)
                val map = mapRef?.takeIf { !mapState.isDestroyed } ?: return@Canvas
                val cam = map.cameraPosition
                val lat = cam.target?.latitude ?: 0.0
                val metersPerPx = (156543.03392 * cos(Math.toRadians(lat))) / Math.pow(2.0, cam.zoom)
                val radiusPx = (140.0 / metersPerPx.coerceAtLeast(0.1)).toFloat().coerceIn(22f, 160f)
                cells.take(6000).forEach { c ->
                    val pt = map.projection.toScreenLocation(LatLng(c.lat, c.lon))
                    if (pt.x < -radiusPx || pt.y < -radiusPx || pt.x > size.width + radiusPx || pt.y > size.height + radiusPx) return@forEach
                    val center = Offset(pt.x, pt.y)
                    drawCircle(
                        brush = Brush.radialGradient(
                            0.0f to Color.Black,
                            0.6f to Color.Black.copy(alpha = 0.85f),
                            1.0f to Color.Transparent,
                            center = center,
                            radius = radiusPx,
                        ),
                        radius = radiusPx,
                        center = center,
                        blendMode = BlendMode.DstOut,
                    )
                }
            }
        }
    }
}

private fun ensureHeatmapLayers(style: Style) {
    if (style.getSource("kuda-heat") == null) {
        style.addSource(GeoJsonSource("kuda-heat"))
    }
    if (style.getLayer("kuda-heat-layer") == null) {
        style.addLayer(
            HeatmapLayer("kuda-heat-layer", "kuda-heat").withProperties(
                PropertyFactory.heatmapWeight(
                    Expression.interpolate(Expression.linear(), Expression.get("weight"), Expression.stop(1, 0.3f), Expression.stop(25, 1f))
                ),
                PropertyFactory.heatmapIntensity(
                    Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(4, 0.9f), Expression.stop(15, 2.2f))
                ),
                PropertyFactory.heatmapColor(
                    Expression.interpolate(
                        Expression.linear(), Expression.heatmapDensity(),
                        Expression.stop(0, Expression.rgba(0, 0, 0, 0.0)),
                        Expression.stop(0.2, Expression.rgba(13, 148, 136, 0.55)),
                        Expression.stop(0.45, Expression.rgba(75, 232, 200, 0.8)),
                        Expression.stop(0.7, Expression.rgba(250, 204, 21, 0.9)),
                        Expression.stop(1, Expression.rgba(244, 63, 94, 0.95)),
                    )
                ),
                PropertyFactory.heatmapRadius(
                    Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(4, 10f), Expression.stop(12, 22f), Expression.stop(16, 36f))
                ),
            )
        )
    }
}

private fun ensureTimelineLayers(style: Style, darkTheme: Boolean) {
    if (style.getSource("kuda-routes") == null) {
        style.addSource(GeoJsonSource("kuda-routes"))
    }
    if (style.getSource("kuda-visits") == null) {
        style.addSource(GeoJsonSource("kuda-visits"))
    }

    if (style.getLayer("kuda-routes-casing") == null) {
        style.addLayer(
            LineLayer("kuda-routes-casing", "kuda-routes").withProperties(
                PropertyFactory.lineColor(if (darkTheme) "#081110" else "#FFFFFF"),
                PropertyFactory.lineWidth(8f),
                PropertyFactory.lineOpacity(0.75f),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            )
        )
    }
    if (style.getLayer("kuda-routes-layer") == null) {
        style.addLayer(
            LineLayer("kuda-routes-layer", "kuda-routes").withProperties(
                PropertyFactory.lineColor(Expression.get("color")),
                PropertyFactory.lineWidth(
                    Expression.switchCase(Expression.get("selected"), Expression.literal(7f), Expression.literal(4.5f))
                ),
                PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            )
        )
    }
    if (style.getLayer("kuda-visits-layer") == null) {
        style.addLayer(
            CircleLayer("kuda-visits-layer", "kuda-visits").withProperties(
                PropertyFactory.circleRadius(
                    Expression.switchCase(Expression.get("selected"), Expression.literal(10f), Expression.literal(7.5f))
                ),
                PropertyFactory.circleColor(
                    Expression.switchCase(Expression.get("selected"), Expression.literal("#F59E0B"), Expression.literal("#4BE8C8"))
                ),
                PropertyFactory.circleStrokeWidth(2.5f),
                PropertyFactory.circleStrokeColor("#FFFFFF"),
            )
        )
    }
}
