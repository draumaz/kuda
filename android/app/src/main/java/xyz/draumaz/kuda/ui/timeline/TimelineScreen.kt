@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package xyz.draumaz.kuda.ui.timeline

import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LocationOff
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material.icons.rounded.Work
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sign
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import xyz.draumaz.kuda.KudaApp
import xyz.draumaz.kuda.data.DayTimeline
import xyz.draumaz.kuda.data.KudaApiClient
import xyz.draumaz.kuda.data.KudaSettings
import xyz.draumaz.kuda.data.Place
import xyz.draumaz.kuda.data.StartingPlace
import xyz.draumaz.kuda.data.TimelineItem
import xyz.draumaz.kuda.tracking.SyncWorker
import xyz.draumaz.kuda.ui.components.ExpressiveShapes
import xyz.draumaz.kuda.ui.components.FormatUtils
import xyz.draumaz.kuda.ui.components.GlassDefaults
import xyz.draumaz.kuda.ui.components.GlassSupported
import xyz.draumaz.kuda.ui.components.ShapeBadge
import xyz.draumaz.kuda.ui.components.TimelineMapView
import xyz.draumaz.kuda.ui.components.glass
import xyz.draumaz.kuda.ui.components.glassOr
import xyz.draumaz.kuda.ui.components.keyTapHaptic
import xyz.draumaz.kuda.ui.theme.ModeColors
import java.time.LocalDate

