@file:OptIn(org.maplibre.compose.ExperimentalMaplibreComposeApi::class)

package org.maplibre.compose.demoapp.demos

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.maplibre.compose.MaplibreComposable
import org.maplibre.compose.camera.CameraConstraints
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.demoapp.Demo
import org.maplibre.compose.demoapp.DemoAppState
import org.maplibre.compose.demoapp.DemoDestination
import org.maplibre.compose.demoapp.DemoPointerPin
import org.maplibre.compose.demoapp.DemoStyle
import org.maplibre.compose.demoapp.MapProjectionMode
import org.maplibre.compose.demoapp.design.SectionHeader
import org.maplibre.compose.demoapp.design.SegmentedRow
import org.maplibre.compose.demoapp.design.SliderRow
import org.maplibre.compose.demoapp.design.SwitchRow
import org.maplibre.compose.demoapp.plugin.GlobeAtmosphereLayer
import org.maplibre.compose.demoapp.plugin.IridescentSurfaceLayer
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.expression.dsl.eq
import org.maplibre.compose.expression.dsl.feature
import org.maplibre.compose.extraplugins.BackdropLayer
import org.maplibre.compose.extraplugins.StarfieldLayer
import org.maplibre.compose.layer.BackgroundLayer
import org.maplibre.compose.layer.FillLayer
import org.maplibre.compose.layer.LineLayer
import org.maplibre.compose.source.rememberVectorTileSource
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.Sky
import org.maplibre.compose.style.StyleOptions
import org.maplibre.spatialk.geojson.Position

private object IridescentGlobeStyle : DemoStyle {
  override val displayName = "Iridescent globe"
  override val isDark = true
  override val base = BaseStyle.Json {
    put("version", 8)
    put("glyphs", "https://tiles.openfreemap.org/fonts/{fontstack}/{range}.pbf")
    putJsonObject("sources") {}
    putJsonArray("layers") {}
  }
}

private enum class AtmosphereTint(val label: String, val color: Color, val borderColor: Color) {
  Cyan("Cyan", Color(0xFF1FBDFF), Color(0x559EEDFF)),
  Violet("Violet", Color(0xFFB388FF), Color(0x55D1B3FF)),
  Gold("Gold", Color(0xFFFFCA62), Color(0x55FFE0A3)),
}

object IridescentGlobeDemo : Demo {
  override val name = "Iridescent globe"
  override val description =
    "Custom Rust plugin layers drawing thin-film iridescence and an atmospheric rim on the globe."
  override val preferredLightStyle: DemoStyle = IridescentGlobeStyle

  private val InitialCamera =
    CameraPosition(center = Position(longitude = -35.0, latitude = 29.0), zoom = 1.05)

  override val destination = DemoDestination.ExactCamera(InitialCamera)
  override val pointerPin = DemoPointerPin(InitialCamera.center, destination)

  // Keep the camera in pure globe projection; ProjectionType.Globe starts blending to Mercator
  // above zoom 11.
  override val cameraConstraints = CameraConstraints { maxZoom = 11.0 }

  private var speed by mutableFloatStateOf(1f)
  private var seconds by mutableDoubleStateOf(0.0)

  private var showSurface by mutableStateOf(true)
  private var surfaceScale by mutableFloatStateOf(1f)
  private var surfaceSheen by mutableFloatStateOf(1f)

  private var showAtmosphere by mutableStateOf(true)
  private var atmosphereThickness by mutableFloatStateOf(1f)
  private var atmosphereReflection by mutableFloatStateOf(1f)
  private var atmosphereTint by mutableStateOf(AtmosphereTint.Cyan)

  private var showStars by mutableStateOf(true)
  private var showBorders by mutableStateOf(true)
  private var oceanOpacity by mutableFloatStateOf(0.95f)

  @Composable
  override fun styleOptions(base: StyleOptions, style: DemoStyle) =
    StyleOptions(base) {
      projection = MapProjectionMode.Globe.projection
      sky = Sky.None
    }

