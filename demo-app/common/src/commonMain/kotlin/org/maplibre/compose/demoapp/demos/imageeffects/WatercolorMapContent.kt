package org.maplibre.compose.demoapp.demos.imageeffects

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import org.maplibre.compose.MaplibreComposable
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.dsl.all
import org.maplibre.compose.expression.dsl.any
import org.maplibre.compose.expression.dsl.asString
import org.maplibre.compose.expression.dsl.branch
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.expression.dsl.contains
import org.maplibre.compose.expression.dsl.convertToNumber
import org.maplibre.compose.expression.dsl.eq
import org.maplibre.compose.expression.dsl.exponential
import org.maplibre.compose.expression.dsl.feature
import org.maplibre.compose.expression.dsl.gte
import org.maplibre.compose.expression.dsl.interpolate
import org.maplibre.compose.expression.dsl.linear
import org.maplibre.compose.expression.dsl.match
import org.maplibre.compose.expression.dsl.neq
import org.maplibre.compose.expression.dsl.pitch
import org.maplibre.compose.expression.dsl.rem
import org.maplibre.compose.expression.dsl.times
import org.maplibre.compose.expression.dsl.zoom
import org.maplibre.compose.expression.value.BooleanValue
import org.maplibre.compose.expression.value.DpValue
import org.maplibre.compose.expression.value.LineCap
import org.maplibre.compose.expression.value.LineJoin
import org.maplibre.compose.expression.value.SymbolPlacement
import org.maplibre.compose.expression.value.TextTransform
import org.maplibre.compose.layer.BackgroundLayer
import org.maplibre.compose.layer.Layer
import org.maplibre.compose.layer.SymbolLayer
import org.maplibre.compose.source.VectorTileSource
import org.maplibre.spatialk.geojson.Position

internal val LondonThames = Position(longitude = -0.1122, latitude = 51.5063)

internal val Paper = Color(0xFFF9F3E3)

/** The offscreen targets that [WatercolorMapContent] draws into. */
internal val WatercolorTargets =
  listOf(
    OffscreenTarget("roads"),
    OffscreenTarget("reserve"),
    OffscreenTarget("water-raw"),
    OffscreenTarget("water", highPrecision = true),
    OffscreenTarget("water-blur", maxScale = 0.5, highPrecision = true),
    OffscreenTarget("green-raw"),
    OffscreenTarget("green"),
    OffscreenTarget("blocks"),
  )

/**
 * London in watercolor: streets left as wandering bare paper, a mottled sienna, ochre, and rose
 * wash over the land with dried sepia edges, off-register building glazes, wet-in-wet park greens,
 * a deep teal Thames with dark pooled banks and tide bands, paper grain, and a horizon that
 * dissolves into the paper.
 *
 * [softness] scales every wash's blur relative to 11; [atmosphere] adds the building glazes, dried
 * edges, tide bands, and paper grain.
 */
