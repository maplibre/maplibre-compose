package org.maplibre.compose.demoapp.demos.mapeffects

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.graphics.Color
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.launch
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.maplibre.compose.camera.CameraAnimation
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.demoapp.Demo
import org.maplibre.compose.demoapp.DemoAppState
import org.maplibre.compose.demoapp.DemoDestination
import org.maplibre.compose.demoapp.DemoPointerPin
import org.maplibre.compose.demoapp.DemoStyle
import org.maplibre.compose.demoapp.MapProjectionMode
import org.maplibre.compose.demoapp.design.SegmentedRow
import org.maplibre.compose.demoapp.design.SliderRow
import org.maplibre.compose.demoapp.design.SwitchRow
import org.maplibre.compose.demoapp.flyTo
import org.maplibre.compose.demoapp.plugin.MapEffectsKind
import org.maplibre.compose.demoapp.plugin.MapEffectsLayer
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.interaction.MapInteractions
import org.maplibre.compose.map.MapState
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.Light
import org.maplibre.compose.style.Sky
import org.maplibre.compose.style.StyleOptions
import org.maplibre.spatialk.geojson.Position

private object EffectsStyle : DemoStyle {
  override val displayName = "Map effects"
  override val isDark = false
  override val base = BaseStyle.Json {
    put("version", 8)
    put("glyphs", "https://tiles.openfreemap.org/fonts/{fontstack}/{range}.pbf")
    putJsonObject("sources") {}
    putJsonArray("layers") {}
  }
}

internal val Paris = Position(2.352, 48.87442)
internal val Montreal = Position(-73.575, 45.523)

private enum class Viewpoint(val camera: CameraPosition) {
  Globe(CameraPosition(Position(-35.0, 29.0), zoom = 1.05)),
  Streets(CameraPosition(Paris, zoom = 16.1, bearing = -65.0, pitch = 47.0)),
}

internal enum class StreetStyle {
  Night,
  Day,
  Satellite,
}

private enum class Burst(val kind: MapEffectsKind) {
  Fireworks(MapEffectsKind.Fireworks),
  Hearts(MapEffectsKind.Hearts),
}

// Around the block along Rue Martel, Rue de Paradis, Rue d'Hauteville and
// Rue des Petites-Écuries. Street geometry from OpenStreetMap (ODbL).
private val Route =
  listOf(
    Position(2.352657, 48.873388),
    Position(2.353467, 48.874775),
    Position(2.350908, 48.875325),
    Position(2.350516, 48.873819),
    Position(2.351938, 48.873617),
  )

// Slow the head of the trail before each turn. The last leg is half as long.
private fun trailPosition(seconds: Double): Position {
  val leg = ((seconds + 7.0) % 40.5) / 9.0
  val index = leg.toInt()
  val start = Route[index]
  val end = Route[(index + 1) % Route.size]
  val progress = (leg - index) * (if (index == Route.lastIndex) 2 else 1)
  val fraction = progress - 0.65 * sin(2 * PI * progress) / (2 * PI)
  return Position(
    start.longitude + (end.longitude - start.longitude) * fraction,
    start.latitude + (end.latitude - start.latitude) * fraction,
  )
}

object MapEffectsDemo : Demo {
  override val name = "Map effects"
  override val description =
    "Toggle shader effects from a custom Rust layer. Tap the map to launch particles."
  override val preferredLightStyle: DemoStyle = EffectsStyle

  private var viewpoint by mutableStateOf(Viewpoint.Globe)
  private var streetStyle by mutableStateOf(StreetStyle.Night)
  private var iridescence by mutableStateOf(true)
  private var atmosphere by mutableStateOf(true)
  private var signal by mutableStateOf(true)
  private var trail by mutableStateOf(true)
  private var traffic by mutableStateOf(true)
  private var embers by mutableStateOf(true)
  private var aurora by mutableStateOf(true)
  private var speed by mutableFloatStateOf(1f)
  private var seconds by mutableStateOf(0.0)
  private var burst by mutableStateOf(Burst.Fireworks)
  private var burstPosition by mutableStateOf<Position?>(null)
  private var burstAge by mutableFloatStateOf(0f)

  override fun interactions(mapState: MapState) = MapInteractions {
    onClick { event ->
      burstPosition = event.position
      burstAge = 0f
      ClickResult.Consume
    }
  }

  override val destination
    get() = DemoDestination.ExactCamera(viewpoint.camera)

