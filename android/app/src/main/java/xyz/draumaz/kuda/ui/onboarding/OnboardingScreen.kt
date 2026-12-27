@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package xyz.draumaz.kuda.ui.onboarding

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DirectionsWalk
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.launch
import xyz.draumaz.kuda.KudaApp
import xyz.draumaz.kuda.data.KudaApiClient
import xyz.draumaz.kuda.tracking.LocationEngineFactory
import xyz.draumaz.kuda.ui.components.ExpressiveShapes
import xyz.draumaz.kuda.ui.components.ShapeBadge

@Composable
fun OnboardingScreen(
    app: KudaApp,
    trackingEnabled: Boolean,
    onComplete: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var refreshTick by remember { mutableIntStateOf(0) }

    LifecycleResumeEffect(Unit) {
        refreshTick++
        onPauseOrDispose { }
    }

    val hasFine = remember(refreshTick) { LocationEngineFactory.hasFineLocation(context) }
    val hasBg = remember(refreshTick) { LocationEngineFactory.hasBackgroundLocation(context) }
    val hasAct = remember(refreshTick) { LocationEngineFactory.hasActivityRecognition(context) }

    val fineLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        refreshTick++
    }
    val bgLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        refreshTick++
    }
    val actLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        refreshTick++
    }

    var serverUrl by remember { mutableStateOf("") }
    var authToken by remember { mutableStateOf("") }
    var testStatus by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    val scrollState = rememberScrollState()
    var urlFocused by remember { mutableStateOf(false) }
    var tokenFocused by remember { mutableStateOf(false) }
    val step4Focused = urlFocused || tokenFocused
    val imeBottom = WindowInsets.ime.getBottom(LocalDensity.current)

    LaunchedEffect(imeBottom, step4Focused) {
        if (step4Focused && imeBottom > 0) {
            scrollState.scrollTo(scrollState.maxValue)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .verticalScroll(scrollState)
            .padding(horizontal = 22.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("Welcome to Kuda", style = MaterialTheme.typography.headlineLarge)
        Text(
            "Self-hosted location timeline with hardware-batched, Google-Maps-grade battery efficiency.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Background Tracking", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Turn off to view and edit trips without recording this device’s location.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Switch(
                checked = trackingEnabled,
                onCheckedChange = { enabled ->
                    scope.launch { app.settingsStore.setTrackingEnabled(enabled) }
                },
            )
        }
        if (trackingEnabled) {
            PermissionCard(
                icon = Icons.Rounded.MyLocation,
                title = "1. Precise Location",
                subtitle = "Required to capture visits and routes.",
                granted = hasFine,
                buttonLabel = "Grant",
                onClick = {
                    val perms = mutableListOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION,
                    )
                    if (Build.VERSION.SDK_INT >= 33) perms.add(Manifest.permission.POST_NOTIFICATIONS)
                    fineLauncher.launch(perms.toTypedArray())
                },
            )

            PermissionCard(
                icon = Icons.Rounded.LocationOn,
                title = "2. Background Location",
                subtitle = "Choose \"Allow all the time\" so Kuda wakes on geofence exits with zero foreground service.",
                granted = hasBg,
                enabled = hasFine,
                buttonLabel = "Allow All",
                onClick = { bgLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION) },
            )

            PermissionCard(
                icon = Icons.Rounded.DirectionsWalk,
                title = "3. Physical Activity",
                subtitle = "Detects driving vs. walking vs. still using the low-power sensor hub.",
                granted = hasAct,
                buttonLabel = "Grant",
                onClick = { actLauncher.launch(Manifest.permission.ACTIVITY_RECOGNITION) },
            )
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(26.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ShapeBadge(Icons.Rounded.Storage, ExpressiveShapes.forKey("server"))
                    Text(if (trackingEnabled) "4. Connect Kuda Server" else "Connect Kuda Server", style = MaterialTheme.typography.titleMedium)
                }
                OutlinedTextField(
                    value = serverUrl,
                    onValueChange = { serverUrl = it },
                    label = { Text("Server URL (e.g. http://192.168.1.10:8089)") },
                    singleLine = true,
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { urlFocused = it.isFocused },
                )
                OutlinedTextField(
                    value = authToken,
                    onValueChange = { authToken = it },
                    label = { Text("Auth Token (KUDA_AUTH_TOKEN)") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { tokenFocused = it.isFocused },
                )
                testStatus?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = {
                        scope.launch {
                            app.settingsStore.setOnboardingDone(true)
                            app.tracker.startOrReconfigure()
                            onComplete()
                        }
                    }) {
                        Text("Skip for now")
                    }
                    FilledTonalButton(
                        enabled = !testing && serverUrl.isNotBlank() && authToken.isNotBlank(),
                        onClick = {
                            scope.launch {
                                testing = true
                                testStatus = "Testing…"
                                val norm = KudaApiClient.normalizeUrl(serverUrl)
                                KudaApiClient(norm, authToken.trim()).ping().fold(
                                    onSuccess = {
                                        app.settingsStore.setServerConfig(norm, authToken.trim())
                                        testStatus = "Connected to Kuda v${it.version} (${it.totalPoints} pts)"
                                    },
                                    onFailure = { e -> testStatus = "Failed: ${e.message}" },
                                )
                                testing = false
                            }
                        },
                    ) {
                        Text("Test")
                    }
                }
            }
        }

        Spacer(Modifier.height(6.dp))
        Button(
            onClick = {
                scope.launch {
                    if (serverUrl.isNotBlank() && authToken.isNotBlank()) {
                        app.settingsStore.setServerConfig(KudaApiClient.normalizeUrl(serverUrl), authToken.trim())
                    }
                    app.settingsStore.setOnboardingDone(true)
                    app.tracker.startOrReconfigure()
                    onComplete()
                }
            },
            modifier = Modifier.fillMaxWidth().height(52.dp),
            shape = RoundedCornerShape(26.dp),
        ) {
            Text("Start Kuda")
        }
    }
}

@Composable
private fun PermissionCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    granted: Boolean,
    enabled: Boolean = true,
    buttonLabel: String,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = cs.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ShapeBadge(icon, ExpressiveShapes.forKey(title))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
            if (granted) {
                Icon(Icons.Rounded.CheckCircle, "Granted", tint = cs.primary, modifier = Modifier.size(28.dp))
            } else {
                FilledTonalButton(onClick = onClick, enabled = enabled) {
                    Text(buttonLabel)
                }
            }
        }
    }
}