@Composable
@MaplibreComposable
internal fun WatercolorMapContent(tiles: VectorTileSource, softness: Float, atmosphere: Boolean) {
  val soften = softness / 11f

  // 1. Masks. Everything here draws into offscreen targets, not onto the map.

  // Streets: the bare paper that every wash leaves uncovered, with wandering edges.
  StreetReserve(
    tiles,
    "watercolor-streets-tertiary",
    listOf("tertiary"),
    13.9f,
    13.9 to 0,
    14 to 1.6,
    15 to 3,
    16 to 4.8,
    18 to 12,
  )
  StreetReserve(
    tiles,
    "watercolor-streets-secondary",
    listOf("secondary"),
    13.3f,
    13.3 to 0,
    13.4 to 2.4,
    14 to 3.2,
    15 to 5,
    16 to 7.5,
    18 to 17,
  )
  StreetReserve(
    tiles,
    "watercolor-streets-primary",
    listOf("primary"),
    10f,
    10 to 1.6,
    12 to 3.2,
    14 to 6.2,
    16 to 13,
    18 to 26,
  )
  StreetReserve(
    tiles,
    "watercolor-streets-trunk",
    listOf("motorway", "trunk"),
    10f,
    10 to 3,
    12 to 6,
    14 to 11,
    16 to 21,
    18 to 40,
  )
  ImageEffectLayer(
    "watercolor-streets-reserve",
    sourceTarget = "roads",
    destinationTarget = "reserve",
  ) {
    dilate(1.2)
    blur(zoomCurve(12 to 1.8 * soften, 16 to 3 * soften))
    noise(size = 72, amount = 0.19)
    noise(size = 20, amount = 0.15)
    noise(size = 7, amount = 0.09)
    threshold(0.44)
  }

  // Water: polygons and rivers, softened into a wobbly mask with the streets cut out.
  Layer("watercolor-paint-water", "fill", tiles) {
    sourceLayer("water")
    drawInto("water-raw")
    paint("fill-color", const(Color.White))
    paint("fill-antialias", const(false))
  }
  Layer("watercolor-paint-waterway", "line", tiles) {
    sourceLayer("waterway")
    drawInto("water-raw")
    root(
      "filter",
      all(
        const(listOf("river", "canal")).contains(feature["class"].asString()),
        feature["brunnel"].asString() neq const("tunnel"),
      ),
    )
    layout("line-cap", const(LineCap.Round))
    layout("line-join", const(LineJoin.Round))
    paint("line-color", const(Color.White))
    paint(
      "line-width",
      interpolate(
        exponential(1.3f),
        zoom(),
        10 to const(0.8.dp),
        14 to const(3.dp),
        18 to const(10.dp),
      ),
    )
  }
  ImageEffectLayer(
    "watercolor-water-mask",
    sourceTarget = "water-raw",
    destinationTarget = "water",
  ) {
    blur(zoomCurve(12 to 2.4 * soften, 14 to 3.2 * soften, 16 to 4.6 * soften))
    noise(size = 58, amount = 0.16)
    noise(size = 14, amount = 0.09)
    threshold(0.38)
    combine("reserve", "subtract")
  }
  ImageEffectLayer(
    "watercolor-water-blur-mask",
    sourceTarget = "water",
    destinationTarget = "water-blur",
  ) {
    blur(zoomCurve(12 to 5 * soften, 16 to 10 * soften))
  }

  // Parks and other green areas.
  GreenMask(tiles, "watercolor-paint-park", "park", filter = null)
  GreenMask(
    tiles,
    "watercolor-paint-landcover",
    "landcover",
    const(listOf("wood", "grass", "farmland")).contains(feature["class"].asString()),
  )
  GreenMask(
    tiles,
    "watercolor-paint-landuse",
    "landuse",
    const(listOf("cemetery", "stadium", "park", "recreation_ground"))
      .contains(feature["class"].asString()),
  )
  ImageEffectLayer(
    "watercolor-green-mask",
    sourceTarget = "green-raw",
    destinationTarget = "green",
  ) {
    blur(zoomCurve(12 to 2.8 * soften, 14 to 3.6 * soften, 16 to 5 * soften))
    noise(size = 58, amount = 0.16)
    noise(size = 14, amount = 0.09)
    threshold(0.64)
    combine("reserve", "subtract")
  }

  if (atmosphere) {
    // Buildings at a few different strengths, so the glazes pool unevenly.
    Layer("watercolor-draw-blocks", "fill", tiles) {
      sourceLayer("building")
      drawInto("blocks")
      minZoom(13)
      paint("fill-color", const(Color.Black))
      paint(
        "fill-opacity",
        match(
          feature.id().convertToNumber(const(0f)) % const(4),
          branch(0, const(0.7f)),
          branch(1, const(0.85f)),
          branch(2, const(1f)),
          fallback = const(0.6f),
        ),
      )
    }
  }

  // 2. The painting, on warm cotton paper.
  BackgroundLayer("watercolor-paper") { color = const(Paper) }

  // A mottled sienna, ochre, and rose wash over all the land, with the streets left bare.
  ImageEffectLayer("watercolor-land-wash") {
    linearGradient(length = 1_000_000_000)
    noise(size = 560, amount = 0.45)
    noise(size = 140, amount = 0.25)
    noise(size = 36, amount = 0.1)
    ramp(
      0.14 to Color(180, 166, 180).copy(alpha = 0.62f),
      0.28 to Color(169, 164, 99).copy(alpha = 0.55f),
      0.40 to Color(221, 182, 110).copy(alpha = 0.55f),
      0.50 to Color(236, 217, 138).copy(alpha = 0.42f),
      0.60 to Color(221, 182, 110).copy(alpha = 0.62f),
      0.72 to Color(218, 154, 92).copy(alpha = 0.66f),
      0.84 to Color(201, 122, 128).copy(alpha = 0.62f),
      0.95 to Color(200, 116, 62).copy(alpha = 0.75f),
    )
    combine("reserve", "subtract")
  }

  // Olive-gold bleeding outward from the parks, as if painted wet-in-wet.
  ImageEffectLayer("watercolor-parks-bleed", sourceTarget = "green") {
    blur(zoomCurve(12 to 4 * soften, 16 to 7 * soften))
    noise(size = 38, amount = 0.14)
    ramp(
      0.10 to Color.Transparent,
      0.18 to Color(173, 173, 102).copy(alpha = 0.52f),
      0.48 to Color(173, 173, 102).copy(alpha = 0.28f),
    )
    combine("green", "subtract")
    combine("reserve", "subtract")
  }

  if (atmosphere) {
    // Two translucent building glazes, offset in opposite directions like misregistered prints.
    // Steep pitches compress the buildings, so the glazes fade there.
    val pitchFade = pitchCurve(30 to 1, 60 to 0.58)
    fun glazeOpacity(at13: Number, at15: Number, at17: Number) =
      curve(
        "zoom",
        listOf(
          13 to times(at13, pitchFade),
          15 to times(at15, pitchFade),
          17 to times(at17, pitchFade),
        ),
      )
    ImageEffectLayer("watercolor-glaze-warm", sourceTarget = "blocks", minZoom = 13) {
      offset(curve("zoom", listOf(13 to vector(1, 0.7), 16 to vector(1.6, 1.1))))
      color(Color(0xFF8A5040))
      opacity(glazeOpacity(0.16, 0.34, 0.36))
      combine("reserve", "subtract")
    }
    ImageEffectLayer("watercolor-glaze-cool", sourceTarget = "blocks", minZoom = 13) {
      blur(zoomCurve(13 to 0.8, 16 to 1.3))
      offset(curve("zoom", listOf(13 to vector(-1.2, -1.5), 16 to vector(-2, -2.4))))
      color(Color(0xFF7A6478))
      opacity(glazeOpacity(0.14, 0.28, 0.32))
      combine("reserve", "subtract")
    }
    // A dark sepia rim where the land wash dried along the streets.
    ImageEffectLayer("watercolor-land-dried-edge", sourceTarget = "reserve") {
      invert()
      highPass(zoomCurve(12 to 2.2, 16 to 3.4))
      noise(size = 24, amount = 0.16)
      ramp(
        0.08 to Color.Transparent,
        0.22 to Color(110, 58, 28).copy(alpha = 0.22f),
        0.42 to Color(110, 58, 28).copy(alpha = 0.48f),
      )
      combine("reserve", "subtract")
    }
  }

  // The Thames in deep teal, darker where the softened mask is thickest.
  ImageEffectLayer("watercolor-water-wash", sourceTarget = "water-blur") {
    noise(size = 80, amount = 0.06)
    ramp(
      0.48 to Color(42, 104, 120),
      0.70 to Color(79, 141, 152),
      0.95 to Color(122, 170, 168),
    )
    combine("water", "multiply")
  }
  ImageEffectLayer("watercolor-green-wash", sourceTarget = "green") {
    opacity(0.74)
    noise(size = 170, amount = 0.42)
    noise(size = 42, amount = 0.2)
    ramp(
      0.18 to Color(70, 105, 74),
      0.34 to Color(111, 152, 120),
      0.55 to Color(129, 160, 109),
      0.72 to Color(147, 168, 98),
      0.90 to Color(180, 183, 102),
    )
    combine("green", "multiply")
  }
  // Pigment pooled dark along the riverbanks.
  ImageEffectLayer("watercolor-water-bank", sourceTarget = "water") {
    highPass(zoomCurve(12 to 1.5, 16 to 2.4))
    noise(size = 20, amount = 0.12)
    ramp(
      0.05 to Color.Transparent,
      0.20 to Color(29, 74, 88).copy(alpha = 0.65f),
      0.42 to Color(29, 74, 88).copy(alpha = 0.88f),
    )
    combine("water", "multiply")
  }

  if (atmosphere) {
    // Tide lines inside the river.
    ImageEffectLayer("watercolor-water-tides", sourceTarget = "water-blur") {
      noise(size = 40, amount = 0.06)
      opacity(0.93)
      bands(count = 3, width = 0.035)
      color(Color(0xFF1D4A58))
      opacity(0.42)
      combine("water", "multiply")
    }
    // Fine paper grain, fixed to the screen like the sheet itself.
    ImageEffectLayer("watercolor-paper-tooth") {
      linearGradient(length = 1_000_000_000)
      noise(size = 4, amount = 0.42, anchor = "viewport")
      noise(size = 14, amount = 0.18, anchor = "viewport")
      ramp(0.55 to Color.Transparent, 0.82 to Color(74, 56, 38).copy(alpha = 0.14f))
      opacity(pitchCurve(0 to 1, 40 to 0.72, 60 to 0.45))
    }
    // A tea-stained rim around the sheet.
    ImageEffectLayer("watercolor-paper-rim") {
      radialGradient()
      noise(size = 180, amount = 0.14, anchor = "viewport")
      ramp(
        0.44 to Color.Transparent,
        0.76 to Color(138, 90, 46).copy(alpha = 0.14f),
        1.0 to Color(138, 90, 46).copy(alpha = 0.36f),
      )
    }
  }

  // At steep pitches, the far edge of the map fades into the paper.
  ImageEffectLayer("watercolor-horizon-dissolve") {
    linearGradient(angle = 0)
    ramp(
      0.0 to Paper.copy(alpha = 0.82f),
      0.22 to Paper.copy(alpha = 0.42f),
      0.45 to Paper.copy(alpha = 0f),
    )
    opacity(pitchCurve(25 to 0, 50 to 0.85, 70 to 1))
  }

  // Deep blue river names and warm sepia place names.
  val sepia = const(Color(0xFF7B4A26))
  val paperHalo = const(Paper.copy(alpha = 0.85f))
  SymbolLayer("watercolor-river-names", tiles, "waterway") {
    minZoom = 12f
    filter =
      all(
        feature["class"].asString() eq const("river"),
        feature["brunnel"].asString() neq const("tunnel"),
      )
    placement = const(SymbolPlacement.Line)
    spacing = interpolate(linear(), zoom(), 12 to const(520.dp), 16 to const(900.dp))
    textField = feature["name"].asString()
    textFont = const(listOf("Noto Sans Italic"))
    textSize = interpolate(linear(), zoom(), 12 to const(13.sp), 16 to const(18.sp))
    textLetterSpacing = const(0.4f.em)
    textMaxAngle = const(25f)
    textColor = const(Color(0xFF174A78))
    textHaloColor = const(Color(150, 190, 196).copy(alpha = 0.6f))
    textHaloWidth = const(1.dp)
  }
  SymbolLayer("watercolor-district-names", tiles, "place") {
    val placeClass = feature["class"].asString()
    filter =
      any(
        placeClass eq const("suburb"),
        all(placeClass eq const("quarter"), zoom() gte const(14f)),
      )
    textField = feature["name"].asString()
    textFont = const(listOf("Noto Sans Bold"))
    textTransform = const(TextTransform.Uppercase)
    textSize =
      interpolate(
        linear(),
        zoom(),
        11 to match(placeClass, branch("suburb", const(11.sp)), fallback = const(10.sp)),
        16 to match(placeClass, branch("suburb", const(15.sp)), fallback = const(12.5.sp)),
      )
    textLetterSpacing = const(0.32f.em)
    textMaxWidth = const(9f.em)
    textPadding = interpolate(linear(), zoom(), 12 to const(46.dp), 16 to const(14.dp))
    textColor = sepia
    textHaloColor = paperHalo
    textHaloWidth = const(1.5.dp)
    textHaloBlur = const(0.5.dp)
  }
  SymbolLayer("watercolor-neighbourhood-names", tiles, "place") {
    minZoom = 15f
    filter = feature["class"].asString() eq const("neighbourhood")
    textField = feature["name"].asString()
    textFont = const(listOf("Noto Sans Italic"))
    textSize = interpolate(linear(), zoom(), 15 to const(12.sp), 17 to const(14.sp))
    textLetterSpacing = const(0.08f.em)
    textMaxWidth = const(8f.em)
    textPadding = const(14.dp)
    textColor = sepia
    textHaloColor = paperHalo
    textHaloWidth = const(1.3.dp)
  }
  SymbolLayer("watercolor-city-name", tiles, "place") {
    maxZoom = 11.5f
    filter = feature["class"].asString() eq const("city")
    textField = feature["name"].asString()
    textFont = const(listOf("Noto Sans Bold"))
    textSize = const(20.sp)
    textLetterSpacing = const(0.45f.em)
    textTransform = const(TextTransform.Uppercase)
    textColor = sepia
    textHaloColor = paperHalo
    textHaloWidth = const(1.6.dp)
  }
}

