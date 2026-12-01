package org.maplibre.compose.gljs

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.maplibre.compose.map.MapExtent

@OptIn(ExperimentalTestApi::class)
class BrowserMapSurfaceTest {
  @Test
  fun frames_prepare_before_overlay_placement_and_idle_draws_do_not_render() = runBrowserMapTest {
    val revision = mutableIntStateOf(0)
    val size = mutableStateOf(128.dp)
    val color = mutableStateOf(Color.Red)
    var placedRevision = -1
    var renderedExtent = MapExtent.Empty
    var closed = false
    lateinit var host: GlJsSurfaceSession
    val renderer =
      object : GlJsMapRenderer {
        override fun onSurfaceAvailable(surface: GlJsSurfaceSession) {
          host = surface
        }

        override fun onSurfaceLost(surface: GlJsSurfaceSession) = Unit

        override fun render(target: GlJsFrameTarget, extent: MapExtent): Boolean {
          renderedExtent = extent
          revision.intValue++
          return true
        }

        override fun close() {
          closed = true
        }
      }
    setBrowserMapContent {
      Box {
        CompositionLocalProvider(
          LocalGlJsCompositor provides
            {
              object : GlJsCompositor {
                override val painter = null

                override fun render(
                  extent: MapExtent,
                  renderMap: (GlJsFrameTarget) -> Unit,
                ): GlJsFrameTarget {
                  val target =
                    if (extent.width == 96) GlJsFrameTarget.UnsupportedSize
                    else GlJsFrameTarget.OwnCanvas
                  if (target != GlJsFrameTarget.UnsupportedSize) renderMap(target)
                  return target
                }

                override fun close() = Unit
              }
            },
        ) {
          GlJsMapSurface(renderer, Modifier.size(size.value), logger = null, presentFrames = true)
        }
        Box(
          Modifier.size(16.dp)
            .layout { measurable, constraints ->
              val child = measurable.measure(constraints)
              layout(child.width, child.height) {
                placedRevision = revision.intValue
                child.place(0, 0)
              }
            }
            .drawBehind { drawRect(color.value) },
        )
      }
    }
    waitForIdle()
    assertTrue(revision.intValue > 0)
    assertEquals(revision.intValue, placedRevision)
    val initial = revision.intValue
    runOnIdle { color.value = Color.Blue }
    waitForIdle()
    assertEquals(initial, revision.intValue, "an unrelated draw must reuse the prepared map")
    runOnIdle { repeat(20) { host.requestFrame() } }
    waitForIdle()
    assertEquals(initial + 1, revision.intValue, "requests before one frame should coalesce")
    assertEquals(revision.intValue, placedRevision)
    val beforeUnsupportedSize = revision.intValue
    runOnIdle { size.value = 96.dp }
    waitForIdle()
    assertEquals(
      beforeUnsupportedSize,
      revision.intValue,
      "unsupported sizes must not render or retry",
    )
    assertEquals(false, closed, "unsupported sizes must not close the renderer")
    runOnIdle { size.value = 64.dp }
    waitForIdle()
    assertEquals(64, renderedExtent.width)
    assertEquals(64, renderedExtent.height)
    assertEquals(revision.intValue, placedRevision)
  }

  @Test
  fun retained_frames_defer_target_resize_and_blank_reallocations_clear_presented_target() =
    runBrowserMapTest {
      val size = mutableStateOf(128.dp)
      var retaining = false
      var declineRender = false
      var compositorRenders = 0
      var presentedTarget: GlJsRenderTarget? = null
      var presentedExtent = MapExtent.Empty
      lateinit var host: GlJsSurfaceSession
      val fakeTarget =
        object : GlJsRenderTarget {
          override val gl: dynamic = null
          override val framebuffer: Any = Any()
          override var widthPx: Int = 0
          override var heightPx: Int = 0
          override var generation: Int = 0

          override fun prepareMapRender() = Unit
        }
      val compositor =
        object : GlJsCompositor {
          override val painter = null

          override fun render(
            extent: MapExtent,
            renderMap: (GlJsFrameTarget) -> Unit,
          ): GlJsFrameTarget {
            compositorRenders++
            if (
              fakeTarget.widthPx != extent.physicalWidth ||
                fakeTarget.heightPx != extent.physicalHeight
            ) {
              fakeTarget.widthPx = extent.physicalWidth
              fakeTarget.heightPx = extent.physicalHeight
              fakeTarget.generation++
            }
            val frameTarget = GlJsFrameTarget.Composited(fakeTarget)
            renderMap(frameTarget)
            return frameTarget
          }

          override fun close() = Unit
        }
      val renderer =
        object : GlJsMapRenderer {
          override val isRetainingFrame: Boolean
            get() = retaining

          override fun presentFrame(target: GlJsRenderTarget?, extent: MapExtent) {
            presentedTarget = target
            presentedExtent = extent
          }

          override fun onSurfaceAvailable(surface: GlJsSurfaceSession) {
            host = surface
          }

          override fun onSurfaceLost(surface: GlJsSurfaceSession) = Unit

          override fun render(target: GlJsFrameTarget, extent: MapExtent): Boolean = !declineRender

          override fun close() = Unit
        }
      setBrowserMapContent {
        CompositionLocalProvider(LocalGlJsCompositor provides { compositor }) {
          GlJsMapSurface(renderer, Modifier.size(size.value), logger = null, presentFrames = true)
        }
      }
      waitForIdle()
      assertEquals(1, fakeTarget.generation)
      assertEquals(fakeTarget, presentedTarget)

      val rendersBeforeRetainedResize = compositorRenders
      runOnIdle {
        retaining = true
        size.value = 96.dp
      }
      waitForIdle()
      assertEquals(
        rendersBeforeRetainedResize,
        compositorRenders,
        "resizing while retaining must not invoke the compositor or reallocate its texture",
      )
      assertEquals(1, fakeTarget.generation)
      assertEquals(fakeTarget, presentedTarget)
      assertEquals(96, presentedExtent.width)

      runOnIdle {
        retaining = false
        host.requestFrame()
      }
      waitForIdle()
      assertEquals(2, fakeTarget.generation)
      assertEquals(fakeTarget, presentedTarget)

      runOnIdle {
        declineRender = true
        size.value = 64.dp
      }
      waitForIdle()
      assertEquals(3, fakeTarget.generation)
      assertEquals(
        null,
        presentedTarget,
        "a reallocated texture whose map render was declined must not publish geometry",
      )
    }
}
