@file:OptIn(org.maplibre.compose.ExperimentalMaplibreComposeApi::class)

package org.maplibre.compose.demoapp.demos.imageeffects

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.demoapp.Demo
import org.maplibre.compose.demoapp.DemoAppState
import org.maplibre.compose.demoapp.DemoDestination
import org.maplibre.compose.demoapp.DemoPointerPin
import org.maplibre.compose.demoapp.DemoStyle
import org.maplibre.compose.demoapp.design.SegmentedRow
import org.maplibre.compose.demoapp.design.SliderRow
import org.maplibre.compose.demoapp.design.SwitchRow
import org.maplibre.compose.demoapp.flyTo
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.dsl.all
import org.maplibre.compose.expression.dsl.asString
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.expression.dsl.contains
import org.maplibre.compose.expression.dsl.eq
import org.maplibre.compose.expression.dsl.feature
import org.maplibre.compose.expression.value.BooleanValue
import org.maplibre.compose.expression.value.GeometryType
import org.maplibre.compose.source.rememberVectorTileSource
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.Sky
import org.maplibre.compose.style.StyleOptions
import org.maplibre.spatialk.geojson.Position

/**
 * An offscreen image that layers draw into instead of the map. [maxScale] caps its texels per
 * logical pixel; [highPrecision] asks for 16-bit float channels where the device supports them.
 */
internal data class OffscreenTarget(
  val id: String,
  val maxScale: Double = 1.0,
  val highPrecision: Boolean = false,
)

/** Lines of the OpenMapTiles `transportation` layer whose class is one of [classes]. */
internal fun linesOfClass(classes: List<String>): Expression<BooleanValue> =
  all(
    feature.geometryType() eq const(GeometryType.LineString),
    const(classes).contains(feature["class"].asString()),
  )

/**
 * Each look's base style holds only what Compose cannot declare: the glyph endpoint and the
 * offscreen targets, which the image-process plugin reads from the style root. Sources, sky, and
 * layers come from the demo.
 */
private enum class Look(
  val label: String,
  override val isDark: Boolean,
  val center: Position,
  val bearing: Double,
  val targets: List<OffscreenTarget>,
  val spreadLabel: String,
  val atmosphereLabel: String,
) : DemoStyle {
  Neon(
    label = "Neon",
    isDark = true,
    center = ShinjukuStation,
    bearing = -25.0,
    targets = NeonTargets,
    spreadLabel = "Glow spread",
    atmosphereLabel = "Outlines and vignette",
  ),
  Watercolor(
    label = "Watercolor",
    isDark = false,
    center = LondonThames,
    bearing = 75.0,
    targets = WatercolorTargets,
    spreadLabel = "Wash softness",
    atmosphereLabel = "Paper and glazes",
  );

  override val displayName = "$label (image effects)"

  override val base = BaseStyle.Json {
    put("version", 8)
    put("glyphs", "https://tiles.openfreemap.org/fonts/{fontstack}/{range}.pbf")
    putJsonArray("org.maplibre.mlnrs:targets") {
      targets.forEach { target ->
        addJsonObject {
          put("id", target.id)
          put("max-scale", target.maxScale)
          if (target.highPrecision) put("precision", "high")
        }
      }
    }
    putJsonObject("sources") {}
    putJsonArray("layers") {}
  }

  val camera = CameraPosition(center = center, zoom = 14.2, bearing = bearing, pitch = 55.0)
}

/**
 * The image-process plugin from ExtraPlugins restyling live OpenFreeMap vector tiles. Layers draw
 * masks into offscreen targets, and image-process layers blur, erode, add noise to, recolor, and
 * combine those targets before drawing them onto the map.
 */
object ImageEffectsDemo : Demo {
  override val name = "Neon and watercolor"
  override val description =
    "Image-process plugin layers turning live vector tiles into Tokyo neon and London watercolor."

  private var look by mutableStateOf(Look.Neon)
  private var spread by mutableFloatStateOf(11f)
  private var atmosphere by mutableStateOf(true)

  override val preferredLightStyle: DemoStyle
    get() = look

  override val destination: DemoDestination
    get() = DemoDestination.ExactCamera(look.camera)

  override val pointerPin: DemoPointerPin
    get() = DemoPointerPin(look.center, destination)

  @Composable
  override fun styleOptions(base: StyleOptions, style: DemoStyle) =
    StyleOptions(base) {
      sky =
        when (look) {
          Look.Neon ->
            Sky {
              skyColor = const(Color(0xFF0B0630))
              horizonColor = const(Color(0xFF40104A))
              fogColor = const(Color(0xFF1A0A35))
              fogGroundBlend = const(0.4f)
              horizonFogBlend = const(0.6f)
              skyHorizonBlend = const(0.6f)
            }
          Look.Watercolor ->
            Sky {
              skyColor = const(Paper)
              horizonColor = const(Paper)
              fogColor = const(Paper)
              fogGroundBlend = const(0.5f)
              horizonFogBlend = const(0.8f)
              skyHorizonBlend = const(0.8f)
            }
        }
    }

  @Composable
  override fun MapContent(style: DemoStyle) {
    val tiles = rememberVectorTileSource("https://tiles.openfreemap.org/planet")
    when (look) {
      Look.Neon -> NeonMapContent(tiles, spread, atmosphere)
      Look.Watercolor -> WatercolorMapContent(tiles, spread, atmosphere)
    }
  }

  @Composable
  override fun PeekPanel(state: DemoAppState) {
    val scope = rememberCoroutineScope()
    SegmentedRow(
      label = "Look",
      options = Look.entries,
      selected = look,
      optionLabel = { it.label },
      onSelect = {
        look = it
        scope.launch {
          state.mapState.flyTo(destination, state.settings.flightAnimation)
        }
      },
    )
  }

  @Composable
  override fun Panel(state: DemoAppState) {
    SliderRow(
      label = look.spreadLabel,
      value = spread,
      range = 4f..20f,
      valueLabel = { "${it.roundToInt()} px" },
      onChange = { spread = it.roundToInt().toFloat() },
    )
    SwitchRow(look.atmosphereLabel, atmosphere) { atmosphere = it }
  }
}
