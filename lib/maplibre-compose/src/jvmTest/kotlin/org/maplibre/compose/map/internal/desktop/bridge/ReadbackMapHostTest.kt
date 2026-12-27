package org.maplibre.compose.map.internal.desktop.bridge

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import org.jetbrains.skia.Surface
import org.maplibre.compose.map.Direct3D12PresentationHost
import org.maplibre.compose.map.internal.BridgeMapFixture
import org.maplibre.compose.map.internal.ComposeRenderBackend
import org.maplibre.compose.map.internal.FfiTestPlatform
import org.maplibre.compose.map.internal.FfiTestRenderDriver
import org.maplibre.compose.map.internal.MapDestination
import org.maplibre.compose.map.internal.MapExtent
import org.maplibre.compose.map.internal.MapFrame
import org.maplibre.compose.map.internal.MapHost
import org.maplibre.compose.map.internal.MapHostResult
import org.maplibre.compose.map.internal.MapRenderBackend
import org.maplibre.compose.map.internal.RenderBackendPair
import org.maplibre.compose.map.internal.TextureSurfaceController
import org.maplibre.compose.map.internal.centerPresentationAnchor
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.testing.RgbaPixel
import org.maplibre.compose.testing.captureWarnings
import org.maplibre.compose.testing.runMapTest
import org.maplibre.nativeffi.TextureImageInfo
import org.maplibre.nativeffi.TextureReadbackResult

/**
 * End-to-end tests of [ReadbackMapHost] against the real FFI runtime on the current desktop
 * platform (Metal on macOS, Vulkan/OpenGL on Linux and Windows), drawing into a pure CPU Skia
 * surface with no Compose GPU context.
 */
class ReadbackMapHostTest {

  @Test
  fun collecting_while_capped_keeps_a_pending_redraw_scheduled() = runMapTest {
    val driver = CpuCanvasDriver(ReadbackMapHost(currentBackends()))
    BridgeMapFixture.create(Extent, createDriver = { driver }).use { fixture ->
      fixture.loadStyleBeforeRendering(BaseStyle.Empty)
      fixture.loseSurface()
      val host = ReadbackMapHost(currentBackends())
      val controller = TextureSurfaceController(fixture.session, MapHostResult.Created(host))
      val wake = AtomicBoolean()
      try {
        controller.attach { wake.set(true) }
        fixture.awaitUntil("a render request") {
          wake.getAndSet(false) && controller.prepare(Extent)
        }
        fixture.awaitUntil("the initial frame to settle") {
          controller.hasReadyFrame && !controller.prepare(Extent)
        }
        val map = checkNotNull(fixture.session.mapForTest)
        wake.set(false)
        map.requestRepaint()
        fixture.awaitUntil("the next demand") {
          wake.getAndSet(false) && controller.prepare(Extent)
        }
        fixture.awaitUntil("the completed image") {
          controller.hasReadyFrame && wake.getAndSet(false)
        }

        // The image and another redraw are waiting when the capped host gets its next pass.
        map.requestRepaint()
        fixture.awaitUntil("the pending redraw") { wake.getAndSet(false) }
        assertFalse(controller.prepare(Extent, allowRender = false))
        assertTrue(wake.get(), "The redraw must survive collection")
        assertTrue(controller.prepare(Extent), "The next allowed pass must request a render")
      } finally {
        controller.close()
      }
    }
  }

  @Test
  fun renders_colors_with_correct_orientation_and_channels_and_reuses_cached_image_on_redraw() =
    runMapTest {
      val driver = CpuCanvasDriver(ReadbackMapHost(currentBackends()))
      BridgeMapFixture.create(Extent, createDriver = { driver }).use { fixture ->
        fixture.loadStyle(NorthAndSouthStyle)
        fixture.awaitUntil("the map to reach the CPU canvas") {
          fixture.tryReadPixel(128, 40)?.isNear(North) == true
        }
        // Verifies top-left origin and non-swapped RGB channels.
        assertTrue(fixture.readPixel(128, 150).isNear(South), "${fixture.readPixel(128, 150)}")

        fixture.renderingPaused = true
        val copied = driver.copiedFrames
        assertEquals(fixture.renderedFrames, copied)

        repeat(3) { assertTrue(driver.redraw()) }

        assertEquals(copied, driver.copiedFrames)
        assertTrue(fixture.readPixel(128, 40).isNear(North))
      }
    }

