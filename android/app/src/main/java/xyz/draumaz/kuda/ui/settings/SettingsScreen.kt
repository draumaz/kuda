@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package xyz.draumaz.kuda.ui.settings

import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.LocationOff
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import xyz.draumaz.kuda.BuildConfig
import xyz.draumaz.kuda.KudaApp
import xyz.draumaz.kuda.R
import xyz.draumaz.kuda.data.EngineMode
import xyz.draumaz.kuda.data.KudaApiClient
import xyz.draumaz.kuda.data.KudaSettings
import xyz.draumaz.kuda.data.ThemeMode
import xyz.draumaz.kuda.data.TrackingPreset
import xyz.draumaz.kuda.tracking.SyncWorker
import xyz.draumaz.kuda.ui.components.ExpressiveShapes
import xyz.draumaz.kuda.ui.components.FormatUtils
import xyz.draumaz.kuda.ui.components.KineticModal
import xyz.draumaz.kuda.ui.components.ShapeBadge
import xyz.draumaz.kuda.ui.components.groupRowClip

@Composable
fun SettingsScreen(
    app: KudaApp,
    settings: KudaSettings,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val diag by app.tracker.diagnostics.collectAsStateWithLifecycle()

    var serverUrl by remember(settings.serverUrl) { mutableStateOf(settings.serverUrl) }
    var authToken by remember(settings.authToken) { mutableStateOf(settings.authToken) }
    var connMsg by remember { mutableStateOf<String?>(null) }
    var showEngineModal by remember { mutableStateOf(false) }
    var importPhase by remember { mutableStateOf<ImportPhase>(ImportPhase.Idle) }
    val locale = LocalLocale.current.platformLocale

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            if (settings.serverUrl.isBlank() || settings.authToken.isBlank()) {
                Toast.makeText(context, "Configure server first", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val totalBytes = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
                }.getOrNull()?.takeIf { it > 0L }
                    ?: runCatching {
                        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else -1L
                        }
                    }.getOrNull()
                    ?: -1L
            }
            importPhase = ImportPhase.Uploading(0L, totalBytes)
            val stream = withContext(Dispatchers.IO) { context.contentResolver.openInputStream(uri) }
            if (stream == null) {
                importPhase = ImportPhase.Failed("Could not open file")
                return@launch
            }
            val result = withContext(Dispatchers.IO) {
                stream.use { s ->
                    KudaApiClient(settings.serverUrl, settings.authToken).importGoogleJson(
                        inputStream = s,
                        totalBytes = totalBytes,
                        onUploading = { sent, total ->
                            scope.launch(Dispatchers.Main) {
                                importPhase = ImportPhase.Uploading(sent, total)
                            }
                        },
                        onIngesting = {
                            scope.launch(Dispatchers.Main) {
                                importPhase = ImportPhase.Ingesting
                            }
                        },
                    )
                }
            }
            result.fold(
                onSuccess = { msg ->
                    importPhase = ImportPhase.Done(msg)
                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                },
                onFailure = { e ->
                    val err = e.message ?: "Unknown error"
                    importPhase = ImportPhase.Failed(err)
                    Toast.makeText(context, "Import failed: $err", Toast.LENGTH_LONG).show()
                },
            )
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .imePadding(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 112.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text("Settings", style = MaterialTheme.typography.headlineLarge)
        }

        // Live Tracker Diagnostics card
        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(28.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Column(Modifier.weight(1f)) {
                            Text("Background Tracking", style = MaterialTheme.typography.titleMedium)
                            Text(
                                if (settings.trackingEnabled) "${diag.state.label} · ${diag.lastActivity}" else "Off · View and edit only",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Switch(
                            checked = settings.trackingEnabled,
                            onCheckedChange = { enabled ->
                                scope.launch {
                                    app.settingsStore.setTrackingEnabled(enabled)
                                    app.tracker.startOrReconfigure()
                                }
                            },
                        )
                    }
                    if (settings.trackingEnabled) {
                        if (diag.engineName.isNotBlank()) {
                            Text("Engine: ${diag.engineName}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        val lastFixLabel = if (diag.lastFixTimeMs > 0L) {
                            "Last fix: ${FormatUtils.formatTime(diag.lastFixTimeMs)} (±${diag.lastFixAccuracyM.toInt()}m)"
                        } else {
                            "Last fix: Waiting for movement"
                        }
                        Text(lastFixLabel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(
                        "Queue: ${diag.pendingQueueCount} pending · ${diag.lastSyncStatus}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = {
                            SyncWorker.enqueueNow(context, settings.wifiOnlySync)
                            Toast.makeText(context, "Sync queued", Toast.LENGTH_SHORT).show()
                        }) {
                            Icon(Icons.Rounded.Sync, null)
                            Spacer(Modifier.width(6.dp))
                            Text("Sync Now")
                        }
                        FilledTonalButton(enabled = settings.trackingEnabled, onClick = {
                            app.tracker.forceSingleFix { ok ->
                                Toast.makeText(context, if (ok) "Fix queued" else "No fix yet", Toast.LENGTH_SHORT).show()
                            }
                        }) {
                            Icon(Icons.Rounded.MyLocation, null)
                            Spacer(Modifier.width(6.dp))
                            Text("Force Fix")
                        }
                    }
                }
            }
        }

        // Server connection
        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(28.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Server Connection", style = MaterialTheme.typography.titleMedium)
                    OutlinedTextField(
                        value = serverUrl,
                        onValueChange = { serverUrl = it },
                        label = { Text("Server URL") },
                        singleLine = true,
                        shape = RoundedCornerShape(18.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = authToken,
                        onValueChange = { authToken = it },
                        label = { Text("Bearer Token") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        shape = RoundedCornerShape(18.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    connMsg?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
                    Button(onClick = {
                        scope.launch {
                            val norm = KudaApiClient.normalizeUrl(serverUrl)
                            app.settingsStore.setServerConfig(norm, authToken.trim())
                            KudaApiClient(norm, authToken.trim()).ping().fold(
                                onSuccess = { connMsg = "Saved · Connected to v${it.version} (${it.totalPoints} pts)" },
                                onFailure = { e -> connMsg = "Saved · Test failed: ${e.message}" },
                            )
                        }
                    }) {
                        Text("Save & Test")
                    }
                }
            }
        }

        // Battery presets
        item {
            SectionTitle("Tracking Efficiency")
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                val modes = listOf(null) + TrackingPreset.entries
                val selected = settings.preset.takeIf { settings.trackingEnabled }
                modes.forEachIndexed { idx, p ->
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .groupRowClip(idx == 0, idx == modes.lastIndex)
                            .clickable {
                                scope.launch {
                                    app.settingsStore.setPreset(p)
                                    app.tracker.startOrReconfigure()
                                }
                            },
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                    ) {
                        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = selected == p, onClick = null)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(p?.label ?: "Off", style = MaterialTheme.typography.titleSmall)
                                Text(p?.subtitle ?: "View and edit trips without recording this device’s location.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Icon(if (p == null) Icons.Rounded.LocationOff else Icons.Rounded.BatterySaver, null, tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        }

        // Engine + sync toggles
        item {
            SectionTitle("Location Engine & Sync")
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Surface(
                    modifier = Modifier.fillMaxWidth().groupRowClip(first = true, last = false),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Row(
                        modifier = Modifier
                            .clickable { showEngineModal = true }
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Location Engine", style = MaterialTheme.typography.titleSmall)
                            Text(settings.engineMode.label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Icon(Icons.Rounded.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Surface(
                    modifier = Modifier.fillMaxWidth().groupRowClip(first = false, last = false),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Wi-Fi only uploads", style = MaterialTheme.typography.titleSmall)
                            Text("Hold batches until on unmetered Wi-Fi", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = settings.wifiOnlySync, onCheckedChange = { v ->
                            scope.launch {
                                app.settingsStore.setWifiOnly(v)
                                SyncWorker.ensurePeriodicScheduled(context, v, replace = true)
                            }
                        })
                    }
                }
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .groupRowClip(first = false, last = true)
                        .animateContentSize(),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    val busy = importPhase is ImportPhase.Uploading || importPhase is ImportPhase.Ingesting
                    val cs = MaterialTheme.colorScheme
                    val subtitle = when (val phase = importPhase) {
                        ImportPhase.Idle -> "Timeline.json, Records.json, or Semantic History"
                        is ImportPhase.Uploading -> {
                            val sentMb = String.format(locale, "%.1f", phase.bytesSent / 1_048_576.0)
                            if (phase.totalBytes > 0L) {
                                val totalMb = String.format(locale, "%.1f", phase.totalBytes / 1_048_576.0)
                                val pct = ((phase.bytesSent * 100L) / phase.totalBytes).coerceIn(0L, 100L)
                                "Uploading… $sentMb / $totalMb MB ($pct%)"
                            } else {
                                "Uploading… $sentMb MB"
                            }
                        }
                        ImportPhase.Ingesting -> "Ingesting & segmenting visits on server…"
                        is ImportPhase.Done -> phase.summary
                        is ImportPhase.Failed -> "Failed: ${phase.error}"
                    }
                    val subtitleColor = when (importPhase) {
                        is ImportPhase.Done -> cs.primary
                        is ImportPhase.Failed -> cs.error
                        else -> cs.onSurfaceVariant
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !busy) { importLauncher.launch(arrayOf("application/json", "*/*")) }
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            when (importPhase) {
                                is ImportPhase.Uploading, ImportPhase.Ingesting -> {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(22.dp),
                                        strokeWidth = 2.5.dp,
                                    )
                                }
                                is ImportPhase.Done -> Icon(Icons.Rounded.CheckCircle, null, tint = cs.primary)
                                else -> Icon(Icons.Rounded.UploadFile, null, tint = cs.primary)
                            }
                            Column(Modifier.weight(1f)) {
                                Text("Import Google Timeline JSON", style = MaterialTheme.typography.titleSmall)
                                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = subtitleColor)
                            }
                        }
                        AnimatedVisibility(visible = busy) {
                            val phase = importPhase
                            if (phase is ImportPhase.Uploading && phase.totalBytes > 0L) {
                                val fraction = (phase.bytesSent.toFloat() / phase.totalBytes.toFloat()).coerceIn(0f, 1f)
                                LinearProgressIndicator(
                                    progress = { fraction },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            } else {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            }
                        }
                    }
                }
            }
        }

        // Appearance
        item {
            SectionTitle("Appearance")
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Surface(
                    modifier = Modifier.fillMaxWidth().groupRowClip(first = true, last = false),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Row(
                        modifier = Modifier
                            .clickable {
                                scope.launch {
                                    val next = when (settings.themeMode) {
                                        ThemeMode.SYSTEM -> ThemeMode.DARK
                                        ThemeMode.DARK -> ThemeMode.LIGHT
                                        ThemeMode.LIGHT -> ThemeMode.SYSTEM
                                    }
                                    app.settingsStore.setThemeMode(next)
                                }
                            }
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Theme", style = MaterialTheme.typography.titleSmall)
                            Text(settings.themeMode.label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                Surface(
                    modifier = Modifier.fillMaxWidth().groupRowClip(first = false, last = false),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Vivid Monet Dynamic Color", style = MaterialTheme.typography.titleSmall)
                            Text("Boost wallpaper hues across surfaces", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = settings.dynamicColor, onCheckedChange = { v -> scope.launch { app.settingsStore.setDynamicColor(v) } })
                    }
                }
                Surface(
                    modifier = Modifier.fillMaxWidth().groupRowClip(first = false, last = true),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Imperial Units", style = MaterialTheme.typography.titleSmall)
                            Text("Show miles & feet instead of km & m", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = settings.imperialUnits, onCheckedChange = { v -> scope.launch { app.settingsStore.setImperialUnits(v) } })
                    }
                }
            }
        }

        item {
            SettingsVersionFooter()
        }
    }

    EnginePickerModal(
        visible = showEngineModal,
        selected = settings.engineMode,
        onDismiss = { showEngineModal = false },
        onSelect = { mode ->
            scope.launch {
                app.settingsStore.setEngineMode(mode)
                app.tracker.startOrReconfigure()
            }
        },
    )
}

