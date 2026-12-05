package org.maplibre.compose.interaction.internal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import org.maplibre.compose.interaction.MapInteractions
import org.maplibre.compose.interaction.SnappingBuilder

class SnappingTest {
  @Test
  fun only_rotation_snaps_by_default_and_a_block_turns_snapping_on() {
    val defaults = MapInteractions.Standard.camera.settings
    assertTrue(defaults.rotate.snapping.enabled)
    assertEquals(360.0, defaults.rotate.snapping.spacing)
    assertEquals(7.0, defaults.rotate.snapping.tolerance)
    assertEquals(300.milliseconds, defaults.rotate.snapping.duration)
    assertFalse(defaults.zoom.snapping.enabled)
    assertFalse(defaults.pitch.snapping.enabled)

    val configured = MapInteractions {
      camera {
        zoom { snapping() }
        rotate { snapping { offset = 32.0 } }
      }
    }
    assertTrue(configured.camera.settings.zoom.snapping.enabled)
    assertEquals(0.5, configured.camera.settings.zoom.snapping.tolerance)
    assertEquals(32.0, configured.camera.settings.rotate.snapping.offset)

    val disabled =
      MapInteractions(configured) { camera { rotate { snapping { enabled = false } } } }
    assertFalse(disabled.camera.settings.rotate.snapping.enabled)
    val restored = MapInteractions(disabled) { camera { rotate { snapping() } } }
    assertTrue(restored.camera.settings.rotate.snapping.enabled)
    assertEquals(32.0, restored.camera.settings.rotate.snapping.offset)
  }

  @Test
  fun invalid_snapping_is_rejected() {
    val invalid: List<SnappingBuilder.() -> Unit> =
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
      assertFailsWith<IllegalArgumentException> {
        MapInteractions { camera { rotate { snapping(block) } } }
      }
    }
  }
}
