@file:OptIn(org.maplibre.compose.ExperimentalMaplibreComposeApi::class)

package org.maplibre.compose.demoapp.demos

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.PaintingStyle
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.demoapp.Demo
import org.maplibre.compose.demoapp.DemoAppState
import org.maplibre.compose.demoapp.DemoDestination
import org.maplibre.compose.demoapp.DemoParameter
import org.maplibre.compose.demoapp.DemoPointerPin
import org.maplibre.compose.demoapp.DemoStyle
import org.maplibre.compose.demoapp.OpenFreeMap
import org.maplibre.compose.demoapp.center
import org.maplibre.compose.demoapp.design.DropdownRow
import org.maplibre.compose.demoapp.design.SectionHeader
import org.maplibre.compose.demoapp.design.SliderRow
import org.maplibre.compose.demoapp.design.SwitchRow
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.extraplugins.ParticleOverlayLayer
import org.maplibre.compose.extraplugins.ParticleOverlayLayerBlend
import org.maplibre.compose.map.LocalMapState
import org.maplibre.compose.style.PreparedImage
import org.maplibre.compose.style.ResolvedStyleImage
import org.maplibre.compose.style.StyleLoadState
import org.maplibre.compose.style.TransitionOptions
import org.maplibre.spatialk.geojson.BoundingBox
import org.maplibre.spatialk.geojson.Position

object Manhattan3dDemo : Demo {
  override val name = "3D Manhattan"
  override val description =
    "3D buildings in Manhattan's financial district with volumetric weather particles and offline download."
  override val preferredLightStyle = OpenFreeMap.Liberty

  private const val LeafImageId = "manhattan-weather-leaf"
  private const val FrozenTimeSeconds = 12.5f
  private val CrossfadeTransition = TransitionOptions(600.milliseconds)

  private val offlineRegion =
    BoundingBox(west = -74.020, south = 40.700, east = -73.993, north = 40.722)

  override val destination =
    DemoDestination.ExactCamera(
      CameraPosition(
        center = Position(longitude = -74.0109, latitude = 40.7085),
        zoom = 14.2,
        bearing = 2.0,
        pitch = 60.0,
      ),
    )
  override val pointerPin = DemoPointerPin(offlineRegion.center, destination)

  private data class ParticlePass(
    val id: String,
    val color: Color,
    val opacity: Float,
    val blend: ParticleOverlayLayerBlend,
    val size: Float,
    val blur: Float,
  )

