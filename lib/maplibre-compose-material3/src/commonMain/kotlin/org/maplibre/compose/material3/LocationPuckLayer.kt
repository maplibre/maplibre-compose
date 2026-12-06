package org.maplibre.compose.material3

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.maplibre.compose.MaplibreComposable
import org.maplibre.compose.interaction.ClickEvent
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.layer.BasicLocationPuckLayer
import org.maplibre.compose.layer.LocationPuckLayerBuilder
import org.maplibre.compose.layer.LocationPuckStyle
import org.maplibre.compose.location.LocationState
import org.maplibre.compose.location.rememberDefaultHeadingProvider
import org.maplibre.compose.location.rememberLocationState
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
 * [BasicLocationPuckLayer] with [LocationPuckDefaults.style]. Parameters and behavior match the
 * core overload.
 */
@Composable
@MaplibreComposable
public fun LocationPuckLayer(
  id: String,
  locationState: LocationState =
    rememberLocationState(headingProvider = rememberDefaultHeadingProvider()),
  onClick: (ClickEvent.() -> ClickResult)? = null,
  onLongClick: (ClickEvent.() -> ClickResult)? = null,
  onDoubleClick: (ClickEvent.() -> ClickResult)? = null,
  hitPadding: Dp = 0.dp,
  block: LocationPuckLayerBuilder.() -> Unit = {},
) {
  val defaultStyle = LocationPuckDefaults.style()
  BasicLocationPuckLayer(
    id = id,
    locationState = locationState,
    onClick = onClick,
    onLongClick = onLongClick,
    onDoubleClick = onDoubleClick,
    hitPadding = hitPadding,
  ) {
    style = defaultStyle
    block()
  }
}

/**
 * [BasicLocationPuckLayer] with [LocationPuckDefaults.style]. Parameters and behavior match the
 * core overload.
 */
@Composable
@MaplibreComposable
public fun LocationPuckLayer(
  id: String,
  location: Position?,
  bearing: Bearing? = null,
  accuracyRadius: Length? = null,
  bearingAccuracy: Rotation? = null,
  onClick: (ClickEvent.() -> ClickResult)? = null,
  onLongClick: (ClickEvent.() -> ClickResult)? = null,
  onDoubleClick: (ClickEvent.() -> ClickResult)? = null,
  hitPadding: Dp = 0.dp,
  block: LocationPuckLayerBuilder.() -> Unit = {},
) {
  val defaultStyle = LocationPuckDefaults.style()
  BasicLocationPuckLayer(
    id = id,
    location = location,
    bearing = bearing,
    accuracyRadius = accuracyRadius,
    bearingAccuracy = bearingAccuracy,
    onClick = onClick,
    onLongClick = onLongClick,
    onDoubleClick = onDoubleClick,
    hitPadding = hitPadding,
  ) {
    style = defaultStyle
    block()
  }
}
