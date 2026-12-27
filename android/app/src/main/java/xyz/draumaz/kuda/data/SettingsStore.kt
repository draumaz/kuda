package xyz.draumaz.kuda.data

import android.content.Context
import android.os.Build
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import java.util.UUID

private val Context.settingsStore by preferencesDataStore(name = "kuda_settings")
private val Context.secretsStore by preferencesDataStore(name = "kuda_secrets")

class SettingsStore(private val context: Context) {

    private val keyServerUrl = stringPreferencesKey("server_url")
    private val keyDeviceId = stringPreferencesKey("device_id")
    private val keyDeviceName = stringPreferencesKey("device_name")
    private val keyTrackingEnabled = booleanPreferencesKey("tracking_enabled")
    private val keyWifiOnly = booleanPreferencesKey("wifi_only_sync")
    private val keyPreset = stringPreferencesKey("preset")
    private val keyEngine = stringPreferencesKey("engine_mode")
    private val keyTheme = stringPreferencesKey("theme_mode")
    private val keyDynamic = booleanPreferencesKey("dynamic_color")
    private val keyImperial = booleanPreferencesKey("imperial_units")
    private val keyOnboardingDone = booleanPreferencesKey("onboarding_done")
    private val keyAuthToken = stringPreferencesKey("auth_token")

    val settingsFlow: Flow<KudaSettings> = combine(
        context.settingsStore.data,
        context.secretsStore.data,
    ) { prefs, secrets ->
        KudaSettings(
            serverUrl = prefs[keyServerUrl].orEmpty(),
            authToken = secrets[keyAuthToken].orEmpty(),
            deviceName = prefs[keyDeviceName] ?: Build.MODEL.orEmpty(),
            trackingEnabled = prefs[keyTrackingEnabled] ?: true,
            wifiOnlySync = prefs[keyWifiOnly] ?: false,
            preset = prefs[keyPreset]?.let { runCatching { TrackingPreset.valueOf(it) }.getOrNull() }
                ?: TrackingPreset.BALANCED,
            engineMode = prefs[keyEngine]?.let { runCatching { EngineMode.valueOf(it) }.getOrNull() }
                ?: EngineMode.AUTO_GMS,
            themeMode = prefs[keyTheme]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() }
                ?: ThemeMode.SYSTEM,
            dynamicColor = prefs[keyDynamic] ?: true,
            imperialUnits = prefs[keyImperial] ?: true,
            onboardingDone = prefs[keyOnboardingDone] ?: false,
        )
    }

    suspend fun current(): KudaSettings = settingsFlow.first()

    suspend fun getOrCreateDeviceId(): String {
        val existing = context.settingsStore.data.first()[keyDeviceId]
        if (!existing.isNullOrBlank()) return existing
        val created = "android-" + UUID.randomUUID().toString().take(12)
        context.settingsStore.edit { it[keyDeviceId] = created }
        return created
    }

    suspend fun setServerConfig(url: String, token: String) {
        context.settingsStore.edit { it[keyServerUrl] = url.trim().trimEnd('/') }
        context.secretsStore.edit { it[keyAuthToken] = token.trim() }
    }

    suspend fun setTrackingEnabled(enabled: Boolean) {
        context.settingsStore.edit { it[keyTrackingEnabled] = enabled }
    }

    suspend fun setWifiOnly(enabled: Boolean) {
        context.settingsStore.edit { it[keyWifiOnly] = enabled }
    }

    // Off preserves the last active preset for the Background Tracking switch.
    suspend fun setPreset(preset: TrackingPreset?) {
        context.settingsStore.edit {
            it[keyTrackingEnabled] = preset != null
            if (preset != null) it[keyPreset] = preset.name
        }
    }

    suspend fun setEngineMode(engine: EngineMode) {
        context.settingsStore.edit { it[keyEngine] = engine.name }
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        context.settingsStore.edit { it[keyTheme] = mode.name }
    }

    suspend fun setDynamicColor(enabled: Boolean) {
        context.settingsStore.edit { it[keyDynamic] = enabled }
    }

    suspend fun setImperialUnits(imperial: Boolean) {
        context.settingsStore.edit { it[keyImperial] = imperial }
    }

    suspend fun setOnboardingDone(done: Boolean) {
        context.settingsStore.edit { it[keyOnboardingDone] = done }
    }
}