private sealed interface ImportPhase {
    data object Idle : ImportPhase
    data class Uploading(val bytesSent: Long, val totalBytes: Long) : ImportPhase
    data object Ingesting : ImportPhase
    data class Done(val summary: String) : ImportPhase
    data class Failed(val error: String) : ImportPhase
}

private data class EngineOption(
    val mode: EngineMode,
    val title: String,
    val description: String,
    val highlights: String,
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
)

@Composable
private fun EnginePickerModal(
    visible: Boolean,
    selected: EngineMode,
    onDismiss: () -> Unit,
    onSelect: (EngineMode) -> Unit,
) {
    val options = remember {
        listOf(
            EngineOption(
                mode = EngineMode.AUTO_GMS,
                title = "Auto — Play Services",
                description = "Uses Google Play Services Fused Location, hardware activity recognition (walking, driving, still), and 120m exit geofences so Kuda sleeps near 0% battery while stationary. Falls back to AOSP automatically if unavailable.",
                highlights = "Best battery · Indoor Wi-Fi/cell accuracy · Auto mode detection",
                icon = Icons.Rounded.MyLocation,
            ),
            EngineOption(
                mode = EngineMode.AOSP_ONLY,
                title = "AOSP Only",
                description = "Uses Android's built-in Fused provider with hardware batching and the low-power Significant Motion sensor. Zero Play Services calls; indoor fixes are coarser and travel mode is inferred from speed.",
                highlights = "No Play Services · Hardware motion wakeup",
                icon = Icons.Rounded.Memory,
            ),
        )
    }

    KineticModal(visible = visible, onDismiss = onDismiss) { dismiss ->
        val cs = MaterialTheme.colorScheme
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                ShapeBadge(
                    icon = Icons.Rounded.MyLocation,
                    shape = MaterialShapes.Cookie9Sided,
                    size = 52.dp,
                    container = cs.primaryContainer,
                    content = cs.onPrimaryContainer,
                )
                Column {
                    Text("Location Engine", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "Choose how Kuda tracks your location in the background.",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                options.forEachIndexed { idx, opt ->
                    val isSelected = opt.mode == selected
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .groupRowClip(first = idx == 0, last = idx == options.lastIndex)
                            .clickable {
                                onSelect(opt.mode)
                                dismiss()
                            },
                        color = if (isSelected) cs.primaryContainer.copy(alpha = 0.65f) else cs.surfaceContainerLow,
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            ShapeBadge(
                                icon = opt.icon,
                                shape = ExpressiveShapes.forKey(opt.title),
                                size = 38.dp,
                                container = if (isSelected) cs.primary else cs.secondaryContainer,
                                content = if (isSelected) cs.onPrimary else cs.onSecondaryContainer,
                            )
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(opt.title, style = MaterialTheme.typography.titleMedium)
                                Text(
                                    opt.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                )
                                Text(
                                    opt.highlights,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = cs.primary,
                                )
                            }
                            RadioButton(selected = isSelected, onClick = null)
                        }
                    }
                }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = dismiss) {
                    Text("Cancel")
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text.uppercase(),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 6.dp, bottom = 6.dp, top = 4.dp),
    )
}

