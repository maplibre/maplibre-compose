package org.maplibre.compose.map.internal.desktop.bridge

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import org.jetbrains.skia.Surface
import org.jetbrains.skiko.OS
import org.jetbrains.skiko.hostOs
import org.junit.Assume.assumeTrue
import org.maplibre.compose.logging.MapLogger
import org.maplibre.compose.logging.MapLogging
import org.maplibre.compose.map.Direct3D12PresentationHost
import org.maplibre.compose.map.internal.BridgeMapFixture
import org.maplibre.compose.map.internal.BridgeUnavailableException
import org.maplibre.compose.map.internal.ComposeRenderBackend
import org.maplibre.compose.map.internal.ExportedRingDevice
import org.maplibre.compose.map.internal.ExportedRingTarget
import org.maplibre.compose.map.internal.FfiTestPlatform
import org.maplibre.compose.map.internal.FfiTestRenderDriver
import org.maplibre.compose.map.internal.MapDestination
import org.maplibre.compose.map.internal.MapExtent
import org.maplibre.compose.map.internal.MapFrame
import org.maplibre.compose.map.internal.MapFrameAcquisition
import org.maplibre.compose.map.internal.MapHost
import org.maplibre.compose.map.internal.MapHostResult
import org.maplibre.compose.map.internal.MapRenderBackend
import org.maplibre.compose.map.internal.MapRenderTarget
import org.maplibre.compose.map.internal.ReadbackTarget
import org.maplibre.compose.map.internal.RenderBackendPair
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.testing.RgbaPixel
import org.maplibre.compose.testing.captureWarnings
import org.maplibre.compose.testing.runMapTest
import org.maplibre.nativeffi.GpuDeviceOptions
import org.maplibre.nativeffi.GpuExportKindFlag
import org.maplibre.nativeffi.RenderBackend

class ReadbackMapHostTest {

  @Test
  fun a_window_whose_renderer_has_no_bridge_still_draws_the_map() = onVulkan {
    runMapTest {
      // This window's context fails as an AWT window does when Skiko draws it with another
      // renderer, which is before the host touches Direct3D, so the test runs on any system.
      val window =
        Direct3D12PresentationHost(
          "a window drawn by another renderer",
          { throw BridgeUnavailableException("Compose draws with another renderer") },
          { it.run() },
        )
      val host = assertIs<MapHostResult.Created>(window.create(Bridge)).host
      captureWarnings { warnings ->
        BridgeMapFixture.create(Extent) { CpuCanvasDriver(host) }
          .use { fixture ->
            fixture.loadStyle(NorthAndSouthStyle)
            fixture.awaitUntil("the map to reach the CPU canvas") {
              fixture.tryReadPixel(128, 40)?.isNear(North) == true
            }
            // The other half tells a frame with its rows in order from one turned upside down.
            assertTrue(fixture.readPixel(128, 150).isNear(South), "${fixture.readPixel(128, 150)}")
          }
        assertEquals(1, warnings.count { "copied through system memory" in it }, "$warnings")
      }
    }
  }

  @Test
  fun a_map_with_no_device_on_the_windows_gpu_still_draws() = onVulkan {
    // No GPU has this identifier, as when Compose's OpenGL driver names a GPU without Vulkan.
    val elsewhere =
      GpuDeviceOptions(backend = RenderBackend.VULKAN, adapterUuid = ByteArray(16) { 0x5a })
    assertDrawsThroughTheFallback(
      UnsharedRing(elsewhere, importsFrames = true),
      sessionRebuilds = 1,
    )
  }

  @Test
  fun a_map_whose_first_frame_compose_cannot_import_still_draws() = onVulkan {
    assumeTrue("Vulkan exports file descriptors on Linux", hostOs == OS.Linux)
    assertDrawsThroughTheFallback(
      UnsharedRing(GpuDeviceOptions(backend = RenderBackend.VULKAN), importsFrames = false),
      // The session moves from the bridge's ring to a texture of its own without failing a frame.
      // Both targets are of generation one.
      sessionRebuilds = 0,
    )
  }