  @Test
  fun resizes_in_place_including_odd_physical_dimensions() = runMapTest {
    val driver = CpuCanvasDriver(ReadbackMapHost(currentBackends()))
    BridgeMapFixture.create(Extent, createDriver = { driver }).use { fixture ->
      fixture.loadStyle(NorthAndSouthStyle)
      fixture.awaitUntil("initial frame on CPU canvas") {
        fixture.tryReadPixel(128, 40)?.isNear(North) == true
      }
      val initialAttaches = fixture.attachCount

      val resized = MapExtent.fromPhysical(97, 64, 1.0)
      fixture.extent = resized
      fixture.awaitUntil("resized frame on CPU canvas") {
        driver.presentedExtent == resized && fixture.tryReadPixel(48, 12)?.isNear(North) == true
      }

      assertEquals(initialAttaches, fixture.attachCount)
      assertTrue(fixture.resizeCount >= 1)
      assertTrue(fixture.readPixel(48, 52).isNear(South), "${fixture.readPixel(48, 52)}")
      assertTrue(fixture.readPixel(96, 12).isNear(North), "${fixture.readPixel(96, 12)}")
    }
  }

  @Test
  fun fractional_scale_reports_actual_rendered_extent_on_frame_and_target() = runMapTest {
    val driver = CpuCanvasDriver(ReadbackMapHost(currentBackends()))
    // 1001x601 at 1.5x rounds in MapLibre to a different physical size.
    val fractional = MapExtent.fromPhysical(1001, 601, 1.5)
    BridgeMapFixture.create(fractional, createDriver = { driver }).use { fixture ->
      fixture.loadStyle(NorthAndSouthStyle)
      fixture.awaitUntil("fractional-scale frame on CPU canvas") {
        fixture.tryReadPixel(500, 100)?.isNear(North) == true
      }

      val copied = checkNotNull(driver.copiedSize)
      assertNotEquals(1001 to 601, copied)
      val drawn = checkNotNull(driver.presentedExtent)
      assertEquals(copied, drawn.physicalWidth to drawn.physicalHeight)
      assertEquals(drawn, driver.presentedTargetExtent)
      assertEquals(1.5, drawn.scaleFactor)
      assertTrue(fixture.readPixel(copied.first - 1, 100).isNear(North))
      assertTrue(fixture.readPixel(copied.first - 1, copied.second - 1).isNear(South))
    }
  }

  @Test
  fun fallback_from_unavailable_presentation_host_warns_once_after_first_frame() = runMapTest {
    val window =
      Direct3D12PresentationHost(
        "a window drawn by another renderer",
        { throw IllegalStateException("Compose draws with another renderer") },
        { it.run() },
      )
    val result =
      window.create(RenderBackendPair(MapRenderBackend.Vulkan, ComposeRenderBackend.Direct3D12))
    val created = result as MapHostResult.Created
    val renderer =
      object : org.maplibre.compose.map.internal.MapRenderer {
        override fun onSurfaceAvailable(
          session: org.maplibre.compose.map.internal.MapHostSession,
        ) {}

        override fun onSurfaceLost(session: org.maplibre.compose.map.internal.MapHostSession) {}

        override fun render(
          host: org.maplibre.compose.map.internal.MapHostSession,
          frame: MapFrame,
          captureProjection: Boolean,
        ): org.maplibre.compose.map.internal.FrameResult {
          frame.renderRequested = true
          frame.readback =
            TextureReadbackResult(
              info = TextureImageInfo(width = 2u, height = 2u, stride = 8u, byteLength = 16uL),
              data = ByteArray(16),
            )
          return org.maplibre.compose.map.internal.FrameResult.Rendered()
        }

        override fun presentationAnchor(extent: MapExtent) = extent.centerPresentationAnchor()

        override fun close() {}
      }
    captureWarnings { warnings ->
      val controller = TextureSurfaceController(renderer, created)
      try {
        controller.attach {}
        // Switching before the fallback completes a frame logs no warning yet.
        controller.prepare(Extent)
        assertEquals(emptyList(), warnings)
        // Completing multiple frames on the fallback logs the warning once.
        repeat(2) { assertTrue(controller.prepare(Extent)) }
      } finally {
        controller.close()
      }
      assertEquals(1, warnings.size, "$warnings")
      assertTrue("copying map frames through system memory" in warnings.single(), "$warnings")
    }
  }