@Composable
private fun SettingsVersionFooter() {
    val uriHandler = LocalUriHandler.current
    val linkStyle = TextLinkStyles(
        style = SpanStyle(
            color = MaterialTheme.colorScheme.primary,
            textDecoration = TextDecoration.Underline,
        )
    )
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 24.dp, bottom = 8.dp),
    ) {
        val versionLine = stringResource(R.string.footer_version, "\u0000", BuildConfig.VERSION_NAME)
        val versionParts = versionLine.split("\u0000", limit = 2)
        Text(
            text = buildAnnotatedString {
                append(versionParts[0])
                withLink(LinkAnnotation.Url("https://github.com/draumaz/kuda", linkStyle)) {
                    append(stringResource(R.string.app_name))
                }
                append(versionParts.getOrElse(1) { "" })
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        val byLine = stringResource(R.string.footer_by, "\u0000")
        val byParts = byLine.split("\u0000", limit = 2)
        Text(
            text = buildAnnotatedString {
                append(byParts[0])
                withLink(LinkAnnotation.Url("https://github.com/draumaz", linkStyle)) {
                    append("draumaz")
                }
                append(byParts.getOrElse(1) { "" })
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(12.dp))
        FilledTonalButton(onClick = { uriHandler.openUri("https://ko-fi.com/draumaz") }) {
            Icon(Icons.Rounded.Favorite, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text(stringResource(R.string.support_kofi))
        }
    }
}