  @Composable
  override fun MapContent(style: DemoStyle) {
    val paused = speed <= 0.01f
    LaunchedEffect(paused) {
      if (paused) return@LaunchedEffect
      var previous = withFrameMillis { it }
      while (true) {
        withFrameMillis { now ->
          val delta = (now - previous) / 1000.0
          previous = now
          seconds += delta * speed
        }
      }
    }

    val tiles = rememberVectorTileSource("https://tiles.openfreemap.org/planet")

    AnimatedStarfield(visible = showStars, time = { seconds.toFloat() })
    BackdropLayer("globe-space") { color = const(Color(0xFF060310)) }
    BackgroundLayer("globe-ground") { color = const(Color(0xFF141224)) }

    AnimatedIridescentSurface(
      visible = showSurface,
      scale = surfaceScale,
      sheen = surfaceSheen,
      time = { seconds.toFloat() },
    )

    // Standard vector layers compose directly over the custom shader: deep water masks most of
    // the iridescence to the continents while letting a hint of spectrum show through the oceans.
    FillLayer("globe-oceans", tiles, "water") {
      color = const(Color(0xFF020311))
      opacity = const(oceanOpacity)
    }
    LineLayer("globe-borders", tiles, "boundary") {
      visible = showBorders
      filter = feature["admin_level"] eq const(2)
      color = const(atmosphereTint.borderColor)
      width = const(0.6.dp)
    }

    AnimatedAtmosphere(
      visible = showAtmosphere,
      thickness = atmosphereThickness,
      reflection = atmosphereReflection,
      tint = atmosphereTint.color,
      time = { seconds.toFloat() },
    )
  }

  @Composable
  override fun PeekPanel(state: DemoAppState) {
    SliderRow(
      label = "Animation speed",
      value = speed,
      range = 0f..2f,
      valueLabel = { if (it <= 0.01f) "Paused" else "${(it * 100).roundToInt()}%" },
      onChange = { speed = it },
    )
  }

  @Composable
  override fun Panel(state: DemoAppState) {
    SectionHeader("Iridescent surface")
    SwitchRow("Show surface", showSurface) { showSurface = it }
    if (showSurface) {
      SliderRow(
        label = "Band scale",
        value = surfaceScale,
        range = 0.4f..2.5f,
        valueLabel = { "${(it * 10f).roundToInt() / 10f}×" },
        onChange = { surfaceScale = it },
      )
      SliderRow(
        label = "Sheen",
        value = surfaceSheen,
        range = 0f..2f,
        valueLabel = { "${(it * 100).roundToInt()}%" },
        onChange = { surfaceSheen = it },
      )
    }

    SectionHeader("Atmosphere")
    SwitchRow("Show atmosphere", showAtmosphere) { showAtmosphere = it }
    if (showAtmosphere) {
      SliderRow(
        label = "Rim width",
        value = atmosphereThickness,
        range = 0.3f..2.5f,
        valueLabel = { "${(it * 10f).roundToInt() / 10f}×" },
        onChange = { atmosphereThickness = it },
      )
      SliderRow(
        label = "Surface reflection",
        value = atmosphereReflection,
        range = 0f..2f,
        valueLabel = { "${(it * 100).roundToInt()}%" },
        onChange = { atmosphereReflection = it },
      )
      SegmentedRow(
        label = "Tint",
        options = AtmosphereTint.entries,
        selected = atmosphereTint,
        optionLabel = { it.label },
        onSelect = { atmosphereTint = it },
      )
    }

    SectionHeader("Scene")
    SwitchRow("Starfield", showStars) { showStars = it }
    SwitchRow("Country borders", showBorders) { showBorders = it }
    SliderRow(
      label = "Ocean mask",
      value = oceanOpacity,
      range = 0.5f..1f,
      valueLabel = { "${(it * 100).roundToInt()}%" },
      onChange = { oceanOpacity = it },
    )
  }
}

@Composable
@MaplibreComposable
private fun AnimatedStarfield(visible: Boolean, time: () -> Float) {
  StarfieldLayer("globe-stars") {
    this.visible = visible
    density = const(6500f)
    size = const(1.6.dp)
    sizeVariation = const(0.6f)
    brightnessVariation = const(0.8f)
    twinkle = const(0.8f)
    twinkleSpeed = const(0.35f)
    this.time = const(time())
  }
}

@Composable
@MaplibreComposable
private fun AnimatedIridescentSurface(
  visible: Boolean,
  scale: Float,
  sheen: Float,
  time: () -> Float,
) {
  IridescentSurfaceLayer("globe-surface") {
    this.visible = visible
    this.scale = const(scale)
    this.sheen = const(sheen)
    this.time = const(time())
  }
}

@Composable
@MaplibreComposable
private fun AnimatedAtmosphere(
  visible: Boolean,
  thickness: Float,
  reflection: Float,
  tint: Color,
  time: () -> Float,
) {
  GlobeAtmosphereLayer("globe-atmosphere") {
    this.visible = visible
    this.thickness = const(thickness)
    this.reflection = const(reflection)
    this.color = const(tint)
    this.time = const(time())
  }
}