  private fun currentBackends(): RenderBackendPair {
    FfiTestPlatform.initialize()
    val producer = FfiTestPlatform.renderBackend
    val consumer =
      when (producer) {
        MapRenderBackend.Metal -> ComposeRenderBackend.Metal
        MapRenderBackend.Vulkan,
        MapRenderBackend.OpenGl -> ComposeRenderBackend.OpenGl
      }
    return RenderBackendPair(producer, consumer)
  }

  /** Draws a host's frames on a Skia raster surface, as Compose's software renderer does. */
  private class CpuCanvasDriver(private val host: MapHost) : FfiTestRenderDriver, MapHost by host {
    private var surface: Surface? = null
    private var presented: MapFrame? = null

    var presentedExtent: MapExtent? = null
      private set

    var presentedTargetExtent: MapExtent? = null
      private set

    var copiedSize: Pair<Int, Int>? = null
      private set

    var copiedFrames = 0L
      private set

    override fun completeProducerAccess(frame: MapFrame) {
      frame.readback?.info?.let {
        copiedSize = it.width.toInt() to it.height.toInt()
        copiedFrames++
      }
      host.completeProducerAccess(frame)
    }

    override fun present(frame: MapFrame): Boolean {
      presented = frame
      return redraw()
    }

    fun redraw(): Boolean {
      val frame = checkNotNull(presented) { "No frame has been presented" }
      val extent = frame.renderedExtent ?: frame.target.extent
      val width = extent.physicalWidth
      val height = extent.physicalHeight
      surface?.close()
      val canvas = Surface.makeRasterN32Premul(width, height).also { surface = it }.canvas
      var drew = false
      CanvasDrawScope().draw(
        Density(1f),
        LayoutDirection.Ltr,
        canvas.asComposeCanvas(),
        Size(width.toFloat(), height.toFloat()),
      ) {
        drew = host.draw(this, frame.target, frame.slot, MapDestination(0, 0, width, height))
      }
      if (drew) {
        presentedExtent = extent
        presentedTargetExtent = frame.target.extent
      }
      return drew
    }

    override fun readPixel(x: Int, y: Int): RgbaPixel {
      val color =
        checkNotNull(surface) { "No frame has been presented" }
          .makeImageSnapshot()
          .use { it.peekPixels()!!.getColor(x, y) }
      return RgbaPixel(
        red = color ushr 16 and 0xff,
        green = color ushr 8 and 0xff,
        blue = color and 0xff,
        alpha = color ushr 24 and 0xff,
      )
    }

    override fun close() {
      try {
        host.close()
      } finally {
        surface?.close()
      }
    }
  }

  private companion object {
    val Extent = MapExtent.fromPhysical(256, 192, 1.0)
    val North = RgbaPixel(red = 0xc0, green = 0x80, blue = 0x40, alpha = 0xff)
    val South = RgbaPixel(red = 0x20, green = 0x40, blue = 0x80, alpha = 0xff)

    val NorthAndSouthStyle =
      BaseStyle.Json(
        """
        {"version":8,"transition":{"duration":0,"delay":0},
          "sources":{"north":{"type":"geojson","data":{"type":"Polygon","coordinates":
            [[[-170,0],[170,0],[170,80],[-170,80],[-170,0]]]}}},
          "layers":[
            {"id":"south","type":"background","paint":{"background-color":"#204080"}},
            {"id":"north","type":"fill","source":"north","paint":{"fill-color":"#c08040"}}
          ]}
        """,
      )
  }
}
