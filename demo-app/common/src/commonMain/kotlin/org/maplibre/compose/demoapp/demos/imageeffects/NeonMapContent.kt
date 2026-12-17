package org.maplibre.compose.demoapp.demos.imageeffects

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import org.maplibre.compose.MaplibreComposable
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.dsl.all
import org.maplibre.compose.expression.dsl.asString
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.expression.dsl.contains
import org.maplibre.compose.expression.dsl.eq
import org.maplibre.compose.expression.dsl.exponential
import org.maplibre.compose.expression.dsl.feature
import org.maplibre.compose.expression.dsl.interpolate
import org.maplibre.compose.expression.dsl.linear
import org.maplibre.compose.expression.dsl.textOffset
import org.maplibre.compose.expression.dsl.zoom
import org.maplibre.compose.expression.value.DpValue
import org.maplibre.compose.expression.value.LineCap
import org.maplibre.compose.expression.value.LineJoin
import org.maplibre.compose.expression.value.SymbolAnchor
import org.maplibre.compose.expression.value.TextTransform
import org.maplibre.compose.layer.BackgroundLayer
import org.maplibre.compose.layer.CircleLayer
import org.maplibre.compose.layer.FillLayer
import org.maplibre.compose.layer.Layer
import org.maplibre.compose.layer.LineLayer
import org.maplibre.compose.layer.SymbolLayer
import org.maplibre.compose.source.GeoJsonData
import org.maplibre.compose.source.VectorTileSource
import org.maplibre.compose.source.rememberGeoJsonSource
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.Point
import org.maplibre.spatialk.geojson.Position

internal val ShinjukuStation = Position(longitude = 139.7005, latitude = 35.6905)

/** The offscreen targets that [NeonMapContent] draws into. */
internal val NeonTargets =
  listOf(
    // Half resolution: the glow blurs it anyway, and the white-hot cores restore sharpness.
    OffscreenTarget("lights", maxScale = 0.5),
    OffscreenTarget("water"),
    OffscreenTarget("water-in"),
    OffscreenTarget("coast"),
    OffscreenTarget("blocks"),
    OffscreenTarget("outlines"),
  )

/**
 * Night-time Shinjuku: roads and railways drawn into a half-resolution `lights` target and blurred
 * twice beneath white-hot cores, a cyan coastline traced by dilating minus eroding the water,
 * Laplacian building outlines, scanlines, a vignette, and neon-haloed labels.
 *
 * [spread] scales every glow; [atmosphere] adds the building outlines, scanlines, and vignette.
 */