  override val pointerPin
    get() = DemoPointerPin(viewpoint.camera.center, destination)

  @Composable
  override fun styleOptions(base: StyleOptions, style: DemoStyle) =
    StyleOptions(base) {
      projection = MapProjectionMode.Globe.projection
      sky = Sky.None
      light = Light {
        color =
          const(if (streetStyle == StreetStyle.Night) Color(0xFFDADFFF) else Color(0xFFFFF7E6))
        intensity = const(0.46f)
        position = const(listOf(1.5f, 215f, 36f))
        shadowIntensity = const(0.32f)
      }
    }

  @Composable
  override fun MapContent(style: DemoStyle) {
    val bursting = burstPosition != null
    val paused = speed == 0f
    LaunchedEffect(paused, bursting) {
      if (paused && !bursting) return@LaunchedEffect
      var previous = withFrameMillis { it }
      while (true) {
        withFrameMillis { now ->
          val delta = (now - previous) / 1000.0
          previous = now
          seconds += delta * speed
          // A tap can still trigger a burst when the ambient motion is paused.
          if (bursting) {
            burstAge += delta.toFloat()
            if (burstAge >= 1.5f) burstPosition = null
          }
        }
      }
    }
    EffectsBasemap(streetStyle, iridescence, signal, seconds = { seconds.toFloat() }) {
      if (traffic) {
        Route.forEachIndexed { index, start ->
          MapEffectsLayer("effects-street-$index") {
            minZoom = 15f
            kind = const(MapEffectsKind.Traffic)
            origin = start
            target = Route[(index + 1) % Route.size]
            time = const(seconds.toFloat() + index * 1.7f)
          }
        }
      }
    }
    if (aurora) {
      MapEffectsLayer("effects-aurora") {
        kind = const(MapEffectsKind.Aurora)
        time = const(seconds.toFloat())
      }
    }
    if (trail) {
      MapEffectsLayer("effects-trail") {
        minZoom = 15f
        kind = const(MapEffectsKind.Trail)
        origin = trailPosition(seconds)
        target = trailPosition(seconds - 3.4)
        time = const(seconds.toFloat())
      }
    }
    if (embers) {
      MapEffectsLayer("effects-embers") {
        minZoom = 15f
        kind = const(MapEffectsKind.Embers)
        origin = Position(2.3499, 48.87564)
        time = const(seconds.toFloat())
      }
    }
    if (atmosphere) {
      MapEffectsLayer("effects-atmosphere") {
        maxZoom = 4f
        kind = const(MapEffectsKind.Atmosphere)
        time = const(seconds.toFloat())
      }
    }
    burstPosition?.let { position ->
      MapEffectsLayer("effects-burst") {
        kind = const(burst.kind)
        origin = position
        time = const(burstAge)
      }
    }
  }

  @Composable
  override fun PeekPanel(state: DemoAppState) {
    val scope = rememberCoroutineScope()
    SegmentedRow(
      options = Viewpoint.entries,
      selected = viewpoint,
      optionLabel = { it.name },
      onSelect = {
        viewpoint = it
        scope.launch {
          state.mapState.flyTo(destination, CameraAnimation.Fly { duration = 2200.milliseconds })
        }
      },
    )
  }

  @Composable
  override fun Panel(state: DemoAppState) {
    when (viewpoint) {
      Viewpoint.Globe -> {
        SwitchRow("Iridescent land", iridescence) { iridescence = it }
        SwitchRow("Atmosphere", atmosphere) { atmosphere = it }
        SwitchRow("Signal pulse", signal) { signal = it }
      }
      Viewpoint.Streets -> {
        SegmentedRow(
          label = "Basemap",
          options = StreetStyle.entries,
          selected = streetStyle,
          optionLabel = { it.name },
          onSelect = { streetStyle = it },
        )
        SwitchRow("Rainbow trail", trail) { trail = it }
        SwitchRow("Embers", embers) { embers = it }
        SwitchRow("Street traffic", traffic) { traffic = it }
      }
    }
    SwitchRow("Edge glow", aurora) { aurora = it }
    SliderRow(
      label = "Animation speed",
      value = speed,
      range = 0f..2f,
      valueLabel = { if (it == 0f) "Paused" else "${(it * 100).roundToInt()}%" },
      onChange = { speed = it },
    )
    SegmentedRow(
      label = "Tap effect",
      options = Burst.entries,
      selected = burst,
      optionLabel = { it.name },
      onSelect = { burst = it },
    )
  }
}
