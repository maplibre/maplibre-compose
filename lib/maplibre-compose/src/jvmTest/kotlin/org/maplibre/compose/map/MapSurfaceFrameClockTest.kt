package org.maplibre.compose.map

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.layout
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import org.maplibre.compose.map.internal.ComposeMapSurface
import org.maplibre.compose.map.internal.MapExtent
import org.maplibre.compose.map.internal.mapSurface

@OptIn(ExperimentalTestApi::class)
class MapSurfaceFrameClockTest {
  @Test
  fun frames_prepared_on_the_frame_clock_reach_overlay_placement_without_measuring_the_map() =
    runComposeUiTest {
      val surface = FrameClockSurface()
      var mapMeasures = 0
      val overlayPlacements = mutableListOf<Int>()
      setContent {
        Box {
          Box(
            Modifier.size(10.dp)
              .layout { measurable, constraints ->
                mapMeasures++
                val placeable = measurable.measure(constraints)
                layout(placeable.width, placeable.height) { placeable.place(0, 0) }
              }
              .mapSurface(surface, presentFrames = true),
          )
          Box(
            Modifier.size(1.dp).layout { measurable, constraints ->
              val placeable = measurable.measure(constraints)
              layout(placeable.width, placeable.height) {
                overlayPlacements += surface.presented.intValue
                placeable.place(0, 0)
              }
            },
          )
        }
      }
      waitForIdle()
      val measuresAfterLayout = mapMeasures
      val drawsAfterLayout = surface.draws
      val preparedAfterLayout = surface.prepared

      // Requests in one frame prepare one frame, and a request after the map idles wakes it.
      for (requests in listOf(1, 3, 2)) {
        runOnIdle { repeat(requests) { surface.requestFrame() } }
        waitForIdle()
        assertEquals(surface.prepared, overlayPlacements.last())
      }

      assertEquals(preparedAfterLayout + 3, surface.prepared)
      assertEquals(measuresAfterLayout, mapMeasures)
      assertEquals(drawsAfterLayout + 3, surface.draws)
    }

  /** A surface that, like the browser's, renders in the display frame callback. */
  private class FrameClockSurface : ComposeMapSurface {
    override val maximumFps: Int? = null
    override val preparesOnFrame = true

    var requestFrame: () -> Unit = {}
      private set

    /** The frames that [prepare] completed. */
    var prepared = 0
      private set

    /** The frame that [present] last selected, as overlays read it. */
    val presented = mutableIntStateOf(0)

    var draws = 0
      private set

    override fun attach(requestFrame: () -> Unit) {
      this.requestFrame = requestFrame
      requestFrame()
    }

    override fun detach() {
      requestFrame = {}
    }

    override fun setPresentFrames(value: Boolean) = Unit

    override fun prepare(extent: MapExtent): Boolean {
      prepared++
      return true
    }

    override fun present(extent: MapExtent) {
      if (presented.intValue != prepared) presented.intValue = prepared
    }

    override fun draw(scope: DrawScope) {
      draws++
    }

    override fun close() = Unit
  }
}