@Composable
fun TimelineScreen(
    app: KudaApp,
    settings: KudaSettings,
    darkTheme: Boolean,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val today = remember { LocalDate.now() }
    var selectedDate by remember { mutableStateOf(today) }
    val canGoNext = selectedDate < today
    val daySwipeState = remember { DaySwipeState() }
    var daysByDate by remember { mutableStateOf<Map<LocalDate, DayTimeline>>(emptyMap()) }
    val day = daysByDate[selectedDate]
    val diagnostics by app.tracker.diagnostics.collectAsStateWithLifecycle()
    var loading by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    val pullState = rememberPullToRefreshState()
    val view = LocalView.current
    var pullHapticFired by remember { mutableStateOf(false) }
    var pillHeightPx by remember { mutableIntStateOf(0) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var selectedItemId by remember(selectedDate) { mutableStateOf<Long?>(null) }
    var editingStart by remember(selectedDate) { mutableStateOf(false) }
    var editingItem by remember { mutableStateOf<TimelineItem?>(null) }

    LaunchedEffect(pullState.distanceFraction) {
        if (pullState.distanceFraction >= 1f) {
            if (!pullHapticFired) {
                view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                pullHapticFired = true
            }
        } else {
            pullHapticFired = false
        }
    }

    // Let a post-upload refresh run after any older pull still in flight.
    val fetchMutex = remember { Mutex() }
    suspend fun fetchDay(date: LocalDate): Unit = fetchMutex.withLock {
        val key = date.toString()
        loading = true
        errorMsg = null
        // Paint offline cache immediately before network returns.
        val cached = withContext(Dispatchers.IO) { app.localDb.readCachedDayJson(key) }
        if (cached != null) {
            runCatching { KudaApiClient.parseDayTimeline(cached) }.getOrNull()?.let { parsed ->
                daysByDate = daysByDate + (date to parsed.collapseVisits())
            }
        }
        if (settings.serverUrl.isBlank() || settings.authToken.isBlank()) {
            loading = false
            errorMsg = "Configure your server in Settings."
            return@withLock
        }
        val api = KudaApiClient(settings.serverUrl, settings.authToken)
        api.getDayRaw(key).fold(
            onSuccess = { raw ->
                withContext(Dispatchers.IO) { app.localDb.cacheDayJson(key, raw) }
                runCatching { KudaApiClient.parseDayTimeline(raw) }.getOrNull()?.let { parsed ->
                    daysByDate = daysByDate + (date to parsed.collapseVisits())
                }
                errorMsg = null
            },
            onFailure = { e ->
                if (cached == null) errorMsg = e.message ?: "Offline"
            },
        )
        loading = false
    }

    // Older servers omit the origin. Resolve it separately so swiping days
    // never waits for a second request, and never follow more than one day back.
    val leadingMove = day?.items?.firstOrNull()?.takeIf {
        it.kind == "move" && it.placeName.isBlank() &&
            (day.startingPlace?.name.isNullOrBlank() || day.startingPlace?.previousDay == true)
    }
    LaunchedEffect(selectedDate, leadingMove?.id, loading, settings.serverUrl, settings.authToken) {
        if (loading || leadingMove == null) return@LaunchedEffect
        val date = selectedDate
        val api = KudaApiClient(settings.serverUrl, settings.authToken)
        val nearby = api.listPlaces().getOrNull()?.let { leadingMove.nearestStart(it) }
        if (nearby == null && day?.startingPlace?.previousDay == true) return@LaunchedEffect
        val previous = date.minusDays(1)
        val priorDay = if (nearby != null) null else daysByDate[previous] ?: withContext(Dispatchers.IO) {
            val key = previous.toString()
            val cached = app.localDb.readCachedDayJson(key)
            val raw = cached ?: api.getDayRaw(key).getOrNull()?.also { app.localDb.cacheDayJson(key, it) }
            raw?.let { runCatching { KudaApiClient.parseDayTimeline(it) }.getOrNull() }
        }
        val origin = nearby ?: priorDay?.lastPlaceBefore(leadingMove) ?: return@LaunchedEffect
        val current = daysByDate[date] ?: return@LaunchedEffect
        if (current.items.firstOrNull()?.id == leadingMove.id && current.items.first().placeName.isBlank()) {
            daysByDate = daysByDate + (date to current.copy(startingPlace = origin))
        }
    }

    fun triggerRefresh() {
        if (refreshing) return
        scope.launch {
            refreshing = true
            val startedAt = SystemClock.uptimeMillis()
            try {
                if (selectedDate == today && settings.trackingEnabled && diagnostics.pendingQueueCount > 0) {
                    SyncWorker.enqueueNow(context, settings.wifiOnlySync)
                }
                fetchDay(selectedDate)
                val elapsed = SystemClock.uptimeMillis() - startedAt
                val minLingerMs = 650L
                if (elapsed < minLingerMs) {
                    delay(minLingerMs - elapsed)
                }
            } finally {
                refreshing = false
            }
        }
    }

    // A pull may read the server before the queued upload finishes.
    val lastSync = if (selectedDate == today) diagnostics.lastSyncTimeMs else 0L
    LaunchedEffect(selectedDate, settings.serverUrl, settings.authToken, lastSync) {
        fetchDay(selectedDate)
    }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(Modifier.fillMaxSize()) {
            // Interactive MapLibre top half
            Box(
                Modifier
                    .fillMaxWidth()
                    .weight(0.46f),
            ) {
                TimelineMapView(
                    date = selectedDate,
                    items = day?.items.orEmpty(),
                    selectedItemId = selectedItemId,
                    darkTheme = darkTheme,
                    modifier = Modifier.fillMaxSize(),
                    onSelectItem = { id ->
                        selectedItemId = id
                        editingItem = day?.items?.firstOrNull { it.id == id }
                    },
                )
            }

            // Scrollable M3 Expressive timeline sheet with Nickel-style horizontal day-seek swipe
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(0.54f),
            ) {
                DaySwipeHints(state = daySwipeState, canGoNext = canGoNext, gutter = 16.dp)
                Surface(
                    modifier = Modifier
                        .fillMaxSize()
                        .daySwipe(
                            state = daySwipeState,
                            canGoNext = canGoNext,
                            onPrevDay = { selectedDate = selectedDate.minusDays(1) },
                            onNextDay = { if (canGoNext) selectedDate = selectedDate.plusDays(1) },
                        ),
                    shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                    color = MaterialTheme.colorScheme.surface,
                ) {
                    PullToRefreshBox(
                        isRefreshing = refreshing,
                        onRefresh = ::triggerRefresh,
                        state = pullState,
                        modifier = Modifier.fillMaxSize(),
                        indicator = {},
                    ) {
                AnimatedContent(
                    targetState = selectedDate,
                    transitionSpec = {
                        val forward = targetState > initialState
                        (fadeIn(tween(230, delayMillis = 45, easing = FastOutSlowInEasing)) +
                            slideInHorizontally(tween(250, easing = FastOutSlowInEasing)) { if (forward) it / 12 else -it / 12 }) togetherWith
                            (fadeOut(tween(150, easing = FastOutSlowInEasing)) +
                                slideOutHorizontally(tween(180, easing = FastOutSlowInEasing)) { if (forward) -it / 12 else it / 12 }) using
                            SizeTransform(clip = false)
                    },
                    label = "dayContent",
                ) { shownDate ->
                val shownDay = daysByDate[shownDate]
                Column(Modifier.fillMaxSize()) {
                val summary = shownDay?.summary
                if (summary != null && (summary.visitCount > 0 || summary.totalDistanceM > 0)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SummaryChip(Icons.Rounded.Route, FormatUtils.formatDistance(summary.totalDistanceM, settings.imperialUnits))
                        SummaryChip(Icons.Rounded.Schedule, FormatUtils.formatDuration(summary.movingDurationMs))
                        SummaryChip(Icons.Rounded.Place, "${summary.visitCount}")
                    }
                } else {
                    Spacer(Modifier.height(10.dp))
                }

                val items = shownDay?.items.orEmpty()
                if (items.isEmpty()) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(
                                Icons.Rounded.LocationOff,
                                null,
                                Modifier.size(40.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                errorMsg ?: if (loading && shownDate == selectedDate) "Loading timeline…" else "No visits or trips recorded",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            val rawPts = shownDay?.rawPointCount ?: 0
                            if (rawPts > 0) {
                                Text(
                                    "$rawPts raw fixes synced for this day.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 112.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (items.first().kind == "move") {
                            item(key = "starting-place") {
                                StartingPlaceCard(shownDay?.startingPlace, items.first()) { editingStart = true }
                            }
                        }
                        items(items, key = { it.id }) { item ->
                            if (item.kind == "visit") {
                                VisitCard(
                                    item = item,
                                    selected = item.id == selectedItemId,
                                    onClick = {
                                        selectedItemId = item.id
                                        editingItem = item
                                    },
                                )
                            } else {
                                MoveConnectorRow(
                                    item = item,
                                    imperial = settings.imperialUnits,
                                    onClick = {
                                        selectedItemId = item.id
                                        editingItem = item
                                    },
                                )
                            }
                        }
                    }
                }
                }
                }
                }
            }
        }
        }

        // Floating frosted date pill + morphing refresh scallop directly beneath it
        val pillShape = RoundedCornerShape(32.dp)
        val pillColor = MaterialTheme.colorScheme.surfaceContainerHigh
        val density = LocalDensity.current
        val pillBottomDp = if (pillHeightPx > 0) with(density) { pillHeightPx.toDp() } else 52.dp

        PullToRefreshDefaults.LoadingIndicator(
            state = pullState,
            isRefreshing = refreshing,
            maxDistance = 64.dp,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 10.dp + pillBottomDp)
                .zIndex(3f),
        )

        Surface(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 10.dp)
                .onSizeChanged { pillHeightPx = it.height }
                .zIndex(4f)
                .then(
                    if (GlassSupported) Modifier.glass(pillShape, pillColor.copy(alpha = GlassDefaults.CardTint))
                    else Modifier
                ),
            shape = pillShape,
            color = glassOr(pillColor.copy(alpha = 0.92f)),
            shadowElevation = if (GlassSupported) 0.dp else 8.dp,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                IconButton(onClick = { selectedDate = selectedDate.minusDays(1) }) {
                    Icon(Icons.Rounded.ChevronLeft, "Previous day")
                }
                AnimatedContent(
                    targetState = selectedDate,
                    transitionSpec = {
                        val forward = targetState > initialState
                        (fadeIn(tween(200, easing = FastOutSlowInEasing)) +
                            slideInHorizontally(tween(220, easing = FastOutSlowInEasing)) { if (forward) it / 5 else -it / 5 }) togetherWith
                            (fadeOut(tween(130, easing = FastOutSlowInEasing)) +
                                slideOutHorizontally(tween(160, easing = FastOutSlowInEasing)) { if (forward) -it / 5 else it / 5 }) using
                            SizeTransform(clip = false)
                    },
                    label = "datePill",
                ) { shownDate ->
                    Text(
                        FormatUtils.formatDateLabel(shownDate),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(horizontal = 10.dp),
                    )
                }
                IconButton(
                    onClick = { if (canGoNext) selectedDate = selectedDate.plusDays(1) },
                    enabled = canGoNext,
                ) {
                    Icon(Icons.Rounded.ChevronRight, "Next day")
                }
                IconButton(onClick = ::triggerRefresh) {
                    Icon(Icons.Rounded.Refresh, "Refresh")
                }
            }
        }
    }

    if (editingStart) {
        val move = day?.items?.firstOrNull()
        if (move?.kind == "move") {
            EditStartingPlace(move, day.startingPlace, settings, onClose = { editingStart = false }) { updated ->
                editingStart = false
                daysByDate = daysByDate + (selectedDate to day.copy(items = day.items.map {
                    if (it.id == updated.id) updated else it
                }))
                scope.launch { fetchDay(selectedDate) }
            }
        }
    }

    editingItem?.let { item ->
        if (item.visitParts.isNotEmpty()) {
            AlertDialog(
                onDismissRequest = { editingItem = null },
                title = { Text(item.placeName.ifBlank { "Visits" }) },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        Text("Choose a visit to edit")
                        item.visitParts.forEach { part ->
                            TextButton(onClick = { editingItem = part }) {
                                Text("${FormatUtils.formatTime(part.startMs)} – ${FormatUtils.formatTime(part.endMs)}")
                            }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { editingItem = null }) { Text("Close") } },
            )
            return@let
        }
        VisitDetailSheet(
            item = item,
            settings = settings,
            onDismiss = { editingItem = null },
            onSave = { patch ->
                scope.launch {
                    val api = KudaApiClient(settings.serverUrl, settings.authToken)
                    api.updateTimelineItem(item.id, patch).onSuccess { updated ->
                        if (updated.retroactiveUpdated > 0) {
                            val n = updated.retroactiveUpdated
                            Toast.makeText(
                                context,
                                "Updated $n past ${if (n == 1) "visit" else "visits"}",
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    }
                    editingItem = null
                    fetchDay(selectedDate)
                }
            },
            onRefreshPoi = { query ->
                val api = KudaApiClient(settings.serverUrl, settings.authToken)
                api.refreshVisitPlace(item.id, query).onSuccess {
                    if (query == null) {
                        editingItem = it
                        scope.launch { fetchDay(selectedDate) }
                    } else {
                        editingItem = item.copy(candidates = it.candidates)
                    }
                }
            },
            onDelete = {
                scope.launch {
                    val api = KudaApiClient(settings.serverUrl, settings.authToken)
                    api.deleteTimelineItem(item.id)
                    editingItem = null
                    fetchDay(selectedDate)
                }
            },
        )
    }
}