  private enum class WeatherEffect(
    val label: String,
    val passes: List<ParticlePass> = emptyList(),
    val image: String = "",
    val baseElevation: Float = -86f,
    val windElevationShift: Float = 0f,
    val spread: Float = 10f,
    val baseSpeed: Float = 0f,
    val windSpeedBoost: Float = 0f,
    val stretch: Float = 0f,
    val baseTurbulence: Float = 0f,
    val windTurbulenceBoost: Float = 0f,
    val spin: Float = 0f,
  ) {
    Off("Off"),
    Rain(
      label = "Rain",
      passes =
        listOf(
          ParticlePass(
            id = "manhattan-weather-rain",
            color = Color(red = 195 / 255f, green = 222 / 255f, blue = 1f, alpha = 0.72f),
            opacity = 1f,
            blend = ParticleOverlayLayerBlend.Normal,
            size = 2.2f,
            blur = 0.25f,
          ),
        ),
      baseElevation = -86f,
      windElevationShift = 28f,
      spread = 5f,
      baseSpeed = 480f,
      windSpeedBoost = 260f,
      stretch = 0.048f,
      baseTurbulence = 4f,
      windTurbulenceBoost = 16f,
    ),
    Snow(
      label = "Snow",
      passes =
        listOf(
          ParticlePass(
            id = "manhattan-weather-snow",
            color = Color(red = 248 / 255f, green = 252 / 255f, blue = 1f, alpha = 0.92f),
            opacity = 1f,
            blend = ParticleOverlayLayerBlend.Normal,
            size = 5.5f,
            blur = 0.65f,
          ),
        ),
      baseElevation = -84f,
      windElevationShift = 42f,
      spread = 18f,
      baseSpeed = 52f,
      windSpeedBoost = 75f,
      baseTurbulence = 22f,
      windTurbulenceBoost = 44f,
      spin = 75f,
    ),
    Embers(
      label = "Embers",
      passes =
        listOf(
          ParticlePass(
            id = "manhattan-weather-embers-soot",
            color = Color(0xFF5A200C),
            opacity = 0.55f,
            blend = ParticleOverlayLayerBlend.Multiply,
            size = 12f,
            blur = 1f,
          ),
          ParticlePass(
            id = "manhattan-weather-embers-glow",
            color = Color(0xFFFF4A0A),
            opacity = 0.5f,
            blend = ParticleOverlayLayerBlend.PlusLighter,
            size = 9f,
            blur = 1f,
          ),
          ParticlePass(
            id = "manhattan-weather-embers-core",
            color = Color(0xFFFFD48A),
            opacity = 1f,
            blend = ParticleOverlayLayerBlend.PlusLighter,
            size = 2.5f,
            blur = 0.6f,
          ),
        ),
      baseElevation = 72f,
      windElevationShift = -36f,
      spread = 24f,
      baseSpeed = 90f,
      windSpeedBoost = 120f,
      stretch = 0.016f,
      baseTurbulence = 28f,
      windTurbulenceBoost = 52f,
    ),
    Leaves(
      label = "Leaves",
      passes =
        listOf(
          ParticlePass(
            id = "manhattan-weather-leaves",
            color = Color(0xFFE06A2B),
            opacity = 0.92f,
            blend = ParticleOverlayLayerBlend.Normal,
            size = 14f,
            blur = 0f,
          ),
        ),
      image = LeafImageId,
      baseElevation = -70f,
      windElevationShift = 42f,
      spread = 24f,
      baseSpeed = 65f,
      windSpeedBoost = 95f,
      baseTurbulence = 30f,
      windTurbulenceBoost = 60f,
      spin = 135f,
    ),
  }

  private var effect by mutableStateOf(WeatherEffect.Off)
  private var intensity by mutableFloatStateOf(12f)
  private var windDirection by mutableFloatStateOf(135f)
  private var windStrength by mutableFloatStateOf(35f)
  private var frozen by mutableStateOf(false)
  /** The particle clock in seconds; negative runs it from the system clock. */
  private var time by mutableFloatStateOf(-1f)

  override val parameters =
    listOf(
      DemoParameter.Number(DemoParameter.TimeName, ::time),
      DemoParameter.choice("weather", ::effect),
      DemoParameter.Number("intensity", ::intensity),
      DemoParameter.Number("wind-direction", ::windDirection),
      DemoParameter.Number("wind", ::windStrength),
    )

  @Composable
  override fun MapContent(style: DemoStyle) {
    val mapState = LocalMapState.current
    val leafImage = remember { createLeafStyleImage() }
    val loadState = mapState?.style?.loadState
    DisposableEffect(mapState, style, loadState) {
      if (mapState != null && !mapState.isClosed && loadState == StyleLoadState.Ready) {
        mapState.style.images.set(LeafImageId, leafImage)
      }
      onDispose {
        if (mapState != null && !mapState.isClosed) {
          mapState.style.images.remove(LeafImageId)
        }
      }
    }

    val windFactor = (windStrength / 100f).coerceIn(0f, 1f)
    val particleTime = if (frozen) FrozenTimeSeconds else time
    val activeEffect = effect
    val activeDensity = intensity
    val activeWindDirection = windDirection

    // Keep every preset's layers in the style and crossfade opacity between effects.
    for (preset in WeatherEffect.entries) {
      val elevation =
        (preset.baseElevation + preset.windElevationShift * windFactor).coerceIn(-90f, 90f)
      val speed = preset.baseSpeed + preset.windSpeedBoost * windFactor
      val turbulence = preset.baseTurbulence + preset.windTurbulenceBoost * windFactor
      for (pass in preset.passes) {
        val targetOpacity = if (preset == activeEffect) pass.opacity else 0f
        ParticleOverlayLayer(id = pass.id) {
          density = const(activeDensity)
          color = const(pass.color)
          opacity = const(targetOpacity)
          opacityTransition = CrossfadeTransition
          layerBlend = const(pass.blend)
          size = const(pass.size.dp)
          blur = const(pass.blur)
          image = const(preset.image)
          direction = const(activeWindDirection)
          this.elevation = const(elevation)
          spread = const(preset.spread)
          this.speed = const(speed)
          stretch = const(preset.stretch)
          this.turbulence = const(turbulence)
          spin = const(preset.spin)
          time = const(particleTime)
        }
      }
    }
  }

