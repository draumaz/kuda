@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package xyz.draumaz.kuda.ui.explore

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.unit.dp
import xyz.draumaz.kuda.data.HeatmapData
import xyz.draumaz.kuda.data.KudaApiClient
import xyz.draumaz.kuda.data.KudaSettings
import xyz.draumaz.kuda.ui.components.ExploreMapView
import xyz.draumaz.kuda.ui.components.GlassDefaults
import xyz.draumaz.kuda.ui.components.GlassSupported
import xyz.draumaz.kuda.ui.components.glass
import xyz.draumaz.kuda.ui.components.glassOr
import java.time.LocalDate

@Composable
fun ExploreScreen(
    settings: KudaSettings,
    darkTheme: Boolean,
) {
    var fogMode by remember { mutableStateOf(false) }
    var range by remember { mutableStateOf("all") }
    var data by remember { mutableStateOf(HeatmapData()) }

    LaunchedEffect(range, settings.serverUrl, settings.authToken) {
        if (settings.serverUrl.isBlank() || settings.authToken.isBlank()) return@LaunchedEffect
        val from = when (range) {
            "7d" -> LocalDate.now().minusDays(7).toString()
            "30d" -> LocalDate.now().minusDays(30).toString()
            "1y" -> LocalDate.now().minusYears(1).toString()
            else -> null
        }
        val api = KudaApiClient(settings.serverUrl, settings.authToken)
        api.getHeatmap(from = from, zoom = 11.0).onSuccess { data = it }
    }

    Box(Modifier.fillMaxSize()) {
        ExploreMapView(
            cells = data.cells,
            fogMode = fogMode,
            darkTheme = darkTheme,
            recentBounds = data.recentBounds,
            modifier = Modifier.fillMaxSize(),
        )

        val pillShape = RoundedCornerShape(28.dp)
        val tintColor = MaterialTheme.colorScheme.surfaceContainerHigh
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Surface(
                modifier = if (GlassSupported) Modifier.glass(pillShape, tintColor.copy(alpha = GlassDefaults.CardTint)) else Modifier,
                shape = pillShape,
                color = glassOr(tintColor.copy(alpha = 0.92f)),
                shadowElevation = if (GlassSupported) 0.dp else 8.dp,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    FilterChip(selected = !fogMode, onClick = { fogMode = false }, label = { Text("Heatmap") })
                    FilterChip(selected = fogMode, onClick = { fogMode = true }, label = { Text("Fog of War") })
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("all" to "All", "1y" to "1Y", "30d" to "30D", "7d" to "7D").forEach { (id, lbl) ->
                    FilterChip(selected = range == id, onClick = { range = id }, label = { Text(lbl) })
                }
            }
        }

        val areaKm2 = String.format(LocalLocale.current.platformLocale, "%.1f km²", data.exploredCells * 0.012)
        Surface(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 108.dp)
                .then(if (GlassSupported) Modifier.glass(pillShape, tintColor.copy(alpha = GlassDefaults.CardTint)) else Modifier),
            shape = pillShape,
            color = glassOr(tintColor.copy(alpha = 0.92f)),
        ) {
            Text(
                "${data.exploredCells} cells (~$areaKm2) · ${data.totalPoints} pts",
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            )
        }
    }
}
