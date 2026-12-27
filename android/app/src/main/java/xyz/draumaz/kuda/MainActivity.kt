package xyz.draumaz.kuda

import android.os.Bundle
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Timeline
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import xyz.draumaz.kuda.data.KudaSettings
import xyz.draumaz.kuda.data.ThemeMode
import xyz.draumaz.kuda.ui.components.ExpressiveNavigationBar
import xyz.draumaz.kuda.ui.components.NavTab
import xyz.draumaz.kuda.ui.components.backEnter
import xyz.draumaz.kuda.ui.components.backExit
import xyz.draumaz.kuda.ui.components.kudaTabEnter
import xyz.draumaz.kuda.ui.components.kudaTabExit
import xyz.draumaz.kuda.ui.components.revealThroughLogo
import xyz.draumaz.kuda.ui.explore.ExploreScreen
import xyz.draumaz.kuda.ui.onboarding.OnboardingScreen
import xyz.draumaz.kuda.ui.places.PlacesScreen
import xyz.draumaz.kuda.ui.settings.SettingsScreen
import xyz.draumaz.kuda.ui.theme.KudaTheme
import xyz.draumaz.kuda.ui.timeline.TimelineScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        val app = application as KudaApp
        var contentReady = false
        splash.setKeepOnScreenCondition { !contentReady }
        if (savedInstanceState == null) {
            splash.setOnExitAnimationListener { it.remove() }
            (window.decorView as ViewGroup).revealThroughLogo()
        }

        setContent {
            val settingsOrNull by app.settingsStore.settingsFlow.collectAsStateWithLifecycle(initialValue = null)
            val settings = settingsOrNull
            val sysDark = isSystemInDarkTheme()
            val dark = when (settings?.themeMode ?: ThemeMode.SYSTEM) {
                ThemeMode.SYSTEM -> sysDark
                ThemeMode.DARK -> true
                ThemeMode.LIGHT -> false
            }

            KudaTheme(darkTheme = dark, dynamicColor = settings?.dynamicColor ?: true) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    if (settings != null) {
                        SideEffect { contentReady = true }
                        if (!settings.onboardingDone) {
                            OnboardingScreen(app = app, trackingEnabled = settings.trackingEnabled, onComplete = { })
                        } else {
                            KudaMainShell(app = app, settings = settings, darkTheme = dark)
                        }
                    }
                }
            }
        }
    }
}

@androidx.compose.runtime.Composable
private fun KudaMainShell(
    app: KudaApp,
    settings: KudaSettings,
    darkTheme: Boolean,
) {
    val navController = rememberNavController()
    val backStack by navController.currentBackStackEntryAsState()
    val currentRoute = backStack?.destination?.route ?: "timeline"

    val tabs = listOf(
        NavTab("timeline", "Timeline", Icons.Rounded.Timeline),
        NavTab("explore", "Explore", Icons.Rounded.Explore),
        NavTab("places", "Places", Icons.Rounded.Place),
        NavTab("settings", "Settings", Icons.Rounded.Settings),
    )

    Box(Modifier.fillMaxSize()) {
        NavHost(
            navController = navController,
            startDestination = "timeline",
            enterTransition = kudaTabEnter,
            exitTransition = kudaTabExit,
            popEnterTransition = { backEnter() },
            popExitTransition = { backExit() },
            predictivePopEnterTransition = { backEnter() },
            predictivePopExitTransition = { edge -> backExit(edge) },
        ) {
            composable("timeline") { TimelineScreen(app, settings, darkTheme) }
            composable("explore") { ExploreScreen(settings, darkTheme) }
            composable("places") { PlacesScreen(settings) }
            composable("settings") { SettingsScreen(app, settings) }
        }

        ExpressiveNavigationBar(
            tabs = tabs,
            selectedRoute = currentRoute,
            onSelect = { route ->
                if (route != currentRoute) {
                    navController.navigate(route) {
                        popUpTo("timeline") { saveState = true }
                        launchSingleTop = true
                        restoreState = true
                    }
                }
            },
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}