/**
 * Streets of [classes] drawn into the `roads` target, `zoom to width` [stops] widened at steep
 * pitches so foreshortened streets stay open.
 */
@Composable
@MaplibreComposable
private fun StreetReserve(
  tiles: VectorTileSource,
  id: String,
  classes: List<String>,
  minZoom: Float,
  vararg stops: Pair<Number, Number>,
) {
  val pitchWiden =
    interpolate(linear(), pitch(), 0 to const(1f), 30 to const(1.04f), 60 to const(1.18f))
  val width: Expression<DpValue> =
    interpolate(
      exponential(1.2f),
      zoom(),
      *stops.map { (at, width) -> at to const(width.toFloat().dp) * pitchWiden }.toTypedArray(),
    )
  Layer(id, "line", tiles) {
    sourceLayer("transportation")
    drawInto("roads")
    minZoom(minZoom)
    root("filter", linesOfClass(classes))
    layout("line-cap", const(LineCap.Butt))
    layout("line-join", const(LineJoin.Round))
    paint("line-color", const(Color.White))
    paint("line-width", width)
  }
}

/** Features of [sourceLayer] drawn into the `green-raw` target. */
@Composable
@MaplibreComposable
private fun GreenMask(
  tiles: VectorTileSource,
  id: String,
  sourceLayer: String,
  filter: Expression<BooleanValue>?,
) {
  Layer(id, "fill", tiles) {
    sourceLayer(sourceLayer)
    drawInto("green-raw")
    root("filter", filter)
    paint("fill-color", const(Color.White))
    paint("fill-antialias", const(false))
  }
}
