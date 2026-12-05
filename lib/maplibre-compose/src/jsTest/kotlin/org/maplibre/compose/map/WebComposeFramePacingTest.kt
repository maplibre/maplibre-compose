package org.maplibre.compose.map

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.ComposeViewport
import kotlin.js.Date
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.maplibre.compose.camera.CameraAnimation
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.testing.MapTestResult
import org.maplibre.compose.testing.runMapTest
import org.maplibre.compose.testing.yieldToBrowser
import org.w3c.dom.HTMLElement

@OptIn(ExperimentalComposeUiApi::class)
class WebComposeFramePacingTest {
  /**
   * A map in Compose draws an animation on every display frame. The render session needs a turn of
   * its own between a frame demand and the frame, so a frame demanded only in the display frame's
   * pass would land in the next one, and the map would draw in every other display frame.
   */
  @Test
  fun an_animating_map_draws_on_every_display_frame(): MapTestResult = runMapTest {
    val runtime = createMapRuntime()
    val state = runtime.createMapState(BaseStyle.Json(TiledStyle))
    val container =
      (document.createElement("div") as HTMLElement).apply {
        style.width = "128px"
        style.height = "96px"
      }
    document.body!!.appendChild(container)
    var mapFrames = 0
    val counting = launch { state.events.collect { if (it is MapEvent.FrameRendered) mapFrames++ } }
    try {
      ComposeViewport(container) { MaplibreMap(state = state) }
      val start = Date.now()
      while (state.style.loadState != StyleLoadState.Ready || mapFrames == 0) {
        check(Date.now() - start < 15_000) { "The map drew no frame" }
        yieldToBrowser()
      }
      val animation = launch {
        state.animateCamera(
          CameraPosition(zoom = 6.0).toCameraUpdate(),
          CameraAnimation.Fly { duration = 5.seconds },
        )
      }
      repeat(10) { awaitDisplayFrame() }
      val before = mapFrames
      val displayFrames = 60
      repeat(displayFrames) { awaitDisplayFrame() }
      val drawn = mapFrames - before
      animation.cancel()
      assertTrue(
        drawn >= displayFrames * 3 / 4,
        "drew $drawn map frames in $displayFrames display frames",
      )
    } finally {
      counting.cancel()
      container.remove()
      state.close()
      runtime.close()
      runtime.awaitClosed()
    }
  }
}

private suspend fun awaitDisplayFrame() = suspendCancellableCoroutine { continuation ->
  window.requestAnimationFrame { continuation.resumeWith(Result.success(Unit)) }
}

/** A tiled GeoJSON fill over a background, so frames go through the session's tile work. */
private const val TiledStyle =
  """{"version":8,"sources":{"shape":{"type":"geojson","data":{"type":"Polygon","coordinates":[[[-40,-20],[40,-20],[40,20],[-40,20],[-40,-20]]]}}},"layers":[{"id":"bg","type":"background","paint":{"background-color":"red"}},{"id":"fill","type":"fill","source":"shape","paint":{"fill-color":"blue"}}]}"""