@Composable
private fun SummaryChip(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(icon, null, Modifier.size(15.dp), tint = MaterialTheme.colorScheme.primary)
            Text(text, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun StartingPlaceCard(place: StartingPlace?, move: TimelineItem, onEdit: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val manual = move.placeName.isNotBlank()
    val point = if (manual) move.routeStart() else place?.let { it.lon to it.lat } ?: move.routeStart()
    val detail = (if (manual) move.placeAddress else place?.address)?.takeIf { it.isNotBlank() }
        ?: point?.let { (lon, lat) -> String.format(java.util.Locale.ROOT, "%.4f, %.4f", lat, lon) }
        ?: "Location unavailable"
    val category = if (manual) move.placeCategory else place?.category.orEmpty()
    Surface(onClick = onEdit, shape = RoundedCornerShape(24.dp), color = cs.surfaceContainerLow) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ShapeBadge(
                icon = ModeColors.categoryIcon(category),
                shape = ExpressiveShapes.forKey(category.ifBlank { "origin" }),
                container = cs.secondaryContainer,
                content = cs.onSecondaryContainer,
            )
            Column(Modifier.weight(1f)) {
                Text(
                    move.placeName.ifBlank { place?.name.orEmpty().ifBlank { "Starting point" } },
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(detail, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    if (!manual && place?.previousDay == true) "Last place from previous day" else "Start of route",
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.primary,
                )
            }
            Icon(Icons.Rounded.Edit, "Edit starting place", tint = cs.primary)
        }
    }
}

@Composable
private fun EditStartingPlace(
    move: TimelineItem,
    origin: StartingPlace?,
    settings: KudaSettings,
    onClose: () -> Unit,
    onSaved: (TimelineItem) -> Unit,
) {
    val api = remember(settings.serverUrl, settings.authToken) { KudaApiClient(settings.serverUrl, settings.authToken) }
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(move.placeName.ifBlank { origin?.name.orEmpty() }) }
    var selected by remember { mutableStateOf<Place?>(null) }
    var places by remember { mutableStateOf(emptyList<Pair<Place, Double>>()) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(api, move.id) {
        api.listPlaces().onSuccess { places = move.knownStarts(it) }
            .onFailure { error = "Couldn’t load places. You can still enter a name." }
    }
    AlertDialog(
        onDismissRequest = { if (!saving) onClose() },
        title = { Text("Edit starting place") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it; selected = null },
                    singleLine = true,
                    enabled = !saving,
                    label = { Text("Place name") },
                    shape = RoundedCornerShape(18.dp),
                )
                Text("Only changes the start of this trip.", style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(vertical = 10.dp))
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                val choices = places.sortedByDescending { name.isNotBlank() && it.first.name.contains(name.trim(), true) }
                choices.take(5).forEach { (place, distance) ->
                    TextButton(
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !saving,
                        onClick = { name = place.name; selected = place },
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(place.name)
                            if (place.address.isNotBlank()) Text(place.address, maxLines = 1,
                                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                        }
                        if (selected == place) Icon(Icons.Rounded.Check, "Selected")
                        else if (distance.isFinite()) Text(FormatUtils.formatDistance(distance, settings.imperialUnits))
                    }
                }
            }
        },
        dismissButton = { TextButton(enabled = !saving, onClick = onClose) { Text("Cancel") } },
        confirmButton = {
            Button(enabled = !saving && name.isNotBlank(), onClick = {
                saving = true
                val match = selected ?: places.firstOrNull { it.first.name.equals(name.trim(), true) }?.first
                val patch = JSONObject().put("user_confirmed", true)
                if (match != null) {
                    patch.put("place_id", match.id)
                } else {
                    patch.put("place_name", name.trim()).put("place_address", "").put("place_category", "place")
                }
                scope.launch {
                    api.updateTimelineItem(move.id, patch).onSuccess(onSaved).onFailure {
                        saving = false
                        error = "Couldn’t save the starting place. Try again."
                    }
                }
            }) { Text("Save") }
        },
    )
}

