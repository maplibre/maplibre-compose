package org.maplibre.compose.demoapp.demos

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import org.maplibre.compose.camera.CameraConstraints
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.camera.PitchLimit
import org.maplibre.compose.demoapp.Demo
import org.maplibre.compose.demoapp.DemoAppState
import org.maplibre.compose.demoapp.DemoDestination
import org.maplibre.compose.demoapp.DemoParameter
import org.maplibre.compose.demoapp.DemoPointerPin
import org.maplibre.compose.demoapp.DemoStyle
import org.maplibre.compose.demoapp.OpenFreeMap
import org.maplibre.compose.demoapp.Versatiles
import org.maplibre.compose.demoapp.design.ButtonRow
import org.maplibre.compose.demoapp.design.DropdownRow
import org.maplibre.compose.demoapp.design.SectionHeader
import org.maplibre.compose.demoapp.design.SegmentedRow
import org.maplibre.compose.demoapp.design.SliderRow
import org.maplibre.compose.demoapp.flyTo
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.expression.dsl.elevation
import org.maplibre.compose.expression.dsl.interpolate
import org.maplibre.compose.expression.dsl.linear
import org.maplibre.compose.expression.dsl.zoom
import org.maplibre.compose.expression.value.HillshadeMethod
import org.maplibre.compose.layer.Anchor
import org.maplibre.compose.layer.ColorReliefLayer
import org.maplibre.compose.layer.HillshadeLayer
import org.maplibre.compose.source.RasterDemTileSource
import org.maplibre.compose.style.Sky
import org.maplibre.compose.style.StyleOptions
import org.maplibre.compose.style.Terrain
import org.maplibre.spatialk.geojson.Position

object Terrain3dDemo : Demo {
  override val name = "3D terrain"
  override val description =
    "Mapterhorn elevation with 3D terrain, hillshade, color relief, and atmospheric sky."

  private const val MapterhornUri = "https://tiles.mapterhorn.com/tilejson.json"

  private val demSource = RasterDemTileSource(id = "mapterhorn-dem", uri = MapterhornUri)

  private enum class Basemap(val label: String, val style: DemoStyle?) {
    Liberty("Liberty", OpenFreeMap.Liberty),
    Satellite("Satellite", Versatiles.Satellite),
    Current("Current", null),
  }

  private enum class ReliefOverlay(val label: String) {
    Hillshade("Hillshade"),
    ColorRelief("Color relief"),
    None("None"),
  }

  private enum class Place(val label: String, val camera: CameraPosition) {
    Matterhorn(
      "Matterhorn, Alps",
      CameraPosition(
        center = Position(longitude = 7.6585, latitude = 45.9766),
        zoom = 12.5,
        bearing = 210.0,
        pitch = 70.0,
      ),
    ),
    GrandCanyon(
      "Grand Canyon",
      CameraPosition(
        center = Position(longitude = -112.1129, latitude = 36.1069),
        zoom = 12.2,
        bearing = 35.0,
        pitch = 68.0,
      ),
    ),
    MountRainier(
      "Mount Rainier",
      CameraPosition(
        center = Position(longitude = -121.7603, latitude = 46.8523),
        zoom = 11.8,
        bearing = 15.0,
        pitch = 66.0,
      ),
    ),
    MountFuji(
      "Mount Fuji",
      CameraPosition(
        center = Position(longitude = 138.7274, latitude = 35.3606),
        zoom = 11.8,
        bearing = 145.0,
        pitch = 65.0,
      ),
    ),
  }

  private var basemap by mutableStateOf(Basemap.Liberty)
  private var relief by mutableStateOf(ReliefOverlay.Hillshade)
  private var hillshadeMethod by mutableStateOf(HillshadeMethod.Standard)
  private var exaggeration by mutableFloatStateOf(1.3f)
  private var activePlace by mutableStateOf(Place.Matterhorn)

  override val parameters =
    listOf(
      DemoParameter.choice("basemap", ::basemap),
      DemoParameter.choice("relief", ::relief),
      DemoParameter.choice("hillshade-method", HillshadeMethod, ::hillshadeMethod),
      DemoParameter.Number("exaggeration", ::exaggeration),
    )

  override val preferredLightStyle: DemoStyle?
    get() = basemap.style

