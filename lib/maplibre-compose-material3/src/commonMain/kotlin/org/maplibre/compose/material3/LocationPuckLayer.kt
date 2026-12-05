package org.maplibre.compose.material3

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.maplibre.compose.interaction.ClickEvent
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.layers.LocationPuckLayer as CoreLocationPuckLayer
import org.maplibre.compose.layers.LocationPuckStyle
import org.maplibre.compose.location.LocationState
import org.maplibre.compose.location.rememberDefaultHeadingProvider
import org.maplibre.compose.location.rememberLocationState
import org.maplibre.compose.style.TransitionOptions
import org.maplibre.compose.util.MaplibreComposable
import org.maplibre.spatialk.geojson.Position
import org.maplibre.spatialk.units.Bearing
import org.maplibre.spatialk.units.Length
import org.maplibre.spatialk.units.Rotation

/** Location puck styles from the Material 3 theme. */
public object LocationPuckDefaults {
  /**
   * The puck in the theme's primary color with an
   * [androidx.compose.material3.ColorScheme.onPrimary] border and arrow, its accuracy shapes in
   * translucent primary, and a shadow in the theme's scrim color. Other settings come from
   * [LocationPuckStyle.Standard].
   */
  @Composable
  public fun style(): LocationPuckStyle {
    val colors = MaterialTheme.colorScheme
    return LocationPuckStyle(
      color = colors.primary,
      borderColor = colors.onPrimary,
      shadowColor = colors.scrim.copy(alpha = 0.25f),
      bearingArrowColor = colors.onPrimary,
      bearingAccuracyColor = colors.primary.copy(alpha = 0.3f),
      accuracyColor = colors.primary.copy(alpha = 0.15f),
      accuracyBorderColor = colors.primary.copy(alpha = 0.4f),
    )
  }
}

/**
 * [org.maplibre.compose.layers.LocationPuckLayer] with [LocationPuckDefaults.style]. Parameters and
 * behavior match the core overload.
 */
@Composable
@MaplibreComposable
public fun LocationPuckLayer(
  id: String,
  locationState: LocationState =
    rememberLocationState(headingProvider = rememberDefaultHeadingProvider()),
  minZoom: Float = 0f,
  maxZoom: Float = 24f,
  visible: Boolean = true,
  style: LocationPuckStyle = LocationPuckDefaults.style(),
  locationTransition: TransitionOptions = TransitionOptions(),
  bearingTransition: TransitionOptions = locationTransition,
  accuracyRadiusTransition: TransitionOptions = locationTransition,
  bearingAccuracyTransition: TransitionOptions = bearingTransition,
  onClick: (ClickEvent.() -> ClickResult)? = null,
  onLongClick: (ClickEvent.() -> ClickResult)? = null,
  onDoubleClick: (ClickEvent.() -> ClickResult)? = null,
  hitPadding: Dp = 0.dp,
) {
  CoreLocationPuckLayer(
    id = id,
    locationState = locationState,
    minZoom = minZoom,
    maxZoom = maxZoom,
    visible = visible,
    style = style,
    locationTransition = locationTransition,
    bearingTransition = bearingTransition,
    accuracyRadiusTransition = accuracyRadiusTransition,
    bearingAccuracyTransition = bearingAccuracyTransition,
    onClick = onClick,
    onLongClick = onLongClick,
    onDoubleClick = onDoubleClick,
    hitPadding = hitPadding,
  )
}

/**
 * [org.maplibre.compose.layers.LocationPuckLayer] with [LocationPuckDefaults.style]. Parameters and
 * behavior match the core overload.
 */
@Composable
@MaplibreComposable
public fun LocationPuckLayer(
  id: String,
  location: Position?,
  bearing: Bearing? = null,
  accuracyRadius: Length? = null,
  bearingAccuracy: Rotation? = null,
  minZoom: Float = 0f,
  maxZoom: Float = 24f,
  visible: Boolean = true,
  style: LocationPuckStyle = LocationPuckDefaults.style(),
  locationTransition: TransitionOptions = TransitionOptions(),
  bearingTransition: TransitionOptions = locationTransition,
  accuracyRadiusTransition: TransitionOptions = locationTransition,
  bearingAccuracyTransition: TransitionOptions = bearingTransition,
  onClick: (ClickEvent.() -> ClickResult)? = null,
  onLongClick: (ClickEvent.() -> ClickResult)? = null,
  onDoubleClick: (ClickEvent.() -> ClickResult)? = null,
  hitPadding: Dp = 0.dp,
) {
  CoreLocationPuckLayer(
    id = id,
    location = location,
    bearing = bearing,
    accuracyRadius = accuracyRadius,
    bearingAccuracy = bearingAccuracy,
    minZoom = minZoom,
    maxZoom = maxZoom,
    visible = visible,
    style = style,
    locationTransition = locationTransition,
    bearingTransition = bearingTransition,
    accuracyRadiusTransition = accuracyRadiusTransition,
    bearingAccuracyTransition = bearingAccuracyTransition,
    onClick = onClick,
    onLongClick = onLongClick,
    onDoubleClick = onDoubleClick,
    hitPadding = hitPadding,
  )
}
