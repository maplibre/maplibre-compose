@file:OptIn(org.maplibre.compose.ExperimentalMaplibreComposeApi::class)

package org.maplibre.compose.demoapp.demos.mapeffects

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.maplibre.compose.MaplibreComposable
import org.maplibre.compose.demoapp.plugin.MapEffectsKind
import org.maplibre.compose.demoapp.plugin.MapEffectsLayer
import org.maplibre.compose.expression.dsl.asNumber
import org.maplibre.compose.expression.dsl.asString
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.expression.dsl.eq
import org.maplibre.compose.expression.dsl.exponential
import org.maplibre.compose.expression.dsl.feature
import org.maplibre.compose.expression.dsl.interpolate
import org.maplibre.compose.expression.dsl.linear
import org.maplibre.compose.expression.dsl.not
import org.maplibre.compose.expression.dsl.zoom
import org.maplibre.compose.expression.value.SymbolPlacement
import org.maplibre.compose.extraplugins.BackdropLayer
import org.maplibre.compose.extraplugins.StarfieldLayer
import org.maplibre.compose.layer.BackgroundLayer
import org.maplibre.compose.layer.FillExtrusionLayer
import org.maplibre.compose.layer.FillLayer
import org.maplibre.compose.layer.LineLayer
import org.maplibre.compose.layer.RasterLayer
import org.maplibre.compose.layer.SymbolLayer
import org.maplibre.compose.source.GeoJsonData
import org.maplibre.compose.source.rememberGeoJsonSource
import org.maplibre.compose.source.rememberRasterTileSource
import org.maplibre.compose.source.rememberVectorTileSource
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.LineString

@Composable
internal fun EffectsBasemap(
  streetStyle: StreetStyle,
  iridescence: Boolean,
  signal: Boolean,
  seconds: () -> Float,
  traffic: @Composable @MaplibreComposable () -> Unit,
) {
  val night = streetStyle == StreetStyle.Night
  val imagery = streetStyle == StreetStyle.Satellite
  val tiles = rememberVectorTileSource("https://tiles.openfreemap.org/planet")
  val satellite =
    rememberRasterTileSource(
      tiles = listOf("https://tiles.versatiles.org/tiles/satellite-raster/{z}/{x}/{y}"),
    ) {
      maxZoom = 19
      attributionHtml = "<a href=\"https://versatiles.org/sources/\">VersaTiles sources</a>"
    }

  StarfieldLayer("effects-stars") {
    maxZoom = 6f
    density = const(6500f)
    size = const(1.6.dp)
    sizeVariation = const(0.6f)
    brightnessVariation = const(0.8f)
    twinkle = const(0.8f)
    twinkleSpeed = const(0.35f)
    time = const(seconds())
  }
  BackdropLayer("effects-space") {
    maxZoom = 6f
    color = const(Color(0xFF060310))
  }
  BackgroundLayer("effects-ground") {
    color =
      interpolate(
        linear(),
        zoom(),
        5 to const(Color(0xFFFFF8FF)),
        9 to const(if (night) Color(0xFF75769E) else Color(0xFFF5EEF7)),
      )
  }
  MapEffectsLayer("effects-opal") {
    maxZoom = 4f
    visible = iridescence
    kind = const(MapEffectsKind.Opal)
    time = const(seconds())
  }
  FillLayer("effects-oceans", tiles, "water") {
    maxZoom = 6f
    // Let a hint of the moving spectrum show through the deep water.
    color = const(Color(0xF9020311))
  }
  LineLayer("effects-borders", tiles, "boundary") {
    maxZoom = 5f
    filter = feature["admin_level"] eq const(2)
    color = const(Color(0x559EEDFF))
    width = const(0.5.dp)
  }
  RasterLayer("effects-satellite", satellite) {
    minZoom = 3f
    maxZoom = if (imagery) 24f else 10f
    opacity =
      if (imagery) interpolate(linear(), zoom(), 3 to const(0f), 4 to const(1f))
      else
        interpolate(
          linear(),
          zoom(),
          3 to const(0f),
          4 to const(1f),
          9 to const(1f),
          10 to const(0f),
        )
    saturation = const(-0.28f)
  }
  if (!imagery) {
    FillLayer("effects-green", tiles, "park") {
      minZoom = 10f
      color = const(if (night) Color(0xFF537C84) else Color(0xFFC2E7A0))
    }
    FillLayer("effects-water", tiles, "water") {
      minZoom = 10f
      color = const(if (night) Color(0xFF474E8F) else Color(0xFF98DBFF))
    }
    LineLayer("effects-streets", tiles, "transportation") {
      minZoom = 10f
      color = const(if (night) Color(0xFF888BB2) else Color(0xFFFFFDF5))
      width = interpolate(exponential(2f), zoom(), 11 to const(0.65.dp), 18 to const(65.dp))
    }
  }
  traffic()
  if (!imagery) {
    FillExtrusionLayer("effects-buildings", tiles, "building") {
      minZoom = 13f
      filter = !feature.has("hide_3d")
      height = feature["render_height"].asNumber(const(12f))
      base = feature["render_min_height"].asNumber(const(0f))
      color = const(if (night) Color(0xFF7A81B1) else Color(0xFFE8DFED))
      roofColor = const(if (night) Color(0xFFACB3DE) else Color(0xFFFFFAEB))
      ambientOcclusionGroundIntensity = const(0.45f)
      ambientOcclusionGroundRadius = const(4f)
      ambientOcclusionWallIntensity = const(0.35f)
      ambientOcclusionWallRadius = const(5f)
    }
  }
  SymbolLayer("effects-addresses", tiles, "transportation_name") {
    minZoom = 14f
    placement = const(SymbolPlacement.Line)
    textField = feature["name"].asString()
    textFont = const(listOf("Noto Sans Bold"))
    textSize = const(11.sp)
    textColor = const(if (night || imagery) Color.White else Color(0xFF554256))
    textHaloColor = const(if (night || imagery) Color(0xCC30274B) else Color.White)
    textHaloWidth = const(1.2.dp)
  }
  if (signal) {
    val connection =
      rememberGeoJsonSource(
        remember {
          GeoJsonData.Features(
            FeatureCollection(listOf(Feature(LineString(listOf(Paris, Montreal)), null))),
          )
        },
      )
    LineLayer("effects-connection", connection) {
      maxZoom = 6f
      color = const(Color(0xFF01FFFA))
      width = const(2.dp)
    }
    MapEffectsLayer("effects-signal") {
      maxZoom = 6f
      kind = const(MapEffectsKind.Signal)
      origin = Paris
      target = Montreal
      time = const(seconds())
    }
  }
}
