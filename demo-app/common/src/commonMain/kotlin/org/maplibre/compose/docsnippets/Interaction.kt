@file:Suppress("unused")

package org.maplibre.compose.docsnippets

import androidx.compose.runtime.Composable
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.JsonObject
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.interaction.ClickTiming
import org.maplibre.compose.interaction.FeatureHit
import org.maplibre.compose.interaction.GestureAnchor
import org.maplibre.compose.interaction.GestureOptions
import org.maplibre.compose.interaction.MapInteractions
import org.maplibre.compose.layer.CircleLayer
import org.maplibre.compose.layer.FillLayer
import org.maplibre.compose.map.MaplibreMap
import org.maplibre.compose.map.rememberMapState
import org.maplibre.compose.source.GeoJsonData
import org.maplibre.compose.source.rememberGeoJsonSource
import org.maplibre.compose.style.BaseStyle
import org.maplibre.spatialk.geojson.Position

@Composable
fun Interaction() {
  // #region camera-movement
  MaplibreMap(
    gestureOptions =
      GestureOptions {
        rotate { enabled = false }
        pitch { enabled = false }
      },
  )
  // #endregion camera-movement

  // #region gesture-behavior
  MaplibreMap(
    gestureOptions =
      GestureOptions {
        pinch {
          zoomAnchor = GestureAnchor.CameraCenter
          rotateDuringZoom = false
          pitchDegreesPerDp = -0.5
          pitchStartSlop = 8.dp
        }
        doubleTap { enabled = false }
      },
  )
  // #endregion gesture-behavior

  // #region bearing-snapping
  MaplibreMap(
    gestureOptions =
      GestureOptions {
        rotate {
          snapping {
            spacing = 90.0
            tolerance = 7.0
          }
        }
      },
  )
  // #endregion bearing-snapping

  // #region bearing-haptics
  MaplibreMap(
    gestureOptions =
      GestureOptions {
        rotate {
          haptics {
            notch(spacing = 90.0)
            notch(spacing = 15.0, type = HapticFeedbackType.SegmentFrequentTick)
          }
        }
      },
  )
  // #endregion bearing-haptics
}

// #region map-click
@Composable
fun ClickableMap(onLocationSelected: (Position) -> Unit) {
  MaplibreMap(
    interactions =
      MapInteractions {
        onClick { event ->
          event.position?.let(onLocationSelected)
          ClickResult.Consume
        }
      },
  )
}

// #endregion map-click

// #region gesture-start
@Composable
fun TrackingMap(onUserMoved: () -> Unit) {
  MaplibreMap(interactions = MapInteractions { onGestureStart(onUserMoved) })
}

// #endregion gesture-start

// #region layer-click
@Composable
fun SelectableEarthquakes(onEarthquakeSelected: (JsonObject?) -> Unit) {
  val state = rememberMapState {
    val earthquakes =
      rememberGeoJsonSource(
        GeoJsonData.Uri("https://maplibre.org/maplibre-gl-js/docs/assets/earthquakes.geojson"),
      )
    CircleLayer(id = "earthquakes", source = earthquakes) {
      interactions {
        hitPadding = 12.dp
        onClick { event ->
          onEarthquakeSelected(event.hits.first().feature.properties)
          ClickResult.Consume
        }
      }
    }
  }
  MaplibreMap(
    state = state,
    interactions =
      MapInteractions {
        onUnhandledClick {
          onEarthquakeSelected(null)
          ClickResult.Pass
        }
      },
  )
}

// #endregion layer-click

// #region deferred-click
@Composable
fun SelectableDistricts(districts: GeoJsonData, onDistrictSelected: (JsonObject?) -> Unit) {
  val state = rememberMapState {
    val source = rememberGeoJsonSource(districts)
    FillLayer(id = "districts", source = source) {
      interactions {
        onClick(ClickTiming.Deferred) { event ->
          onDistrictSelected(event.hits.first().feature.properties)
          ClickResult.Consume
        }
      }
    }
  }
  MaplibreMap(state = state)
}

// #endregion deferred-click

// #region feature-rows
@Composable
fun SelectableStreets(onStreetSelected: (FeatureHit) -> Unit) {
  val state =
    rememberMapState(baseStyle = BaseStyle.Uri("https://tiles.openfreemap.org/styles/liberty"))
  MaplibreMap(
    state = state,
    interactions =
      MapInteractions {
        features {
          // The same layers with growing padding: a closer street wins over a higher layer.
          for (padding in listOf(0.dp, 8.dp, 16.dp)) {
            layers(
              "road_motorway",
              "road_trunk_primary",
              "road_secondary_tertiary",
              "road_minor",
            ) {
              hitPadding = padding
              onClick { event ->
                onStreetSelected(event.hits.first())
                ClickResult.Consume
              }
            }
          }
        }
      },
  )
}
// #endregion feature-rows
