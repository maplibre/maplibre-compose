package org.maplibre.compose.demoapp

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.UiComposable
import org.maplibre.compose.MaplibreComposable
import org.maplibre.compose.camera.CameraConstraints
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.demoapp.demos.CastelloPlanDemo
import org.maplibre.compose.demoapp.demos.DataVizDemo
import org.maplibre.compose.demoapp.demos.IridescentGlobeDemo
import org.maplibre.compose.demoapp.demos.LiveTrackingDemo
import org.maplibre.compose.demoapp.demos.MagnifyingLensDemo
import org.maplibre.compose.demoapp.demos.Manhattan3dDemo
import org.maplibre.compose.demoapp.demos.MaterialStyleDemo
import org.maplibre.compose.demoapp.demos.OverlayAlignmentDemo
import org.maplibre.compose.demoapp.demos.Terrain3dDemo
import org.maplibre.compose.demoapp.demos.TransitNetworkDemo
import org.maplibre.compose.demoapp.demos.editablemarkers.EditableMarkersDemo
import org.maplibre.compose.demoapp.demos.featureediting.FeatureEditingDemo
import org.maplibre.compose.demoapp.demos.landmarks.LandmarksDemo
import org.maplibre.compose.demoapp.demos.roofeditor.RoofEditorDemo
import org.maplibre.compose.demoapp.demos.snapshotter.MapSnapshotterDemo
import org.maplibre.compose.interaction.GestureOptions
import org.maplibre.compose.interaction.MapInteractions
import org.maplibre.compose.map.MapState
import org.maplibre.compose.map.MapUiOptions
import org.maplibre.compose.overlay.MapOverlayScope
import org.maplibre.compose.style.StyleOptions
import org.maplibre.spatialk.geojson.BoundingBox
import org.maplibre.spatialk.geojson.Position

/**
 * Selecting a demo composes [MapContent] into the shared map and [Overlay] on top of the map. The
 * camera moves to [destination]. Each demo owns its state internally.
 */
interface Demo {
  val name: String
  val description: String
  val destination: DemoDestination

  /** The launch route segment that opens this demo: [name] in lowercase with hyphens. */
  val id: String
    get() = name.lowercase().replace(' ', '-')

  /**
   * Replaces the user's chosen light style while this demo is selected. See [DemoStyle].
   *
   * Override only when the demo requires the style's data, fonts, or colors. Otherwise, use the
   * user's chosen style.
   */
  val preferredLightStyle: DemoStyle?
    get() = null

  /** The preferred dark style. Defaults to the light style for demos with a fixed basemap. */
  val preferredDarkStyle: DemoStyle?
    get() = preferredLightStyle

  /** An optional map pin that restores a useful view of the demo. */
  val pointerPin: DemoPointerPin?
    get() = null

  /** Camera zoom, pitch, and bounds limits while this demo is selected. */
  val cameraConstraints: CameraConstraints
    get() = CameraConstraints.Standard

  /** Gesture permissions and tuning while this demo is selected, edited from [settings]. */
  fun gestureOptions(settings: GestureOptions): GestureOptions = settings

  /** Click and gesture-start callbacks while this demo is selected. */
  fun interactions(mapState: MapState): MapInteractions = MapInteractions.None

  /** Input and presentation modifiers applied to the shared map while this demo is selected. */
  @UiComposable @Composable fun mapModifier(mapState: MapState): Modifier = Modifier

  /** Compose UI input bindings while this demo is selected, edited from the app [settings]. */
  fun uiOptions(settings: MapUiOptions): MapUiOptions = settings

  /** Style root overrides (terrain, sky, light, projection) while this demo is selected. */
  @Composable fun styleOptions(base: StyleOptions, style: DemoStyle): StyleOptions = base

  /** Map layers using the active [style], including its label font stack. */
  @MaplibreComposable @Composable fun MapContent(style: DemoStyle) {}

  /** The state that capture scripts can set, usually the demo's panel controls. */
  val parameters: List<DemoParameter>
    get() = emptyList()

  /**
   * Loads the data that [MapContent] would fetch in an effect. A snapshot capture composes
   * [MapContent] without waiting for its effects, so the capture tool calls this first.
   */
  suspend fun prepareCapture() {}

  /**
   * Compose UI drawn over the map while this demo is selected. [state] exposes the shell's
   * settings, style, and camera. Place [controls] in the layout so shared controls have room.
   *
   * [org.maplibre.compose.overlay.MapOverlayScope.placedAt] pins a child to a geographic position.
   */
  @UiComposable
  @Composable
  fun MapOverlayScope.Overlay(state: DemoAppState, controls: DemoMapControls) {
    DefaultMapControls(controls)
  }

  /**
   * The demo's primary control, one row directly under the panel's title. On compact windows the
   * sheet peek shows this row beside the map. [state] exposes the shell's settings, style, and
   * camera.
   */
  @UiComposable @Composable fun PeekPanel(state: DemoAppState) {}

  /**
   * The rest of the demo's controls, below [PeekPanel] in the scrolling part of the panel. [state]
   * exposes the shell's settings, style, and camera.
   */
  @UiComposable @Composable fun Panel(state: DemoAppState) {}
}

/** The camera movement that occurs when a demo is selected or its pointer pin is pressed. */
sealed interface DemoDestination {
  /** Fits a geographic region inside the camera viewport. */
  data class FitBounds(val bounds: BoundingBox) : DemoDestination

  /** Moves to a complete camera position without deriving a zoom level from geographic bounds. */
  data class ExactCamera(val position: CameraPosition) : DemoDestination

  /** Preserves the current camera until the demo moves it from live data or user input. */
  data object None : DemoDestination
}

/** A point shown on the map and the camera movement that its button restores. */
data class DemoPointerPin(val target: Position, val destination: DemoDestination)

internal val BoundingBox.center: Position
  get() {
    val centerLongitude = (west + if (east < west) east + 360.0 else east) / 2
    return Position(
      longitude = if (centerLongitude > 180.0) centerLongitude - 360.0 else centerLongitude,
      latitude = (south + north) / 2,
    )
  }

/** Demos appear in the shell in this order. */
val allDemos: List<Demo> =
  listOf(
    LandmarksDemo,
    IridescentGlobeDemo,
    Terrain3dDemo,
    RoofEditorDemo,
    Manhattan3dDemo,
    CastelloPlanDemo,
    DataVizDemo,
    LiveTrackingDemo,
    EditableMarkersDemo,
    FeatureEditingDemo,
    MagnifyingLensDemo,
    MapSnapshotterDemo,
    TransitNetworkDemo,
    MaterialStyleDemo,
    OverlayAlignmentDemo,
  )
