package org.maplibre.compose.map.internal.desktop.bridge

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.maplibre.compose.map.internal.BridgeMapFixture
import org.maplibre.compose.map.internal.FfiTestPlatform
import org.maplibre.compose.map.internal.FrameResult
import org.maplibre.compose.map.internal.MapExtent
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.testing.RgbaPixel
import org.maplibre.compose.testing.runMapTest
import org.maplibre.nativeffi.FrameDemand
import org.maplibre.nativeffi.FrameDemandFlag
import org.maplibre.nativeffi.GpuExportKind

class DesktopGpuBridgeTest {
  @Test
  fun a_resize_presents_the_completed_image_from_the_previous_ring_size() = runMapTest {
    BridgeMapFixture.create().use { fixture ->
      fixture.loadStyle(background("#ff0000"))
      fixture.awaitRendered()
      fixture.renderingPaused = true
      val map = assertNotNull(fixture.session.mapForTest)
      if (map.getRenderCapabilities().exportKind == GpuExportKind.NONE) {
        FfiTestPlatform.skip("This bridge borrows its textures")
      }

      val previous = fixture.extent
      val generation = map.getRenderSnapshot().frameGeneration
      map.demandFrame(FrameDemand(flags = FrameDemandFlag.FORCE))
      fixture.awaitUntil("an image ready for acquisition") {
        map.getRenderSnapshot().frameGeneration > generation
      }

      fixture.extent = MapExtent.fromPhysical(191, 127, 1.0)
      val frame = fixture.frame(captureProjection = true)
      assertTrue(frame is FrameResult.Rendered)
      assertEquals(previous, assertNotNull(frame.projection).extent)
    }
  }

  @Test
  fun a_replacement_target_becomes_queryable_after_its_first_frame() = runMapTest {
    BridgeMapFixture.create().use { fixture ->
      fixture.loadStyle(background("#ff0000"))
      fixture.awaitUntil("the initial frame") {
        fixture.tryReadPixel(32, 32)?.isNear(RgbaPixel(255, 0, 0, 255)) == true
      }
      assertTrue(fixture.session.presentation.isReady)
      fixture.renderingPaused = true
      fixture.extent = MapExtent.fromPhysical(191, 127, 1.0)
      assertEquals(FrameResult.AwaitUpdate, fixture.frame())
      assertFalse(
        fixture.session.presentation.isReady,
        "Replacement invalidates the rendered transform",
      )
      fixture.renderingPaused = false
      fixture.awaitUntil("the replacement frame to become queryable") {
        fixture.session.presentation.isReady
      }
      assertTrue(fixture.readPixel(32, 32).isNear(RgbaPixel(255, 0, 0, 255)))
    }
  }

  @Test
  fun map_updates_render_after_the_host_releases_the_sampled_frame() = runMapTest {
    BridgeMapFixture.create().use { fixture ->
      fixture.loadStyle(background("#ff0000"))
      fixture.awaitUntil("the held red frame") {
        fixture.tryReadPixel(32, 32)?.isNear(RgbaPixel(255, 0, 0, 255)) == true
      }
      assertTrue(fixture.session.presentation.isReady)
      val map = assertNotNull(fixture.session.mapForTest)
      assertEquals(1u, map.getRenderSnapshot().acquiredFrameCount)
      fixture.loadStyle(background("#0000ff"))
      fixture.awaitUntil("blue after releasing the red frame") {
        fixture.tryReadPixel(32, 32)?.isNear(RgbaPixel(0, 0, 255, 255)) == true
      }
      assertEquals(1u, map.getRenderSnapshot().acquiredFrameCount)
      fixture.loseSurface()
      assertTrue(map.isClosed || map.getRenderSnapshot().acquiredFrameCount == 0u)
    }
  }

  @Test
  fun closing_another_map_keeps_the_remaining_map_able_to_resize_and_render() = runMapTest {
    val first = BridgeMapFixture.create()
    var firstClosed = false
    try {
      BridgeMapFixture.create().use { remaining ->
        first.loadStyle(background("#ff0000"))
        first.awaitUntil("the first map to render red") {
          first.tryReadPixel(32, 32)?.isNear(RgbaPixel(255, 0, 0, 255)) == true
        }
        remaining.loadStyle(background("#0000ff"))
        remaining.awaitUntil("the second map to render blue") {
          remaining.tryReadPixel(32, 32)?.isNear(RgbaPixel(0, 0, 255, 255)) == true
        }
        firstClosed = true
        first.closeNow()
        remaining.extent = MapExtent.fromPhysical(191, 127, 1.0)
        remaining.loadStyle(background("#00ff00"))
        remaining.awaitUntil("the remaining map to render after closing its neighbour") {
          remaining.tryReadPixel(32, 32)?.isNear(RgbaPixel(0, 255, 0, 255)) == true
        }
        assertTrue(remaining.readPixel(190, 126).isNear(RgbaPixel(0, 255, 0, 255)))
      }
    } finally {
      if (!firstClosed) first.close()
    }
  }

  @Test
  fun odd_physical_extent_at_high_density_renders_and_presents() = runMapTest {
    BridgeMapFixture.create(MapExtent.fromPhysical(191, 127, 2.0)).use { fixture ->
      fixture.loadStyle(background("#ff0000"))
      fixture.awaitUntil("the odd-sized retina frame") {
        fixture.tryReadPixel(32, 32)?.isNear(RgbaPixel(255, 0, 0, 255)) == true
      }
      assertTrue(fixture.readPixel(190, 126).isNear(RgbaPixel(255, 0, 0, 255)))
    }
  }

  private fun background(color: String) =
    BaseStyle.Json(
      """{"version":8,"sources":{},"layers":[{"id":"background","type":"background","paint":{"background-color":"$color"}}]}""",
    )
}