  @Composable
  override fun PeekPanel(state: DemoAppState) {
    DropdownRow(
      label = "Weather",
      options = WeatherEffect.entries,
      selected = effect,
      optionLabel = { it.label },
      onSelect = { effect = it },
    )
  }

  @Composable
  override fun Panel(state: DemoAppState) {
    if (effect != WeatherEffect.Off) {
      SectionHeader("Weather")
      SliderRow(
        label = "Intensity",
        value = intensity,
        range = 0f..24f,
        valueLabel = { if (it <= 0.1f) "Off" else it.roundToInt().toString() },
        onChange = { intensity = it },
      )
      SliderRow(
        label = "Wind direction",
        value = windDirection,
        range = 0f..360f,
        valueLabel = { "${it.roundToInt()}°" },
        onChange = { windDirection = it },
      )
      SliderRow(
        label = "Wind",
        value = windStrength,
        range = 0f..100f,
        valueLabel = { "${it.roundToInt()}%" },
        onChange = { windStrength = it },
      )
      SwitchRow("Freeze in mid-air", frozen) { frozen = it }
    }
    OfflineRegionSection(
      region = offlineRegion,
      styleUrl = preferredLightStyle.base.uri,
      packName = name,
    )
  }
}

/** Draws a crisp autumn leaf sprite with stem and midrib for the Leaves weather effect. */
private fun createLeafStyleImage(): ResolvedStyleImage {
  val dim = 48
  val bitmap = ImageBitmap(dim, dim)
  val canvas = Canvas(bitmap)
  val fillPaint =
    Paint().apply {
      color = Color(0xFFE06A2B)
      isAntiAlias = true
      style = PaintingStyle.Fill
    }
  val veinPaint =
    Paint().apply {
      color = Color(0xFF8C3510)
      isAntiAlias = true
      style = PaintingStyle.Stroke
      strokeWidth = 2.4f
      strokeCap = StrokeCap.Round
    }
  val leaf =
    Path().apply {
      moveTo(dim * 0.5f, dim * 0.08f)
      cubicTo(dim * 0.86f, dim * 0.28f, dim * 0.86f, dim * 0.64f, dim * 0.5f, dim * 0.80f)
      cubicTo(dim * 0.14f, dim * 0.64f, dim * 0.14f, dim * 0.28f, dim * 0.5f, dim * 0.08f)
      close()
    }
  canvas.drawPath(leaf, fillPaint)
  canvas.drawLine(Offset(dim * 0.5f, dim * 0.20f), Offset(dim * 0.5f, dim * 0.94f), veinPaint)
  return ResolvedStyleImage(PreparedImage.fromBitmap(bitmap), sdf = false)
}

/**
 * A panel section that downloads [region] in the style at [styleUrl] for offline use, with progress
 * and a delete control. The section is empty on the web target, which has no offline API.
 */
@Composable expect fun OfflineRegionSection(region: BoundingBox, styleUrl: String, packName: String)