@Composable
private fun VisitCard(
    item: TimelineItem,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .keyTapHaptic()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(24.dp),
        color = if (selected) cs.primaryContainer else cs.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ShapeBadge(
                icon = ModeColors.categoryIcon(item.placeCategory),
                shape = ExpressiveShapes.forKey(item.placeCategory.ifBlank { item.placeName }),
                container = if (item.userConfirmed) cs.primary else cs.secondaryContainer,
                content = if (item.userConfirmed) cs.onPrimary else cs.onSecondaryContainer,
            )
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(
                        item.placeName.ifBlank { "Resolving place…" },
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (item.userConfirmed) {
                        Icon(Icons.Rounded.Verified, "Confirmed", Modifier.size(16.dp), tint = cs.primary)
                    }
                }
                Text(
                    item.placeAddress.ifBlank { String.format(java.util.Locale.ROOT, "%.4f, %.4f", item.lat, item.lon) },
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    item.timeSummary(),
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.primary,
                )
            }
        }
    }
}

private fun TimelineItem.timeSummary(): String =
    "${FormatUtils.formatTime(startMs)} – ${FormatUtils.formatTime(endMs)} · ${FormatUtils.formatDuration(endMs - startMs)}"

@Composable
private fun MoveConnectorRow(
    item: TimelineItem,
    imperial: Boolean,
    onClick: () -> Unit,
) {
    val color = ModeColors.harmonized(item.activityMode)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .keyTapHaptic()
            .clickable(onClick = onClick)
            .padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            Modifier
                .width(4.dp)
                .height(26.dp)
                .clip(CircleShape)
                .background(color),
        )
        Icon(ModeColors.icon(item.activityMode), null, Modifier.size(18.dp), tint = color)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                "${ModeColors.label(item.activityMode)} · ${FormatUtils.formatDistance(item.distanceM, imperial)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                item.timeSummary(),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun VisitDetailSheet(
    item: TimelineItem,
    settings: KudaSettings,
    onDismiss: () -> Unit,
    onSave: (JSONObject) -> Unit,
    onRefreshPoi: suspend (String?) -> Result<TimelineItem>,
    onDelete: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = Modifier.statusBarsPadding().imePadding(),
        sheetState = sheetState,
        contentWindowInsets = { WindowInsets(0) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.navigationBars.exclude(WindowInsets.ime))
                .padding(horizontal = 20.dp)
                .padding(bottom = 16.dp),
        ) {
            if (item.kind == "visit") {
                val lookupScope = rememberCoroutineScope()
                var lookingUp by remember(item.id) { mutableStateOf(false) }
                var lookupFailed by remember(item.id) { mutableStateOf(false) }
                var lookupVersion by remember(item.id) { mutableIntStateOf(0) }
                var editedName by remember(item.id) { mutableStateOf<String?>(null) }
                var nameTyped by remember(item.id) { mutableStateOf(false) }
                var editedAddress by remember(item.id) { mutableStateOf<String?>(null) }
                val name = editedName ?: item.placeName
                val address = editedAddress ?: item.placeAddress
                var selectedPlaceId by remember(item.id) { mutableStateOf(item.placeId) }
                var pendingSave by remember(item) { mutableStateOf<PendingRename?>(null) }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                        .animateContentSize(tween(340, easing = FastOutSlowInEasing)),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("Edit Visit", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "${FormatUtils.formatTime(item.startMs)} – ${FormatUtils.formatTime(item.endMs)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = name,
                        onValueChange = { editedName = it; nameTyped = true },
                        label = { Text("Place name") },
                        singleLine = true,
                        shape = RoundedCornerShape(18.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = address,
                        onValueChange = { editedAddress = it },
                        label = { Text("Address") },
                        singleLine = true,
                        shape = RoundedCornerShape(18.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val pillPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)
                        FilledTonalButton(
                            contentPadding = pillPadding,
                            onClick = {
                                pendingSave = PendingRename(
                                    name = name.trim().ifBlank { "Home" },
                                    category = "home",
                                    address = address.trim(),
                                    placeId = null,
                                    customLabel = "home",
                                    radiusM = 100.0,
                                    isHomeOrWork = true,
                                )
                            },
                        ) {
                            Icon(Icons.Rounded.Home, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Home", maxLines = 1, softWrap = false)
                        }
                        FilledTonalButton(
                            contentPadding = pillPadding,
                            onClick = {
                                pendingSave = PendingRename(
                                    name = name.trim().ifBlank { "Work" },
                                    category = "work",
                                    address = address.trim(),
                                    placeId = null,
                                    customLabel = "work",
                                    radiusM = 100.0,
                                    isHomeOrWork = true,
                                )
                            },
                        ) {
                            Icon(Icons.Rounded.Work, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Work", maxLines = 1, softWrap = false)
                        }
                        FilledTonalButton(
                            contentPadding = pillPadding,
                            enabled = !lookingUp,
                            onClick = {
                                if (!lookingUp) {
                                    lookingUp = true
                                    lookupFailed = false
                                    val query = name.trim().takeIf {
                                        nameTyped && it.isNotEmpty() && it != item.placeName.trim()
                                    }
                                    lookupScope.launch {
                                        try {
                                            onRefreshPoi(query)
                                                .onSuccess { result ->
                                                    if (editedName == null && editedAddress == null) {
                                                        selectedPlaceId = result.placeId
                                                    }
                                                    lookupVersion++
                                                }
                                                .onFailure { lookupFailed = true }
                                        } finally {
                                            lookingUp = false
                                        }
                                    }
                                }
                            },
                        ) {
                            if (lookingUp) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            } else {
                                Icon(Icons.Rounded.TravelExplore, null, Modifier.size(16.dp))
                            }
                            Spacer(Modifier.width(4.dp))
                            Text("Lookup", maxLines = 1, softWrap = false)
                        }
                    }
                    val status = when {
                        lookingUp -> "Looking up nearby places…"
                        lookupFailed -> "Lookup failed. Tap Lookup to retry."
                        item.candidates.isNotEmpty() -> "Nearby places"
                        lookupVersion > 0 -> "No nearby places found"
                        else -> null
                    }
                    if (status != null) {
                        Text(
                            status,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            style = MaterialTheme.typography.labelLarge,
                            color = when {
                                lookupFailed -> MaterialTheme.colorScheme.error
                                lookingUp -> MaterialTheme.colorScheme.primary
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                    item.candidates.take(4).forEachIndexed { index, c ->
                        val reveal = remember(lookupVersion) { Animatable(if (lookupVersion == 0) 1f else 0f) }
                        LaunchedEffect(reveal) {
                            if (reveal.value < 1f) {
                                reveal.animateTo(1f, tween(300, delayMillis = index * 45, easing = FastOutSlowInEasing))
                            }
                        }
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .graphicsLayer {
                                    alpha = reveal.value * if (lookingUp) 0.55f else 1f
                                    translationY = (1f - reveal.value) * 14.dp.toPx()
                                }
                                .clip(RoundedCornerShape(16.dp))
                                .clickable(enabled = !lookingUp) {
                                    nameTyped = false
                                    editedName = c.name
                                    editedAddress = c.address
                                    selectedPlaceId = c.placeId
                                },
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = RoundedCornerShape(16.dp),
                        ) {
                            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(ModeColors.categoryIcon(c.category), null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(c.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                                    Text(
                                        "${c.address.ifBlank { c.category }} · ${FormatUtils.formatDistance(c.distanceM, settings.imperialUnits)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = onDelete) {
                        Icon(Icons.Rounded.Delete, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Delete")
                    }
                    Button(onClick = {
                        val trimmed = name.trim()
                        val orig = item.placeName.trim()
                        if (trimmed.isNotEmpty() && trimmed != orig) {
                            pendingSave = PendingRename(
                                name = trimmed,
                                category = null,
                                address = address.trim(),
                                placeId = selectedPlaceId,
                                customLabel = "",
                                radiusM = 80.0,
                                isHomeOrWork = false,
                            )
                        } else {
                            val obj = JSONObject()
                                .put("place_name", trimmed)
                                .put("place_address", address.trim())
                                .put("user_confirmed", true)
                            selectedPlaceId?.let { obj.put("place_id", it) }
                            onSave(obj)
                        }
                    }) {
                        Icon(Icons.Rounded.Check, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Confirm")
                    }
                }

                pendingSave?.let { pending ->
                    StickyRenameDialog(
                        pending = pending,
                        onDismiss = { pendingSave = null },
                        onThisVisitOnly = {
                            val obj = JSONObject()
                                .put("place_name", pending.name)
                                .put("place_address", pending.address)
                                .put("user_confirmed", true)
                                .put("save_as_custom", false)
                                .put("apply_retroactive", false)
                            pending.placeId?.let { obj.put("place_id", it) }
                            pendingSave = null
                            onSave(obj)
                        },
                        onConfirm = { sticky, retroactive ->
                            val obj = JSONObject()
                                .put("place_name", pending.name)
                                .put("place_address", pending.address)
                                .put("user_confirmed", true)
                                .put("save_as_custom", sticky)
                                .put("apply_retroactive", retroactive)
                                .put("radius_m", pending.radiusM)
                            pending.category?.let { obj.put("place_category", it) }
                            if (pending.customLabel.isNotEmpty()) {
                                obj.put("custom_label", pending.customLabel)
                            }
                            pending.placeId?.let { obj.put("place_id", it) }
                            pendingSave = null
                            onSave(obj)
                        },
                    )
                }
            } else {
                Text("Edit Activity Mode", style = MaterialTheme.typography.headlineSmall)
                val modes = listOf("driving", "walking", "cycling", "transit", "flying")
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    modes.forEach { mode ->
                        val color = ModeColors.harmonized(mode)
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(18.dp))
                                .clickable {
                                    onSave(JSONObject().put("activity_mode", mode).put("user_confirmed", true))
                                },
                            color = if (item.activityMode.equals(mode, true)) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = RoundedCornerShape(18.dp),
                        ) {
                            Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(ModeColors.icon(mode), null, tint = color)
                                Spacer(Modifier.width(12.dp))
                                Text(ModeColors.label(mode), style = MaterialTheme.typography.titleMedium)
                            }
                        }
                    }
                }
                TextButton(onClick = onDelete) {
                    Icon(Icons.Rounded.Delete, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Delete Segment")
                }
            }
        }
    }
}

private data class PendingRename(
    val name: String,
    val category: String?,
    val address: String,
    val placeId: Long?,
    val customLabel: String,
    val radiusM: Double,
    val isHomeOrWork: Boolean,
)

@Composable
private fun StickyRenameDialog(
    pending: PendingRename,
    onDismiss: () -> Unit,
    onThisVisitOnly: () -> Unit,
    onConfirm: (sticky: Boolean, retroactive: Boolean) -> Unit,
) {
    var sticky by remember(pending) { mutableStateOf(false) }
    var retroactive by remember(pending) { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Remember \"${pending.name}\"?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Choose how Kuda should apply this location name.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { sticky = !sticky }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = sticky, onCheckedChange = { sticky = it })
                    Spacer(Modifier.width(6.dp))
                    Column {
                        Text("Always use for this location", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Automatically name future visits here",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { retroactive = !retroactive }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = retroactive, onCheckedChange = { retroactive = it })
                    Spacer(Modifier.width(6.dp))
                    Column {
                        Text("Apply to past visits too", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Retroactively rename earlier visits at this spot",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = if (pending.isHomeOrWork) onDismiss else onThisVisitOnly) {
                Text(if (pending.isHomeOrWork) "Cancel" else "This visit only")
            }
        },
        confirmButton = {
            Button(onClick = { onConfirm(sticky, retroactive) }) {
                Text("Save")
            }
        },
    )
}

private val SwipeThreshold = 48.dp
private val SwipeReach = 96.dp

/** Tracks the timeline sheet's horizontal drag offset and arming state (ported from Nickel's EntrySheet.kt). */
private class DaySwipeState {
    val offset = Animatable(0f)
    var armed by mutableStateOf(false)
}

@Composable
private fun Modifier.daySwipe(
    state: DaySwipeState,
    canGoNext: Boolean,
    onPrevDay: () -> Unit,
    onNextDay: () -> Unit,
): Modifier {
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val springBack = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    val currentCanGoNext by rememberUpdatedState(canGoNext)
    val currentOnPrev by rememberUpdatedState(onPrevDay)
    val currentOnNext by rememberUpdatedState(onNextDay)

    return pointerInput(Unit) {
        val threshold = SwipeThreshold.toPx()
        val reach = SwipeReach.toPx()
        var total = 0f

        fun release() {
            if (state.armed) {
                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                if (total > 0f) currentOnPrev() else if (currentCanGoNext) currentOnNext()
            }
            state.armed = false
            scope.launch { state.offset.animateTo(0f, springBack) }
        }

        detectHorizontalDragGestures(
            onDragStart = { total = 0f },
            onDragEnd = ::release,
            onDragCancel = ::release,
        ) { change, dragAmount ->
            change.consume()
            total += dragAmount
            val blocked = total < 0f && !currentCanGoNext
            val effective = if (blocked) total * 0.2f else total
            val eased = sign(effective) * reach * (1 - exp(-abs(effective) / reach))
            scope.launch { state.offset.snapTo(eased) }

            val nowArmed = !blocked && abs(total) >= threshold
            if (nowArmed && !state.armed) {
                haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
            }
            state.armed = nowArmed
        }
    }.graphicsLayer {
        translationX = state.offset.value
        alpha = 1f - 0.16f * (abs(state.offset.value) / SwipeReach.toPx()).coerceIn(0f, 1f)
    }
}

/**
 * Circular edge hints uncovered as the timeline panel is dragged left or right (adapted from
 * Nickel's KindSwipeHints in EntrySheet.kt).
 */
@Composable
private fun BoxScope.DaySwipeHints(
    state: DaySwipeState,
    canGoNext: Boolean,
    gutter: Dp,
) {
    val popped by animateFloatAsState(
        if (state.armed) 1.15f else 1f,
        MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "dayHintPop",
    )
    listOf(true, false).forEach { onLeft ->
        if (!onLeft && !canGoNext) return@forEach
        Box(
            Modifier
                .align(if (onLeft) AbsoluteAlignment.CenterLeft else AbsoluteAlignment.CenterRight)
                .size(40.dp)
                .graphicsLayer {
                    val uncovered = (if (onLeft) state.offset.value else -state.offset.value).coerceAtLeast(0f)
                    val armedAt = SwipeReach.toPx() * (1 - exp(-SwipeThreshold.toPx() / SwipeReach.toPx()))
                    val progress = (uncovered / armedAt).coerceIn(0f, 1f)
                    val centre = (uncovered - gutter.toPx()) / 2
                    translationX = (centre - size.width / 2) * if (onLeft) 1 else -1
                    alpha = progress
                    val scale = (0.5f + 0.5f * progress) * popped
                    scaleX = scale
                    scaleY = scale
                }
                .background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (onLeft) Icons.Rounded.ChevronLeft else Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}