  override val preferredDarkStyle: DemoStyle?
    get() = basemap.style

  override val destination: DemoDestination
    get() = DemoDestination.ExactCamera(activePlace.camera)

  override val pointerPin: DemoPointerPin
    get() = DemoPointerPin(activePlace.camera.center, destination)

  override val cameraConstraints = CameraConstraints {
    maxPitch = PitchLimit.Curve {
      highZoom = 12.0
      highPitch = 80.0
    }
  }

  @Composable
  override fun styleOptions(base: StyleOptions, style: DemoStyle): StyleOptions =
    StyleOptions(base) {
      terrain =
        if (exaggeration > 0.01f)
          Terrain(demSource) { exaggeration = this@Terrain3dDemo.exaggeration }
        else Terrain.None
      if (style != Versatiles.Satellite) {
        sky = Sky {
          skyColor = const(if (style.isDark) Color(0xFF10203A) else Color(0xFF88C6FC))
          horizonColor = const(if (style.isDark) Color(0xFF283A52) else Color.White)
          fogColor = const(if (style.isDark) Color(0xFF1B2638) else Color.White)
          atmosphereBlend =
            interpolate(linear(), zoom(), 0 to const(1f), 5 to const(1f), 7 to const(0f))
        }
      }
    }

  @Composable
  override fun MapContent(style: DemoStyle) {
    when (relief) {
      ReliefOverlay.Hillshade -> {
        val selectedMethod = hillshadeMethod
        Anchor.Below({ it.id == "building" || it.type == "symbol" }) {
          HillshadeLayer(id = "terrain-hillshade", source = demSource) {
            method = const(selectedMethod)
            exaggeration = const(0.35f)
            shadowColor = const(Color(0xFF473B24))
          }
        }
      }
      ReliefOverlay.ColorRelief -> {
        Anchor.Below({ it.id == "building" || it.type == "symbol" }) {
          ColorReliefLayer(id = "terrain-color-relief", source = demSource) {
            color =
              interpolate(
                type = linear(),
                input = elevation(),
                0 to const(Color(0xFF2E7D32)),
                600 to const(Color(0xFF8BC34A)),
                1400 to const(Color(0xFFE6D690)),
                2200 to const(Color(0xFFA1887F)),
                3200 to const(Color(0xFF795548)),
                4000 to const(Color.White),
              )
            opacity = const(0.55f)
          }
        }
      }
      ReliefOverlay.None -> Unit
    }
  }

  @Composable
  override fun PeekPanel(state: DemoAppState) {
    SegmentedRow(
      options = Basemap.entries,
      selected = basemap,
      optionLabel = { it.label },
      onSelect = { selected ->
        basemap = selected
        if (selected == Basemap.Satellite && relief == ReliefOverlay.Hillshade) {
          relief = ReliefOverlay.None
        } else if (selected != Basemap.Satellite && relief == ReliefOverlay.None) {
          relief = ReliefOverlay.Hillshade
        }
      },
    )
  }

  @Composable
  override fun Panel(state: DemoAppState) {
    val scope = rememberCoroutineScope()
    SliderRow(
      label = "Exaggeration",
      value = exaggeration,
      range = 0f..2.5f,
      valueLabel = {
        if (it <= 0.01f) "Flat" else "${(it * 10f).roundToInt() / 10f}×"
      },
      onChange = { exaggeration = it },
    )
    SegmentedRow(
      label = "Relief overlay",
      options = ReliefOverlay.entries,
      selected = relief,
      optionLabel = { it.label },
      onSelect = { relief = it },
    )
    if (relief == ReliefOverlay.Hillshade) {
      DropdownRow(
        label = "Hillshade method",
        options = HillshadeMethod.entries,
        selected = hillshadeMethod,
        optionLabel = { it.value.replaceFirstChar(Char::uppercaseChar) },
        onSelect = { hillshadeMethod = it },
      )
    }
    SectionHeader("Destinations")
    for (place in Place.entries) {
      ButtonRow(place.label) {
        activePlace = place
        scope.launch {
          state.mapState.flyTo(
            DemoDestination.ExactCamera(place.camera),
            state.settings.flightAnimation,
          )
        }
      }
    }
  }
}
