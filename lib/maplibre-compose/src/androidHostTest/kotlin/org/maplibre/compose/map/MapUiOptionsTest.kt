package org.maplibre.compose.map

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class MapUiOptionsTest {
  @Test
  fun a_frame_rate_preference_can_be_inherited_or_cleared() {
    val preferred = MapUiOptions { preferredFps = 59.94f }
    assertNull(MapUiOptions.Standard.preferredFps)
    assertEquals(59.94f, MapUiOptions(preferred) {}.preferredFps)
    assertEquals(MapUiOptions.Standard, MapUiOptions(preferred) { preferredFps = null })
  }

  @Test
  fun a_frame_rate_preference_must_be_finite_and_positive() {
    for (fps in listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY)) {
      assertFailsWith<IllegalArgumentException> { MapUiOptions { preferredFps = fps } }
    }
  }
}