@Composable
@MaplibreComposable
internal fun NeonMapContent(tiles: VectorTileSource, spread: Float, atmosphere: Boolean) {
  val wideLow = (spread * 0.55f).coerceAtLeast(2f)
  val wideHigh = (spread * 1.25f).coerceAtLeast(4f)
  val tightLow = (spread * 0.14f).coerceAtLeast(1f)
  val tightHigh = (spread * 0.28f).coerceAtLeast(1.5f)
  val coastLow = (spread * 0.36f).coerceAtLeast(2f)
  val coastHigh = (spread * 0.82f).coerceAtLeast(4f)

  BackgroundLayer("neon-night") { color = const(Color(0xFF06051A)) }
  FillLayer("neon-parks", tiles, "park") {
    color = const(Color(0xFF08201E))
    opacity = const(0.9f)
  }
  FillLayer("neon-water-base", tiles, "water") { color = const(Color(0xFF030C1E)) }

  // Coastline: the water mask grown by a pixel or two, minus the same mask shrunk.
  Layer("neon-draw-water", "fill", tiles) {
    sourceLayer("water")
    drawInto("water")
    paint("fill-color", const(Color.White))
    paint("fill-antialias", const(false))
  }
  ImageEffectLayer("neon-water-shrunk", sourceTarget = "water", destinationTarget = "water-in") {
    erode(zoomCurve(10 to 1, 16 to 2))
  }
  ImageEffectLayer("neon-coastline", sourceTarget = "water", destinationTarget = "coast") {
    dilate(zoomCurve(10 to 1, 16 to 2))
    combine("water-in", "subtract")
  }
  ImageEffectLayer("neon-coast-bloom", sourceTarget = "coast") {
    blur(zoomCurve(10 to coastLow, 16 to coastHigh))
    color(Color(0xFF00C8FF))
    opacity(0.9)
  }
  ImageEffectLayer("neon-coast-rim", sourceTarget = "coast") {
    color(Color(0xFF9FF8FF))
    opacity(0.95)
  }

  FillLayer("neon-buildings", tiles, "building") {
    minZoom = 13f
    color = const(Color(0xFF0F0C2C))
    opacity = interpolate(linear(), zoom(), 13 to const(0f), 14 to const(1f))
  }

  if (atmosphere) {
    // Building outlines: an edge-detecting convolution of the building mask.
    Layer("neon-draw-blocks", "fill", tiles) {
      sourceLayer("building")
      drawInto("blocks")
      minZoom(13.5)
      paint("fill-color", const(Color.White))
      paint("fill-antialias", const(false))
    }
    ImageEffectLayer(
      "neon-block-edges",
      sourceTarget = "blocks",
      destinationTarget = "outlines",
      minZoom = 13.5,
    ) {
      convolve(listOf(-1, -1, -1, -1, 8, -1, -1, -1, -1))
      luminance()
      ramp(
        0.08 to Color.Transparent,
        0.32 to Color(196, 140, 255).copy(alpha = 0.78f),
        0.85 to Color(235, 212, 255),
      )
    }
    ImageEffectLayer("neon-block-glow", sourceTarget = "outlines", minZoom = 13.5) {
      blur(2.6)
      opacity(zoomCurve(13.5 to 0, 14.5 to 0.48, 17 to 0.72))
    }
    ImageEffectLayer("neon-block-lines", sourceTarget = "outlines", minZoom = 13.5) {
      opacity(zoomCurve(13.5 to 0, 14.5 to 0.34, 17 to 0.55))
    }
  }

  // Colored streets and railways, drawn into `lights` rather than onto the map.
  NeonLight(
    tiles,
    "neon-paint-minor",
    MinorRoads,
    13f,
    Color(0xFF3B3BD6),
    roadWidth(12, 0.45, 1, 6),
  )
  NeonLight(tiles, "neon-paint-mid", MidRoads, 10f, Color(0xFFA35CFF), roadWidth(10, 0.55, 1.8, 10))
  NeonLight(
    tiles,
    "neon-paint-primary",
    PrimaryRoads,
    8f,
    Color(0xFFFF7A2E),
    roadWidth(8, 0.65, 2.5, 14),
  )
  NeonLight(
    tiles,
    "neon-paint-motorway",
    Motorways,
    6f,
    Color(0xFFFF2FA8),
    roadWidth(6, 0.7, 3.4, 18),
  )
  NeonLight(
    tiles,
    "neon-paint-rail",
    Railways,
    10f,
    Color(0xFFFFD23F),
    roadWidth(10, 0.55, 1.8, 6.5),
  )

  // The lights three times: a wide bloom, a tight halo, and the sharp colors.
  ImageEffectLayer("neon-glow-wide", sourceTarget = "lights") {
    blur(zoomCurve(10 to wideLow, 16 to wideHigh))
    opacity(0.9)
  }
  ImageEffectLayer("neon-glow-tight", sourceTarget = "lights") {
    blur(zoomCurve(10 to tightLow, 16 to tightHigh))
  }
  ImageEffectLayer("neon-lights-sharp", sourceTarget = "lights") {}

  // White-hot cores, drawn straight onto the map at full resolution.
  NeonCore(
    tiles,
    "neon-core-primary",
    PrimaryRoads,
    8f,
    Color(0xFFFFE8F6),
    0.92f,
    roadWidth(8, 0.25, 0.9, 5.6),
  )
  NeonCore(
    tiles,
    "neon-core-motorway",
    Motorways,
    6f,
    Color.White,
    0.95f,
    roadWidth(6, 0.28, 1.25, 7.2),
  )
  NeonCore(
    tiles,
    "neon-core-rail",
    Railways,
    10f,
    Color(0xFFFFF8D6),
    0.85f,
    roadWidth(10, 0.2, 0.65, 2.8),
  )

  val latinName = feature["name:latin"].asString(feature["name"])
  SymbolLayer("neon-place-names", tiles, "place") {
    filter = const(listOf("city", "town", "suburb")).contains(feature["class"].asString())
    textField = latinName
    textFont = const(listOf("Noto Sans Bold"))
    textSize = interpolate(linear(), zoom(), 10 to const(12.sp), 16 to const(18.sp))
    textLetterSpacing = const(0.2f.em)
    textTransform = const(TextTransform.Uppercase)
    textMaxWidth = const(8f.em)
    textPadding = const(12.dp)
    textColor = const(Color(0xFFFFD6F0))
    textHaloColor = const(Color(255, 47, 168).copy(alpha = 0.58f))
    textHaloWidth = const(2.dp)
    textHaloBlur = const(2.dp)
  }
  SymbolLayer("neon-stations", tiles, "poi") {
    minZoom = 13f
    filter = all(feature["class"].asString() eq const("railway"), feature.has("name"))
    textField = latinName
    textFont = const(listOf("Noto Sans Regular"))
    textSize = const(11.sp)
    textLetterSpacing = const(0.1f.em)
    textColor = const(Color(0xFFFFF4C2))
    textHaloColor = const(Color(255, 210, 63).copy(alpha = 0.52f))
    textHaloWidth = const(1.6.dp)
    textHaloBlur = const(1.5.dp)
  }

  if (atmosphere) {
    // Neither needs a source target: each starts from a gradient over the viewport.
    ImageEffectLayer("neon-scanlines") {
      linearGradient(angle = 0)
      bands(count = 240, width = 0.42)
      color(Color.Black)
      opacity(0.12)
    }
    ImageEffectLayer("neon-vignette") {
      radialGradient()
      ramp(
        0.0 to Color.Transparent,
        0.54 to Color.Transparent,
        1.0 to Color(6, 0, 22).copy(alpha = 0.78f),
      )
    }
  }

  // A beacon on Shinjuku Station.
  val marker = rememberGeoJsonSource(GeoJsonData.Features(Feature(Point(ShinjukuStation), null)))
  CircleLayer("neon-marker-glow", marker) {
    radius = const(16.dp)
    color = const(Color(0xFFFF2FA8))
    blur = const(1f)
    opacity = const(0.82f)
  }
  CircleLayer("neon-marker", marker) {
    radius = const(6.5.dp)
    color = const(Color.White)
    strokeColor = const(Color(0xFFFF2FA8))
    strokeWidth = const(2.5.dp)
  }
  SymbolLayer("neon-marker-label", marker) {
    textField = const("Shinjuku Station")
    textFont = const(listOf("Noto Sans Bold"))
    textSize = const(13.sp)
    textAnchor = const(SymbolAnchor.Bottom)
    textOffset = textOffset(0.em, (-0.9).em)
    textAllowOverlap = const(true)
    textColor = const(Color.White)
    textHaloColor = const(Color(255, 47, 168).copy(alpha = 0.85f))
    textHaloWidth = const(1.8.dp)
  }
}

