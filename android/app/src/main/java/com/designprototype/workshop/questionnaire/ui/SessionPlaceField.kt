package com.designprototype.workshop.questionnaire.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.designprototype.workshop.BuildConfig
import com.designprototype.workshop.data.PlaceHit
import com.designprototype.workshop.questionnaire.data.QSessionLocation
import com.designprototype.workshop.questionnaire.data.QuestionnaireCopy
import com.designprototype.workshop.ui.ActionRow
import com.designprototype.workshop.ui.MapPickerDialog
import com.designprototype.workshop.ui.PlaceSearchOverlay
import com.designprototype.workshop.ui.field
import kotlinx.coroutines.launch
import java.util.Locale

data class SessionWhere(val place: String = "", val location: QSessionLocation? = null)

typealias SessionLocationCard = @Composable (value: QSessionLocation?, editing: Boolean, onChange: (QSessionLocation?) -> Unit) -> Unit

val LocalSessionLocationCard = staticCompositionLocalOf<SessionLocationCard?> { null }

internal const val SESSION_PLACE_MAX = 200

internal fun placeFromHit(name: String, context: String): String {
    val seen = mutableSetOf<String>()
    return (listOf(name) + context.split(","))
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.equals("India", ignoreCase = true) && seen.add(it.lowercase(Locale.ROOT)) }
        .take(3)
        .joinToString(", ")
        .take(SESSION_PLACE_MAX)
}

internal fun locationFromHit(hit: PlaceHit): QSessionLocation = QSessionLocation(
    latitude = hit.lat,
    longitude = hit.lon,
    placeName = listOf(hit.name, hit.context).filter { it.isNotBlank() }.joinToString(", ").take(SESSION_PLACE_MAX).ifBlank { null }
)

internal fun pinnedLine(location: QSessionLocation): String = QuestionnaireCopy.t(
    "placePinned",
    "lat" to String.format(Locale.ROOT, "%.5f", location.latitude),
    "lon" to String.format(Locale.ROOT, "%.5f", location.longitude)
)

internal fun pinnedAt(where: SessionWhere, lat: Double, lng: Double): SessionWhere =
    where.copy(location = QSessionLocation(latitude = lat, longitude = lng, placeName = where.place.trim().ifBlank { null }))

@Composable
fun SessionPlaceField(
    value: SessionWhere,
    onChange: ((SessionWhere) -> SessionWhere) -> Unit,
    modifier: Modifier = Modifier,
    label: String = QuestionnaireCopy.s("start.place"),
    trailingIcon: (@Composable () -> Unit)? = null,
    editing: Boolean = false,
    provenance: String? = null
) {
    val card = LocalSessionLocationCard.current
    if (card != null) {
        Column(modifier.fillMaxWidth().testTag("q-place"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = value.place,
                onValueChange = { text -> onChange { where -> where.copy(place = text.take(SESSION_PLACE_MAX)) } },
                label = { Text(label) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("q-place-text"),
                trailingIcon = trailingIcon
            )
            provenance?.let { ProvenanceTag(it) }
            card(value.location, editing) { next -> onChange { where -> where.copy(location = next) } }
        }
        return
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val current by rememberUpdatedState(value)
    var mapOpen by remember { mutableStateOf(false) }
    Column(modifier.fillMaxWidth().testTag("q-place"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = value.place,
            onValueChange = { text -> onChange { where -> where.copy(place = text.take(SESSION_PLACE_MAX)) } },
            label = { Text(label) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("q-place-text"),
            trailingIcon = trailingIcon
        )
        provenance?.let { ProvenanceTag(it) }
        PlaceSearchOverlay(
            apiKey = BuildConfig.MAPTILER_API_KEY,
            getProximity = { current.location?.let { it.longitude to it.latitude } },
            onChoose = { hit -> onChange { SessionWhere(placeFromHit(hit.name, hit.context), locationFromHit(hit)) } },
            label = QuestionnaireCopy.s("place.search"),
            hint = QuestionnaireCopy.s("place.searchHint"),
            elevated = false
        )
        ActionRow(Modifier.fillMaxWidth()) {
            OutlinedButton(onClick = { mapOpen = true }, modifier = Modifier.testTag("q-place-map")) {
                Icon(Icons.Outlined.Map, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(QuestionnaireCopy.s("place.pickOnMap"))
            }
        }
        value.location?.let { location ->
            Row(Modifier.fillMaxWidth().testTag("q-place-pin"), verticalAlignment = Alignment.CenterVertically) {
                Text(pinnedLine(location), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.field.muted, modifier = Modifier.weight(1f))
                TextButton(onClick = { onChange { where -> where.copy(location = null) } }, modifier = Modifier.testTag("q-place-unpin")) {
                    Text(QuestionnaireCopy.s("place.remove"))
                }
            }
        }
    }
    if (mapOpen) {
        MapPickerDialog(
            initialLat = value.location?.latitude,
            initialLng = value.location?.longitude,
            onDismiss = { mapOpen = false }
        ) { lat, lng ->
            mapOpen = false
            onChange { where -> pinnedAt(where, lat, lng) }
            if (current.place.isBlank()) scope.launch {
                placeAt(context, lat, lng)?.let { words -> onChange { where -> if (where.place.isBlank()) where.copy(place = words) else where } }
            }
        }
    }
}
