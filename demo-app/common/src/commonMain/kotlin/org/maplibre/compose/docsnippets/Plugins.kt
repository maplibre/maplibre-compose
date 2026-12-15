@file:Suppress("unused")

package org.maplibre.compose.docsnippets

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import org.maplibre.compose.MaplibreComposable
import org.maplibre.compose.demoapp.plugin.DemoMapPlugin
import org.maplibre.compose.demoapp.plugin.NgonLayer
import org.maplibre.compose.demoapp.plugin.NgonPitchAlignment
import org.maplibre.compose.expression.dsl.asNumber
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.expression.dsl.feature
import org.maplibre.compose.map.DefaultMapRuntime
import org.maplibre.compose.source.GeoJsonData
import org.maplibre.compose.source.rememberGeoJsonSource

fun LoadMapPlugin() {
  // #region load
  DefaultMapRuntime.configure { plugins += DemoMapPlugin }
  // #endregion load
}

@Composable
@MaplibreComposable
fun PluginLayer() {
  // #region layer
  val stops = rememberGeoJsonSource(GeoJsonData.Uri("https://example.com/stops.geojson"))
  NgonLayer(id = "stops", source = stops) {
    corners = feature["sides"].asNumber()
    radius = const(8.dp)
    color = const(Color(0xFF2A9D8F))
    pitchAlignment = const(NgonPitchAlignment.Map)
  }
  // #endregion layer
}
