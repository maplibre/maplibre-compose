package org.maplibre.compose.demoapp

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.UiComposable
import kotlinx.coroutines.flow.first
import org.maplibre.compose.ExperimentalMaplibreComposeApi
import org.maplibre.compose.benchmark.BenchmarkScenario
import org.maplibre.compose.benchmark.allBenchmarkScenarios
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.demoapp.plugin.DemoMapPlugin
import org.maplibre.compose.extraplugins.ExtraPlugins
import org.maplibre.compose.location.LocationPuckPlugin
import org.maplibre.compose.location.rememberLocationState
import org.maplibre.compose.map.DefaultMapRuntime
import org.maplibre.compose.map.MapRuntime
import org.maplibre.compose.map.MapState
import org.maplibre.compose.map.RenderOptions
import org.maplibre.compose.map.rememberMapState
import org.maplibre.compose.style.BaseStyle
import org.maplibre.spatialk.geojson.Position

/** New York City, zoomed out before selecting a demo. */
private val StartPosition =
  CameraPosition(center = Position(longitude = -74.006, latitude = 40.7128), zoom = 9.5)

/** Whether the shell is showing the shared demo map or the isolated benchmark map. */
enum class DemoShell {
  Demos,
  Benchmarks,
}

/** The state the shell owns: the shared map, the selection, and the settings. */
@Stable
class DemoAppState
internal constructor(
  val mapRuntime: MapRuntime,
  val mapState: MapState,
  val settings: DemoSettings,
  internal val location: DemoLocationUi,
  val frameRateState: FrameRateState,
  private val mapConfiguration: DemoMapConfiguration,
) {
  /** The demo shown on the map. */
  var selectedDemo: Demo?
    get() = mapConfiguration.selectedDemo
    set(value) {
      mapConfiguration.selectedDemo = value
    }

  /**
   * Selects [demo] and flies the camera to its destination. [dark] is the resolved map style mode,
   * so the flight can wait for the demo's matching base style to load. [reveal] runs after the
   * selection and before the flight, so a shell can uncover the map and let the settled viewport
   * insets reach the camera first. [fly] false keeps the current camera.
   */
  suspend fun openDemo(
    demo: Demo,
    dark: Boolean,
    fly: Boolean = true,
    reveal: suspend () -> Unit = {},
  ) {
    val newBase =
      mapConfiguration.appliedStyle(dark, demo).base.takeIf { it != mapState.style.baseStyle }
    val styleLoadsSeen = lastStyleLoad.count
    selectedDemo = demo
    shell = DemoShell.Demos
    reveal()
    if (!fly) return
    if (newBase != null) awaitStyleLoad(seen = styleLoadsSeen, base = newBase)
    mapState.flyTo(demo.destination, settings.flightAnimation)
  }

  /** The style applied when [MapStyleMode] resolves to light. */
  var chosenLightStyle: DemoStyle
    get() = mapConfiguration.chosenLightStyle
    set(value) {
      mapConfiguration.chosenLightStyle = value
    }

  /** The style applied when [MapStyleMode] resolves to dark. */
  var chosenDarkStyle: DemoStyle
    get() = mapConfiguration.chosenDarkStyle
    set(value) {
      mapConfiguration.chosenDarkStyle = value
    }

  /**
   * The style applied to the map: the selected demo's if it provides one, else the chosen style for
   * the current [MapStyleMode].
   */
  val appliedStyle: DemoStyle
    @Composable get() = mapConfiguration.appliedStyle(settings.mapStyleMode.isDark)

  var shell by mutableStateOf(DemoShell.Demos)

  var selectedScenario by mutableStateOf<BenchmarkScenario>(allBenchmarkScenarios.first())
  val benchmark = BenchmarkUiState()

  /** The most recent base style load to finish or fail. Read its count before a reload. */
  internal var lastStyleLoad by mutableStateOf(StyleLoad(count = 0, base = null))
    private set

  internal fun noteStyleLoad(base: BaseStyle) {
    lastStyleLoad = StyleLoad(lastStyleLoad.count + 1, base)
  }

  /**
   * Suspends until a load of [base] completes beyond the count captured in [seen]. The base match
   * keeps a stale in-flight load from releasing a newer selection's wait.
   */
  internal suspend fun awaitStyleLoad(seen: Int, base: BaseStyle) {
    snapshotFlow { lastStyleLoad }.first { it.count > seen && it.base == base }
  }
}

