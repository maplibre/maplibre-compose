package org.maplibre.compose.map.internal.desktop.bridge

import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import org.junit.Assume.assumeTrue
import org.maplibre.compose.map.internal.BridgeMapFixture
import org.maplibre.compose.map.internal.FfiTestPlatform
import org.maplibre.compose.map.internal.MapExtent
import org.maplibre.compose.map.internal.MapFrameAcquisition
import org.maplibre.compose.map.internal.MapRenderBackend
import org.maplibre.compose.map.internal.ProductionBridgeTestRenderDriver
import org.maplibre.compose.map.internal.desktop.skiko.HostOperatingSystem
import org.maplibre.compose.map.internal.toRenderTarget
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.testing.RgbaPixel
import org.maplibre.compose.testing.runMapTest
import org.maplibre.nativeffi.RenderTarget
import org.maplibre.nativeffi.VulkanImageOwner

class WindowsVulkanInteropTest {
  @BeforeTest
  fun requireWindowsVulkan() {
    assumeTrue(HostOperatingSystem.current() == HostOperatingSystem.Windows)
    assumeTrue(FfiTestPlatform.renderBackend == MapRenderBackend.Vulkan)
  }

  @Test
  fun vulkan_releases_the_shared_image_to_direct3d_before_presentation() {
    ProductionBridgeTestRenderDriver.create().use { driver ->
      val extent = MapExtent.fromPhysical(982, 704, 1.0)
      val frame = assertIs<MapFrameAcquisition.Acquired>(driver.acquireFrame(extent)).frame
      try {
        val descriptor =
          assertIs<RenderTarget.VulkanBorrowedTextures>(frame.target.toRenderTarget(extent)).value
        assertEquals(VulkanImageOwner.EXTERNAL, descriptor.owner)
      } finally {
        driver.releaseFrame(frame)
      }
    }
  }

  @Test
  fun only_intel_widths_with_different_tile_rounding_are_aligned() {
    assertEquals(1024, direct3D12ImageWidth(992, 0x8086))
    assertEquals(993, direct3D12ImageWidth(993, 0x8086))
    assertEquals(1024, direct3D12ImageWidth(1024, 0x8086))
    assertEquals(1152, direct3D12ImageWidth(1025, 0x8086))
    assertEquals(982, direct3D12ImageWidth(982, 0x1002))
  }

  @Test
  fun a_centered_circle_stays_centered_across_texture_widths() = runMapTest {
    val style =
      BaseStyle.Json(
        """
        {"version":8,"sources":{"point":{"type":"geojson","data":{
          "type":"Feature","properties":{},"geometry":{"type":"Point","coordinates":[0,0]}
        }}},"layers":[
          {"id":"background","type":"background","paint":{"background-color":"#0000ff"}},
          {"id":"center","type":"circle","source":"point","paint":{"circle-radius":12,"circle-color":"#ff0000"}},
          {"id":"offset","type":"circle","source":"point","paint":{
            "circle-translate":[300,0],"circle-radius":8,"circle-color":"#00ff00"}}
        ]}
        """
          .trimIndent(),
      )
    val red = RgbaPixel(255, 0, 0, 255)
    val green = RgbaPixel(0, 255, 0, 255)
    val blue = RgbaPixel(0, 0, 255, 255)
    BridgeMapFixture.create(MapExtent.fromPhysical(1024, 704, 1.0)).use { fixture ->
      fixture.loadStyle(style)
      fixture.awaitUntil("the red circle at the center") {
        fixture.tryReadPixel(512, 352)?.isNear(red) == true
      }
      // A solid background alone can hide a permutation of 128 x 32 pixel blocks.
      val widths =
        listOf(
          982,
          992,
          993,
          1000,
          1006,
          1008,
          1016,
          1024,
          1050,
          1100,
          1152,
          1182,
          1200,
          1280,
          1300,
        )
      val failures = mutableListOf<String>()
      for (width in widths) {
        val before = fixture.renderedFrames
        fixture.extent = MapExtent.fromPhysical(width, 704, 1.0)
        fixture.awaitUntil("a frame at width $width") { fixture.renderedFrames > before }
        if (!fixture.readPixel(width / 2, 352).isNear(red)) failures += "center at $width"
        if (!fixture.readPixel(width / 2 + 300, 352).isNear(green)) failures += "offset at $width"
        if (!fixture.readPixel(width / 2, 688).isNear(blue)) failures += "bottom at $width"
      }
      assertTrue(failures.isEmpty(), "Incorrect pixels: $failures")
    }
  }
}