private val MinorRoads = listOf("minor", "service")
private val MidRoads = listOf("secondary", "tertiary")
private val PrimaryRoads = listOf("primary", "trunk")
private val Motorways = listOf("motorway")
private val Railways = listOf("rail", "transit")

/** Widths from [lowZoom] through zoom 14 to zoom 18. */
private fun roadWidth(
  lowZoom: Number,
  low: Number,
  mid: Number,
  high: Number,
): Expression<DpValue> =
  interpolate(
    exponential(1.5f),
    zoom(),
    lowZoom to const(low.toFloat().dp),
    14 to const(mid.toFloat().dp),
    18 to const(high.toFloat().dp),
  )

/** Roads of [classes] in [color], drawn into the `lights` target. */
@Composable
@MaplibreComposable
private fun NeonLight(
  tiles: VectorTileSource,
  id: String,
  classes: List<String>,
  minZoom: Float,
  color: Color,
  width: Expression<DpValue>,
) {
  Layer(id, "line", tiles) {
    sourceLayer("transportation")
    drawInto("lights")
    minZoom(minZoom)
    root("filter", linesOfClass(classes))
    layout("line-cap", const(LineCap.Round))
    layout("line-join", const(LineJoin.Round))
    paint("line-color", const(color))
    paint("line-width", width)
  }
}

/** The bright center line of roads of [classes], drawn onto the map. */
@Composable
@MaplibreComposable
private fun NeonCore(
  tiles: VectorTileSource,
  id: String,
  classes: List<String>,
  minZoom: Float,
  color: Color,
  opacity: Float,
  width: Expression<DpValue>,
) {
  LineLayer(id, tiles, "transportation") {
    this.minZoom = minZoom
    filter = linesOfClass(classes)
    cap = const(LineCap.Round)
    join = const(LineJoin.Round)
    this.color = const(color)
    this.opacity = const(opacity)
    this.width = width
  }
}