  private fun assertDrawsThroughTheFallback(preferred: ReplaceableMapHost, sessionRebuilds: Int) =
    runMapTest {
      val host =
        FallbackMapHost(preferred, "a test window") { ReadbackMapHost(preferred.backends, it) }
      val messages = mutableListOf<String>()
      val previous = MapLogging.logger
      MapLogging.logger = MapLogger { record ->
        synchronized(messages) { messages += record.message }
      }
      try {
        BridgeMapFixture.create(Extent) { CpuCanvasDriver(host) }
          .use { fixture ->
            fixture.loadStyle(NorthAndSouthStyle)
            fixture.awaitUntil("the map to reach the CPU canvas") {
              fixture.tryReadPixel(128, 40)?.isNear(North) == true
            }
            assertTrue(fixture.readPixel(128, 150).isNear(South), "${fixture.readPixel(128, 150)}")
          }
      } finally {
        MapLogging.logger = previous
      }
      assertTrue(host.fellBack)
      val logged = synchronized(messages) { messages.toList() }
      assertEquals(1, logged.count { "copied through system memory" in it }, "$logged")
      assertEquals(
        sessionRebuilds,
        logged.count { "rebuilding the render session" in it },
        "$logged",
      )
    }

  @Test
  fun redrawing_without_a_new_map_frame_copies_nothing() = onVulkan {
    runMapTest {
      val host = ReadbackMapHost(Bridge, MapRendererThread("maplibre-readback-test"))
      val driver = CpuCanvasDriver(host)
      BridgeMapFixture.create(Extent) { driver }
        .use { fixture ->
          fixture.loadStyle(NorthAndSouthStyle)
          fixture.awaitUntil("the map to reach the CPU canvas") {
            fixture.tryReadPixel(128, 40)?.isNear(North) == true
          }
          fixture.renderingPaused = true
          val copied = host.copiedFrames
          assertEquals(fixture.renderedFrames, copied)

          repeat(3) { assertTrue(driver.redraw()) }

          assertEquals(copied, host.copiedFrames)
          assertTrue(fixture.readPixel(128, 40).isNear(North))
        }
    }
  }

  @Test
  fun a_resized_map_draws_at_its_new_size() = onVulkan {
    runMapTest {
      val host = ReadbackMapHost(Bridge, MapRendererThread("maplibre-readback-test"))
      val driver = CpuCanvasDriver(host)
      BridgeMapFixture.create(Extent) { driver }
        .use { fixture ->
          fixture.loadStyle(NorthAndSouthStyle)
          fixture.awaitUntil("the map to reach the CPU canvas") {
            fixture.tryReadPixel(128, 40)?.isNear(North) == true
          }

          // An odd width leaves rows that end off a four-pixel boundary.
          val resized = MapExtent.fromPhysical(97, 64, 1.0)
          fixture.extent = resized
          fixture.awaitUntil("the map to reach the CPU canvas at its new size") {
            driver.presentedExtent == resized && fixture.tryReadPixel(48, 12)?.isNear(North) == true
          }

          assertTrue(fixture.readPixel(48, 52).isNear(South), "${fixture.readPixel(48, 52)}")
          assertTrue(fixture.readPixel(96, 12).isNear(North), "${fixture.readPixel(96, 12)}")
        }
    }
  }

  @Test
  fun a_map_at_a_fractional_scale_draws_the_pixels_it_was_given() = onVulkan {
    runMapTest {
      val host = ReadbackMapHost(Bridge, MapRendererThread("maplibre-readback-test"))
      val driver = CpuCanvasDriver(host)
      // 1001 physical pixels are 667.33 logical ones, which MapLibre cannot render exactly.
      val fractional = MapExtent.fromPhysical(1001, 601, 1.5)
      BridgeMapFixture.create(fractional) { driver }
        .use { fixture ->
          fixture.loadStyle(NorthAndSouthStyle)
          fixture.awaitUntil("the map to reach the CPU canvas") {
            fixture.tryReadPixel(500, 100)?.isNear(North) == true
          }

          val copied = checkNotNull(driver.copiedSize)
          assertNotEquals(
            1001 to 601,
            copied,
            "MapLibre rendered the size it was asked for, so this no longer shows a frame drawn at " +
              "the size of its pixels. Ask for a size it rounds.",
          )
          val drawn = checkNotNull(driver.presentedExtent)
          // The surface draws a frame at the size it reports, so any other size resamples it.
          assertEquals(copied, drawn.physicalWidth to drawn.physicalHeight)
          assertEquals(1.5, drawn.scaleFactor)
          assertTrue(fixture.readPixel(copied.first - 1, 100).isNear(North))
          assertTrue(fixture.readPixel(copied.first - 1, copied.second - 1).isNear(South))
        }
    }
  }

