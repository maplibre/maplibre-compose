package org.maplibre.compose.map

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.maplibre.compose.camera.CameraProjection
import org.maplibre.compose.map.internal.BridgeMapFixture
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.testing.runMapTest
import org.maplibre.nativeffi.CameraProjection as FfiCameraProjection

class RenderOptionsTest {

  @Test
  fun camera_projection_reaches_the_map_and_returns_to_perspective() = runMapTest {
    BridgeMapFixture.create().use { fixture ->
      fixture.loadStyle(BaseStyle.Empty)
      val beforeViewport = fixture.state.awaitViewport()
      val before = beforeViewport.visibleRegion()
      fixture.session.setRenderSettings(
        RenderOptions { cameraProjection = CameraProjection.Oblique() },
      )

      val defaultOblique =
        assertIs<FfiCameraProjection.Oblique>(
          assertNotNull(fixture.session.readMap { it.cameraProjection() }),
        )
      assertEquals(0.0, defaultOblique.value.heightOffset.x)
      assertEquals(-1.0, defaultOblique.value.heightOffset.y)
      fixture.awaitUntil("the viewport to reflect the oblique projection") {
        fixture.state.viewport?.visibleRegion() != before
      }
      val afterViewport = assertNotNull(fixture.state.viewport)
      assertEquals(beforeViewport.cameraPosition, afterViewport.cameraPosition)
      assertEquals(beforeViewport.size, afterViewport.size)
      assertEquals(beforeViewport.northDirection, afterViewport.northDirection)
      assertNotEquals(beforeViewport, afterViewport)

      fixture.session.setRenderSettings(
        RenderOptions {
          cameraProjection = CameraProjection.Oblique(heightOffsetX = 0.25, heightOffsetY = -0.5)
        },
      )

      val oblique =
        assertIs<FfiCameraProjection.Oblique>(
          assertNotNull(fixture.session.readMap { it.cameraProjection() }),
        )
      assertEquals(0.25, oblique.value.heightOffset.x)
      assertEquals(-0.5, oblique.value.heightOffset.y)

      fixture.session.setRenderSettings(RenderOptions.Standard)

      val perspective = assertNotNull(fixture.session.readMap { it.cameraProjection() })
      assertTrue(perspective is FfiCameraProjection.Perspective)
    }
  }

  @Test
  fun non_finite_oblique_offsets_are_rejected() {
    for (invalid in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
      assertFailsWith<IllegalArgumentException> {
        CameraProjection.Oblique(heightOffsetX = invalid)
      }
      assertFailsWith<IllegalArgumentException> {
        CameraProjection.Oblique(heightOffsetY = invalid)
      }
    }
  }
}
