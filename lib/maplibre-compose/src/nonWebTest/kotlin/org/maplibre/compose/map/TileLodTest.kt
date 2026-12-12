package org.maplibre.compose.map

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import org.maplibre.compose.map.internal.BridgeMapFixture
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.testing.runMapTest
import org.maplibre.nativeffi.MapOptions

class TileLodTest {

  @Test
  fun performance_options_reach_the_map_and_leave_prefetch_alone() = runMapTest {
    BridgeMapFixture.create().use { fixture ->
      fixture.loadStyle(BaseStyle.Empty)

      fixture.session.readMap { map ->
        map.setOptions(MapOptions(prefetchZoomDelta = Prefetch)).await()
      }
      fixture.session.setRenderSettings(RenderOptions { tileLod = TileLodOptions.Performance })
      val applied = assertNotNull(fixture.session.readMap { it.tileOptions() })

      assertEquals(TileLodOptions.Performance.zoomTolerance, applied.lodZoomTolerance)
      assertEquals(TileLodOptions.Performance.zoomShift, applied.lodZoomShift)
      assertEquals(Prefetch, applied.prefetchZoomDelta)
    }
  }

  @Test
  fun custom_options_replace_previous_settings_and_a_return_to_standard_round_trips() = runMapTest {
    BridgeMapFixture.create().use { fixture ->
      fixture.loadStyle(BaseStyle.Empty)
      fixture.session.setRenderSettings(RenderOptions { tileLod = TileLodOptions.Performance })

      fixture.session.setRenderSettings(
        RenderOptions {
          tileLod =
            TileLodOptions(TileLodOptions.Performance) {
              zoomTolerance = 1.25
              zoomShift = 0.5
            }
        },
      )
      val appliedCustom = assertNotNull(fixture.session.readMap { it.tileOptions() })

      assertEquals(1.25, appliedCustom.lodZoomTolerance)
      assertEquals(0.5, appliedCustom.lodZoomShift)

      fixture.session.setRenderSettings(RenderOptions.Standard)
      val appliedStandard = assertNotNull(fixture.session.readMap { it.tileOptions() })

      assertEquals(TileLodOptions.Standard.zoomTolerance, appliedStandard.lodZoomTolerance)
      assertEquals(TileLodOptions.Standard.zoomShift, appliedStandard.lodZoomShift)
    }
  }

  @Test
  fun invalid_parameters_fail_at_construction_and_engine_boundary_values_remain_available() {
    for (invalid in listOf(Double.NaN, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY)) {
      assertFailsWith<IllegalArgumentException> { TileLodOptions { zoomTolerance = invalid } }
      assertFailsWith<IllegalArgumentException> { TileLodOptions { zoomShift = invalid } }
    }
    assertFailsWith<IllegalArgumentException> { TileLodOptions { zoomTolerance = -0.1 } }

    val boundary = TileLodOptions {
      zoomTolerance = 0.0
      zoomShift = -2.0
    }
    assertEquals(0.0, boundary.zoomTolerance)
    assertEquals(-2.0, boundary.zoomShift)
  }

  private companion object {
    val Prefetch = 7u
  }
}
