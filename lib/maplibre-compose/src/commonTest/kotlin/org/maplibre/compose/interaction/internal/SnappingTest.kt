package org.maplibre.compose.interaction.internal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import org.maplibre.compose.interaction.GestureOptions
import org.maplibre.compose.interaction.GestureSnapping

class SnappingTest {
  @Test
  fun only_rotation_snaps_by_default_and_a_block_turns_snapping_on() {
    val defaults = GestureOptions.Standard
    assertTrue(defaults.rotate.snapping.enabled)
    assertEquals(360.0, defaults.rotate.snapping.spacing)
    assertEquals(7.0, defaults.rotate.snapping.tolerance)
    assertEquals(300.milliseconds, defaults.rotate.snapping.duration)
    assertFalse(defaults.zoom.snapping.enabled)
    assertFalse(defaults.pitch.snapping.enabled)

    val configured = GestureOptions {
      zoom { snapping() }
      rotate { snapping { offset = 32.0 } }
    }
    assertTrue(configured.zoom.snapping.enabled)
    assertEquals(0.5, configured.zoom.snapping.tolerance)
    assertEquals(32.0, configured.rotate.snapping.offset)

    val disabled = GestureOptions(configured) { rotate { snapping { enabled = false } } }
    assertFalse(disabled.rotate.snapping.enabled)
    val restored = GestureOptions(disabled) { rotate { snapping() } }
    assertTrue(restored.rotate.snapping.enabled)
    assertEquals(32.0, restored.rotate.snapping.offset)
  }

  @Test
  fun invalid_snapping_is_rejected() {
    val invalid: List<GestureSnapping.Builder.() -> Unit> =
      listOf(
        { spacing = 0.0 },
        { spacing = Double.POSITIVE_INFINITY },
        { offset = Double.NaN },
        { tolerance = -1.0 },
        { tolerance = Double.NaN },
        { duration = (-1).milliseconds },
        { duration = Duration.INFINITE },
      )
    for (block in invalid) {
      assertFailsWith<IllegalArgumentException> { GestureOptions { rotate { snapping(block) } } }
    }
  }
}
