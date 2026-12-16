@file:Suppress("unused")
@file:OptIn(org.maplibre.compose.ExperimentalMaplibreComposeApi::class)

package org.maplibre.compose.docsnippets

import androidx.compose.runtime.Composable
import org.maplibre.compose.MaplibreComposable
import org.maplibre.compose.expression.dsl.asString
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.expression.dsl.feature
import org.maplibre.compose.extraplugins.ExtraPlugins
import org.maplibre.compose.extraplugins.GltfLayer
import org.maplibre.compose.map.DefaultMapRuntime
import org.maplibre.compose.map.MapPlugin
import org.maplibre.compose.source.GeoJsonData
import org.maplibre.compose.source.rememberGeoJsonSource

private val DemoMapPlugin: MapPlugin = ExtraPlugins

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
