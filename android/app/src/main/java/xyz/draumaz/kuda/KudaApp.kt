package xyz.draumaz.kuda

import android.app.Application
import xyz.draumaz.kuda.data.LocalQueueDb
import xyz.draumaz.kuda.data.SettingsStore
import xyz.draumaz.kuda.tracking.BatterySmartTracker
import xyz.draumaz.kuda.ui.components.ButtonHaptics

class KudaApp : Application() {
    val localDb: LocalQueueDb by lazy { LocalQueueDb(this) }
    val settingsStore: SettingsStore by lazy { SettingsStore(this) }
    val tracker: BatterySmartTracker by lazy { BatterySmartTracker(this, localDb, settingsStore) }

    override fun onCreate() {
        super.onCreate()
        ButtonHaptics.install()
        tracker.startOrReconfigure()
    }
}
