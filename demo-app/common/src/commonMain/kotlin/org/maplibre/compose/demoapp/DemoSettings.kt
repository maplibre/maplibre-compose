package org.maplibre.compose.demoapp

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds
import org.maplibre.compose.ExperimentalMaplibreComposeApi
import org.maplibre.compose.camera.CameraAnimation
import org.maplibre.compose.demoapp.design.DropdownRow
import org.maplibre.compose.demoapp.design.SectionHeader
import org.maplibre.compose.expression.value.ProjectionType
import org.maplibre.compose.interaction.GestureOptions
import org.maplibre.compose.map.MapUiOptions
import org.maplibre.compose.map.RenderOptions
import org.maplibre.compose.map.TileLodOptions
import org.maplibre.compose.style.Projection
import org.maplibre.compose.style.StyleOptions

/**
 * Which of the two chosen map styles applies: the system's light or dark choice, or a forced light
 * or dark style.
 */
enum class MapStyleMode(val displayName: String) {
  System("Auto"),
  Light("Light"),
  Dark("Dark");

  val isDark: Boolean
    @Composable
    get() =
      when (this) {
        System -> isSystemInDarkTheme()
        Light -> false
        Dark -> true
      }

  val next: MapStyleMode
    get() =
      when (this) {
        System -> Light
        Light -> Dark
        Dark -> System
      }
}

/** How geographic demo styles are projected. */
enum class MapProjectionMode(val displayName: String) {
  Globe("Globe"),
  Flat("Flat"),
  Style("Style");

  @OptIn(ExperimentalMaplibreComposeApi::class)
  val projection: Projection?
    get() =
      when (this) {
        Globe -> Projection(ProjectionType.Globe)
        Flat -> Projection(ProjectionType.Mercator)
        Style -> null
      }
}

/** Material You on Android or a palette based on the MapLibre brand color. */
enum class PaletteMode {
  System,
  Tonal,
  Neutral,
  Vibrant,
  Expressive,
}

/** The palette choices this platform shows in settings. */
expect val paletteModeOptions: List<PaletteMode>

/** The first choice in [paletteModeOptions]: System on Android, Tonal elsewhere. */
val defaultPaletteMode: PaletteMode
  get() = paletteModeOptions.first()

/** How the camera travels to a demo, a pointer pin, or a followed location. */
enum class FlightStyle(val title: String) {
  Fly("Fly"),
  Ease("Ease"),
}

/**
 * App-wide diagnostics and toggles, available regardless of which demo is open.
 * [launchRenderOptions] are the render options the launcher chose, which benchmarks start from too.
 */
@Stable
class DemoSettings(val launchRenderOptions: RenderOptions = RenderOptions.Standard) {
  var mapStyleMode by mutableStateOf(MapStyleMode.System)
  var projectionMode by mutableStateOf(MapProjectionMode.Globe)
  var paletteMode by mutableStateOf(defaultPaletteMode)
  var renderOptions by mutableStateOf(launchRenderOptions)
  var uiOptions by mutableStateOf(MapUiOptions.Standard)
  var showFpsOverlay by mutableStateOf(false)
  var showCameraOverlay by mutableStateOf(false)
  var showPointerPinDiagnostics by mutableStateOf(false)
  var useMaterial3Controls by mutableStateOf(true)
  var showZoomButtons by mutableStateOf(true)

  var panEnabled by mutableStateOf(true)
  var rotateEnabled by mutableStateOf(true)
  var pitchEnabled by mutableStateOf(true)

  var flightStyle by mutableStateOf(FlightStyle.Fly)
  var paceFlightBySpeed by mutableStateOf(false)
  var flightDurationMillis by mutableStateOf(2000f)
  var flightSpeed by mutableStateOf(CameraAnimation.Fly.DefaultSpeed.toFloat())

  /** The style-root overrides from the projection setting. A demo edits these for its own needs. */
  val styleOptions: StyleOptions
    get() = StyleOptions { projection = projectionMode.projection }

  /** The camera movements the gesture settings allow. A demo edits these for its own needs. */
  val gestureOptions: GestureOptions
    get() = GestureOptions {
      pan { enabled = panEnabled }
      rotate { enabled = rotateEnabled }
      pitch { enabled = pitchEnabled }
    }

  val flightAnimation: CameraAnimation
    get() =
      when (flightStyle) {
        FlightStyle.Ease ->
          CameraAnimation.Ease { duration = flightDurationMillis.roundToInt().milliseconds }
        FlightStyle.Fly ->
          CameraAnimation.Fly {
            duration =
              if (paceFlightBySpeed) null else flightDurationMillis.roundToInt().milliseconds
            speed = flightSpeed.toDouble()
          }
      }
}

@Composable
fun rememberDemoSettings(launchRenderOptions: RenderOptions = RenderOptions.Standard) = remember {
  DemoSettings(launchRenderOptions)
}

/** Settings for the platform's debug flags, frame rate cap, and render mode. */
@Composable expect fun RenderSettingsItems(settings: DemoSettings)

@Composable
fun TileLodSettingsItems(settings: DemoSettings) {
  SectionHeader("Tile level of detail")
  DropdownRow(
    label = "When the camera is pitched",
    options =
      listOf(TileLodOptions.Standard, TileLodOptions.Performance, TileLodOptions.HighDetail),
    selected = settings.renderOptions.tileLod,
    optionLabel = {
      when (it) {
        TileLodOptions.Standard -> "Standard"
        TileLodOptions.Performance -> "Fewer tiles"
        TileLodOptions.HighDetail -> "More detail"
        else -> "Custom"
      }
    },
    onSelect = { lod ->
      settings.renderOptions = RenderOptions(settings.renderOptions) { tileLod = lod }
    },
  )
}
