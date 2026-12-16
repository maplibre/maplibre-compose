@file:Suppress("unused")

package org.maplibre.compose.docsnippets

import androidx.compose.runtime.Composable
import org.maplibre.compose.MaplibreComposable
import org.maplibre.compose.demoapp.plugin.DemoMapPlugin
import org.maplibre.compose.demoapp.plugin.GltfLayer
import org.maplibre.compose.expression.dsl.asString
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
  val landmarks = rememberGeoJsonSource(GeoJsonData.Uri("https://example.com/landmarks.geojson"))
  GltfLayer(id = "landmarks", source = landmarks) {
    url = feature["model_url"].asString()
    heading = const(180f)
  }
  // #endregion layer
}