  private inline fun onVulkan(block: () -> Unit) {
    assumeTrue(
      "The fallback serves Vulkan maps",
      FfiTestPlatform.renderBackend == MapRenderBackend.Vulkan,
    )
    block()
  }

  /**
   * A bridge that asks MapLibre for a ring of shared textures on [device], and that Compose can
   * import no frame from when [importsFrames] is false.
   */
  private class UnsharedRing(
    private val device: GpuDeviceOptions,
    private val importsFrames: Boolean,
  ) : ReplaceableMapHost {
    override val backends = RenderBackendPair(MapRenderBackend.Vulkan, ComposeRenderBackend.OpenGl)
    override val rendererThread = MapRendererThread("maplibre-unshared-ring-test")
    override val hasPresentableFrame = false

    override fun acquireFrame(extent: MapExtent): MapFrameAcquisition =
      MapFrameAcquisition.Acquired(
        MapFrame(
          ExportedRingTarget(
            device = ExportedRingDevice.Created(device),
            exportKinds = GpuExportKindFlag.OPAQUE_FD,
            backend = MapRenderBackend.Vulkan,
            extent = extent,
            generation = 1,
          ),
        ),
      )

    override fun <T> withProducerAccess(frame: MapFrame, action: () -> T): T =
      rendererThread.run(action)

    override fun <T> withRendererAccess(action: () -> T): T = rendererThread.run(action)

    override fun enqueueRenderer(action: () -> Unit): Boolean = rendererThread.post(action)

    override fun completeProducerAccess(frame: MapFrame) {
      if (!importsFrames) throw BridgeUnavailableException("Compose cannot import the frame")
      error("This bridge was expected to fail before its first frame")
    }

    override fun draw(
      scope: DrawScope,
      target: MapRenderTarget,
      slot: Int,
      destination: MapDestination,
    ): Boolean = false

    override fun closeKeepingRendererThread() {}

    override fun close() = rendererThread.close()
  }

  /** Draws a host's frames on a Skia surface in system memory, as Compose's software renderer. */
  private class CpuCanvasDriver(private val host: MapHost) : FfiTestRenderDriver, MapHost by host {
    private var surface: Surface? = null
    private var presented: MapFrame? = null

    /** The size of the last frame that reached the canvas. */
    var presentedExtent: MapExtent? = null
      private set

    /** The width and height of the last frame copied out of the GPU. */
    var copiedSize: Pair<Int, Int>? = null
      private set

    override fun completeProducerAccess(frame: MapFrame) {
      frame.pixels?.info?.let { copiedSize = it.width.toInt() to it.height.toInt() }
      host.completeProducerAccess(frame)
    }

    override fun present(frame: MapFrame): Boolean {
      presented = frame
      // The fixture takes a frame that draws nothing for a failure. The map's surface asks for
      // another instead, as DesktopMapSurfaceFallbackTest shows, so a replaced bridge's frame
      // passes here.
      return redraw() || frame.target !is ReadbackTarget
    }

    /** Draws the last presented frame again, as Compose does when only its own content changed. */
    fun redraw(): Boolean {
      val frame = checkNotNull(presented) { "No frame has been presented" }
      // The size the map's surface draws a frame at.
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
      if (drew) presentedExtent = extent
      return drew
    }

    override fun readPixel(x: Int, y: Int): RgbaPixel {
      val color =
        checkNotNull(surface) { "No frame has been presented" }
          .makeImageSnapshot()
          .use {
            it.peekPixels()!!.getColor(x, y)
          }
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
    val Bridge = RenderBackendPair(MapRenderBackend.Vulkan, ComposeRenderBackend.Direct3D12)

    // The colors of NorthAndSouthStyle. Red and blue differ in each, so swapped channels show.
    val North = RgbaPixel(red = 0xc0, green = 0x80, blue = 0x40, alpha = 0xff)
    val South = RgbaPixel(red = 0x20, green = 0x40, blue = 0x80, alpha = 0xff)

    /** One color north of the equator and another south of it, around the default camera. */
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
