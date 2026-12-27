package org.maplibre.compose.map

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.ComposeViewport
import kotlin.js.Date
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.browser.document
import kotlinx.browser.window
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.layer.BackgroundLayer
import org.maplibre.compose.layer.FillLayer
import org.maplibre.compose.source.GeoJsonData
import org.maplibre.compose.source.rememberGeoJsonSource
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.testing.MapTestResult
import org.maplibre.compose.testing.runMapTest
import org.maplibre.compose.testing.yieldToBrowser
import org.w3c.dom.HTMLCanvasElement
import org.w3c.dom.HTMLElement
import org.w3c.dom.events.Event

/** What a map composed with [MaplibreMap] shows in Compose's own canvas. */
@OptIn(ExperimentalComposeUiApi::class)
class WebComposeMapDisplayTest {
  @Test
  fun the_map_stays_visible_and_at_scale_under_its_overlay_during_resize(): MapTestResult =
    runMapTest {
      val restoreGetContext = preserveWebGlDrawingBuffers()
      val runtime = createMapRuntime()
      val state =
        runtime.createMapState(BaseStyle.Empty, cameraPosition = CameraPosition(zoom = 1.0)) {
          BackgroundLayer("background") {
            color = const(Color.Red)
          }
          val northEast = rememberGeoJsonSource(GeoJsonData.JsonString(NorthEast))
          FillLayer("north-east", northEast) {
            color = const(Color.Green)
          }
        }
      val container =
        (document.createElement("div") as HTMLElement).apply {
          style.width = "128px"
          style.height = "96px"
        }
      document.body!!.appendChild(container)
      try {
        var inset by mutableIntStateOf(0)
        ComposeViewport(container) {
          MaplibreMap(modifier = Modifier.padding(horizontal = inset.dp), state = state) {
            Box(Modifier.align(Alignment.TopStart).size(16.dp).background(Color.Blue))
          }
        }
        val canvas = awaitWebGlCanvas(container)
        awaitDisplay(canvas, width = 128, height = 96)

        // Symmetric insets keep the camera center fixed. Stretching a retained frame would
        // move the red/green boundary towards or away from it.
        val scale = canvas.width / 128.0
        fun nearEdge(offset: Int) =
          readCanvasPixel(
            canvas,
            canvas.width / 2 + ((NorthEastEdge + offset) * scale).toInt(),
            canvas.height * 3 / 4,
          )
        for (padding in listOf(16, 12, 8, 4, 0, 4, 8, 12, 16)) {
          inset = padding
          yieldToBrowser()
          assertTrue(nearEdge(-3).isMostly(red = true))
          assertTrue(nearEdge(3).isMostly(green = true))
        }
        inset = 0
        container.style.width = "200px"
        container.style.height = "120px"
        window.dispatchEvent(Event("resize"))
        awaitDisplay(canvas, width = 200, height = 120)
      } finally {
        container.remove()
        state.close()
        runtime.close()
        runtime.awaitClosed()
        restoreGetContext()
      }
    }
}

/**
 * Waits until [canvas] shows the overlay, the green north-east, and the red background at its full
 * size, with the north-east's west edge at [NorthEastEdge] east of the center. A frame drawn at
 * another size and stretched to this one puts that edge elsewhere.
 */
private suspend fun awaitDisplay(canvas: HTMLCanvasElement, width: Int, height: Int) {
  val start = Date.now()
  var last = ""
  while (true) {
    val scale = canvas.width / width.toDouble()
    fun at(x: Int, y: Int) =
      readCanvasPixel(canvas, (x * scale).toInt(), canvas.height - 1 - (y * scale).toInt())
    val overlay = at(8, 8)
    val westOfEdge = at(width / 2 + NorthEastEdge - 8, 8)
    val eastOfEdge = at(width / 2 + NorthEastEdge + 8, 8)
    val south = at(width - 8, height - 8)
    if (
      canvas.width == (width * window.devicePixelRatio).toInt() &&
        overlay.isMostly(blue = true) &&
        westOfEdge.isMostly(red = true) &&
        eastOfEdge.isMostly(green = true) &&
        south.isMostly(red = true)
    ) {
      return
    }
    last =
      "canvas ${canvas.width}x${canvas.height}, overlay $overlay, west of edge $westOfEdge, " +
        "east of edge $eastOfEdge, south $south"
    check(Date.now() - start < 15_000) { "Timed out waiting for a ${width}x$height map: $last" }
    yieldToBrowser()
  }
}

private fun List<Int>.isMostly(
  red: Boolean = false,
  green: Boolean = false,
  blue: Boolean = false,
) = (this[0] > 200) == red && (this[1] > 200) == green && (this[2] > 200) == blue

/** Waits for the WebGL canvas that Compose created in [container], inside a shadow root. */
private suspend fun awaitWebGlCanvas(container: HTMLElement): HTMLCanvasElement {
  val start = Date.now()
  while (true) {
    findWebGlCanvas(container)?.let {
      return it
    }
    check(Date.now() - start < 15_000) { "Compose created no WebGL canvas" }
    yieldToBrowser()
  }
}

private fun findWebGlCanvas(container: HTMLElement): HTMLCanvasElement? =
  js(
    """{
      const canvases = globalThis.webGlTestCanvases || [];
      for (let i = 0; i < canvases.length; i++) {
        const c = canvases[i];
        const host = c.getRootNode().host;
        if (container.contains(c) || (host && container.contains(host))) return c;
      }
      return null;
    }""",
  )

private fun readCanvasPixel(canvas: HTMLCanvasElement, x: Int, y: Int): List<Int> =
  readCanvasPixelArray(canvas, x, y).toList()

private fun readCanvasPixelArray(canvas: HTMLCanvasElement, x: Int, y: Int): Array<Int> =
  js(
    """{
      const gl = canvas.getContext('webgl2');
      const pixels = new Uint8Array(4);
      gl.readPixels(x, y, 1, 1, gl.RGBA, gl.UNSIGNED_BYTE, pixels);
      return Array.from(pixels);
    }""",
  )

/**
 * Makes WebGL contexts created from now on keep their drawing buffer after compositing, so a test
 * can read what the page showed, and records their canvases. Returns a function that restores the
 * browser's own `getContext`.
 */
private fun preserveWebGlDrawingBuffers(): () -> Unit =
  js(
    """{
      const proto = HTMLCanvasElement.prototype;
      const original = proto.getContext;
      globalThis.webGlTestCanvases = [];
      proto.getContext = function (type, attributes) {
        if (type === 'webgl2' || type === 'webgl') {
          attributes = Object.assign({}, attributes, { preserveDrawingBuffer: true });
          globalThis.webGlTestCanvases.push(this);
        }
        return original.call(this, type, attributes);
      };
      return function () {
        proto.getContext = original;
        delete globalThis.webGlTestCanvases;
      };
    }""",
  )

/**
 * The north-east's west edge, in dp east of the center at zoom 1, where the world is 1024 dp wide.
 */
private const val NorthEastEdge = 40

/** North of the equator and east of 14.0625°E, which is [NorthEastEdge] at zoom 1. */
private const val NorthEast =
  """{"type":"Polygon","coordinates":[[[14.0625,0],[179,0],[179,85],[14.0625,85],[14.0625,0]]]}"""
