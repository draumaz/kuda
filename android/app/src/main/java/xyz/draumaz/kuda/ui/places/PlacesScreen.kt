@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package xyz.draumaz.kuda.ui.places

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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import xyz.draumaz.kuda.data.KudaApiClient
import xyz.draumaz.kuda.data.KudaSettings
import xyz.draumaz.kuda.data.Place
import xyz.draumaz.kuda.ui.components.ExpressiveShapes
import xyz.draumaz.kuda.ui.components.FormatUtils
import xyz.draumaz.kuda.ui.components.ShapeBadge
import xyz.draumaz.kuda.ui.components.groupRowClip
import xyz.draumaz.kuda.ui.theme.ModeColors

@Composable
fun PlacesScreen(settings: KudaSettings) {
    var query by remember { mutableStateOf("") }
    var places by remember { mutableStateOf<List<Place>>(emptyList()) }

    LaunchedEffect(query, settings.serverUrl, settings.authToken) {
        if (settings.serverUrl.isBlank() || settings.authToken.isBlank()) return@LaunchedEffect
        val api = KudaApiClient(settings.serverUrl, settings.authToken)
        api.listPlaces(query).onSuccess { places = it }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .imePadding()
            .padding(horizontal = 16.dp),
    ) {
        Spacer(Modifier.height(14.dp))
        Text("Places", style = MaterialTheme.typography.headlineLarge)
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = { Text("Search visited or saved places…") },
            singleLine = true,
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(14.dp))

        if (places.isEmpty()) {
            Text(
                "No places yet. Visit places or save Home/Work from a timeline visit.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            LazyColumn(
                contentPadding = PaddingValues(bottom = 112.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                itemsIndexed(places, key = { _, p -> p.id }) { idx, p ->
                    val cs = MaterialTheme.colorScheme
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .groupRowClip(first = idx == 0, last = idx == places.lastIndex),
                        color = cs.surfaceContainerLow,
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            ShapeBadge(
                                icon = ModeColors.categoryIcon(p.customLabel.ifBlank { p.category }),
                                shape = ExpressiveShapes.forKey(p.name),
                                container = if (p.isCustom) cs.primary else cs.secondaryContainer,
                                content = if (p.isCustom) cs.onPrimary else cs.onSecondaryContainer,
                            )
                            Column(Modifier.weight(1f)) {
                                Text(p.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val sub = buildString {
                                    append(p.address.ifBlank { p.category })
                                    append(" · ")
                                    append("${p.visitCount} visits")
                                    if (p.totalDwellMs > 0) {
                                        append(" · ")
                                        append(FormatUtils.formatDuration(p.totalDwellMs))
                                    }
                                }
                                Text(
                                    sub,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
