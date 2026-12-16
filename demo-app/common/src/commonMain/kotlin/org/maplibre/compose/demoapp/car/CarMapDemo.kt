package org.maplibre.compose.demoapp.car

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.demoapp.Protomaps
import org.maplibre.compose.map.MapRuntime
import org.maplibre.spatialk.geojson.Position

/** Map content and camera behavior shared by the native car hosts. */
class CarMapDemo(runtime: MapRuntime, private val scope: CoroutineScope, initialDark: Boolean) :
  AutoCloseable {
  private var cameraAnimation: Job? = null
  private val initialCamera = CameraPosition(center = Position(-74.006, 40.7128), zoom = 12.0)
  val state =
    runtime.createMapState(baseStyle = mapStyle(initialDark).base, cameraPosition = initialCamera)

  fun updateDarkMode(dark: Boolean) {
    checkNotNull(state.style.asMutable).baseStyle = mapStyle(dark).base
  }

  fun stop() {
    cameraAnimation?.cancel()
  }

  override fun close() {
    stop()
    state.close()
  }

  fun recenter() {
    stop()
    cameraAnimation = scope.launch { state.animateCamera(initialCamera.toCameraUpdate()) }
  }

  fun zoom(levels: Int) {
    state.zoomBy(levels.toDouble())
  }

  private fun mapStyle(dark: Boolean): Protomaps = if (dark) Protomaps.Dark else Protomaps.Light
}