@Stable
internal class DemoMapConfiguration {
  var selectedDemo by mutableStateOf<Demo?>(null)
  var chosenLightStyle by mutableStateOf<DemoStyle>(Protomaps.Light)
  var chosenDarkStyle by mutableStateOf<DemoStyle>(Protomaps.Dark)

  fun appliedStyle(dark: Boolean, demo: Demo? = selectedDemo): DemoStyle =
    if (dark) demo?.preferredDarkStyle ?: chosenDarkStyle
    else demo?.preferredLightStyle ?: chosenLightStyle
}

internal data class StyleLoad(val count: Int, val base: BaseStyle?)

// Prevent the map-content lambda from making callers infer a map composition target.
// The Nucleus window host needs a UI target.
private var defaultRuntimeConfigured = false

/**
 * Configures [DefaultMapRuntime] once before any demo entry point (phone UI, CarPlay, benchmarks)
 * reads [DefaultMapRuntime.instance].
 */
@OptIn(ExperimentalMaplibreComposeApi::class)
internal fun ensureDemoMapRuntimeConfigured() {
  if (defaultRuntimeConfigured) return
  defaultRuntimeConfigured = true
  DefaultMapRuntime.configure {
    plugins += LocationPuckPlugin
    plugins += ExtraPlugins
    plugins += DemoMapPlugin
    // The image effects demo draws layers into offscreen targets.
    experimentalStyle = true
    fallbackFontFaces = demoFallbackFontFaces()
  }
}

internal fun demoMapRuntime(): MapRuntime {
  ensureDemoMapRuntimeConfigured()
  return DefaultMapRuntime.instance
}

@UiComposable
@Composable
/**
 * [initialCameraPosition] null starts over New York City. [launchRenderOptions] are the render
 * options the map and benchmarks start with.
 */
fun rememberDemoAppState(
  initialCameraPosition: CameraPosition? = null,
  launchRenderOptions: RenderOptions = RenderOptions.Standard,
): DemoAppState {
  val mapRuntime = demoMapRuntime()
  val settings = rememberDemoSettings(launchRenderOptions)
  val location = remember { DemoLocationUi() }
  val engine = location.engine
  val locationProvider = engine.rememberLocationProvider()
  val locationState =
    rememberLocationState(
      provider = locationProvider,
      headingProvider = engine.rememberHeadingProvider(),
      enabled = location.isTracking,
    )
  DisposableEffect(locationState, locationProvider) {
    location.locationState = locationState
    location.backendId = locationProvider.backendId
    onDispose {
      if (location.locationState === locationState) {
        location.locationState = null
        location.backendId = null
      }
    }
  }
  val mapConfiguration = remember { DemoMapConfiguration() }
  val appliedStyle = mapConfiguration.appliedStyle(settings.mapStyleMode.isDark)
  val baseStyleOptions = settings.styleOptions
  val appliedStyleOptions =
    mapConfiguration.selectedDemo?.let { demo ->
      key(demo) { demo.styleOptions(baseStyleOptions, appliedStyle) }
    } ?: baseStyleOptions
  val mapState =
    rememberMapState(
      runtime = mapRuntime,
      baseStyle = appliedStyle.base,
      styleOptions = appliedStyleOptions,
      initialCameraPosition = initialCameraPosition ?: StartPosition,
    ) {
      mapConfiguration.selectedDemo?.let { demo -> key(demo) { demo.MapContent(appliedStyle) } }
      DemoLocationMapContent(
        location,
        locationState,
        settings.flightAnimation,
      )
    }
  val frameRateState = remember { FrameRateState() }
  return remember {
    DemoAppState(mapRuntime, mapState, settings, location, frameRateState, mapConfiguration)
  }
}
