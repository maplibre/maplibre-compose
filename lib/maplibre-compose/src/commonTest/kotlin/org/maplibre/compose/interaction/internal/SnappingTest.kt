package org.maplibre.compose.interaction.internal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import org.maplibre.compose.interaction.DetentSnap
import org.maplibre.compose.interaction.GestureOptions

class SnappingTest {
  @Test
  fun only_rotation_snaps_by_default_and_a_block_turns_snapping_on() {
    val defaults = GestureOptions.Standard
    assertTrue(defaults.rotate.detent.snap.enabled)
    assertEquals(360.0, defaults.rotate.detent.spacing)
    assertEquals(7.0, defaults.rotate.detent.snap.tolerance)
    assertEquals(300.milliseconds, defaults.rotate.detent.snap.duration)
    assertFalse(defaults.zoom.detent.snap.enabled)
    assertFalse(defaults.pitch.detent.snap.enabled)

    val configured = GestureOptions {
      zoom { detent { snap() } }
      rotate { detent { snap { tolerance = 10.0 } } }
    }
    assertTrue(configured.zoom.detent.snap.enabled)
    assertEquals(0.5, configured.zoom.detent.snap.tolerance)
    assertFalse(configured.zoom.detent.resistance.enabled)
    assertEquals(10.0, configured.rotate.detent.snap.tolerance)

    val disabled = GestureOptions(configured) { rotate { detent { snap { enabled = false } } } }
    assertFalse(disabled.rotate.detent.snap.enabled)
    assertTrue(disabled.rotate.detent.resistance.enabled)
    val restored = GestureOptions(disabled) { rotate { detent { snap() } } }
    assertTrue(restored.rotate.detent.snap.enabled)
    assertEquals(10.0, restored.rotate.detent.snap.tolerance)
  }

  @Test
  fun invalid_snapping_is_rejected() {
    val invalid: List<DetentSnap.Builder.() -> Unit> =
      listOf(
        { tolerance = -1.0 },
        { tolerance = Double.NaN },
        { duration = (-1).milliseconds },
        { duration = Duration.INFINITE },
      )
    for (block in invalid) {
      assertFailsWith<IllegalArgumentException> {
        GestureOptions { rotate { detent { snap(block) } } }
      }
    }
  }
}
