package xyz.draumaz.kuda.ui.theme

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DirectionsBike
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.DirectionsTransit
import androidx.compose.material.icons.rounded.DirectionsWalk
import androidx.compose.material.icons.rounded.Flight
import androidx.compose.material.icons.rounded.FitnessCenter
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LocalCafe
import androidx.compose.material.icons.rounded.LocalGasStation
import androidx.compose.material.icons.rounded.LocalHospital
import androidx.compose.material.icons.rounded.Park
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Restaurant
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.School
import androidx.compose.material.icons.rounded.ShoppingBag
import androidx.compose.material.icons.rounded.Work
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector

object ModeColors {
    val Driving = Color(0xFF4285F4)
    val Walking = Color(0xFF2DD4BF)
    val Cycling = Color(0xFFF59E0B)
    val Transit = Color(0xFFA855F7)
    val Flying = Color(0xFFFB7185)
    val Unknown = Color(0xFF64748B)

    fun hex(mode: String): String = when (mode.lowercase()) {
        "walking" -> "#2DD4BF"
        "cycling" -> "#F59E0B"
        "transit" -> "#A855F7"
        "flying" -> "#FB7185"
        "driving" -> "#4285F4"
        else -> "#64748B"
    }

    @Composable
    fun harmonized(mode: String): Color = when (mode.lowercase()) {
        "walking" -> Walking
        "cycling" -> Cycling
        "transit" -> Transit
        "flying" -> Flying
        "driving" -> Driving
        else -> Unknown
    }.harmonizedWithMonet()

    fun icon(mode: String): ImageVector = when (mode.lowercase()) {
        "walking" -> Icons.Rounded.DirectionsWalk
        "cycling" -> Icons.Rounded.DirectionsBike
        "transit" -> Icons.Rounded.DirectionsTransit
        "flying" -> Icons.Rounded.Flight
        "driving" -> Icons.Rounded.DirectionsCar
        else -> Icons.Rounded.Route
    }

    fun label(mode: String): String = when (mode.lowercase()) {
        "walking" -> "Walking"
        "cycling" -> "Cycling"
        "transit" -> "Transit"
        "flying" -> "Flying"
        "driving" -> "Driving"
        else -> "Moving"
    }

    fun categoryIcon(cat: String): ImageVector {
        val c = cat.lowercase()
        return when {
            c == "home" -> Icons.Rounded.Home
            c == "work" || "office" in c -> Icons.Rounded.Work
            "cafe" in c || "coffee" in c -> Icons.Rounded.LocalCafe
            "restaurant" in c || "fast_food" in c -> Icons.Rounded.Restaurant
            "shop" in c || "supermarket" in c || "grocery" in c -> Icons.Rounded.ShoppingBag
            "gym" in c || "fitness" in c -> Icons.Rounded.FitnessCenter
            "hospital" in c || "pharmacy" in c || "health" in c -> Icons.Rounded.LocalHospital
            "park" in c || "leisure" in c -> Icons.Rounded.Park
            "school" in c || "university" in c -> Icons.Rounded.School
            "fuel" in c -> Icons.Rounded.LocalGasStation
            "airport" in c -> Icons.Rounded.Flight
            else -> Icons.Rounded.Place
        }
    }
}
