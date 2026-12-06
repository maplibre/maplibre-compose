package org.maplibre.compose.map

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.maplibre.compose.map.internal.FrameClockPacer

class FrameClockPacerTest {
  /** Frame times of a 120 Hz display over one second, each up to 0.3 ms off. */
  private val frames120Hz =
    List(120) { i ->
      val jitter = if (i % 2 == 0) 300_000L else -300_000L
      i * 1_000_000_000L / 120 + jitter
    }

  private fun allowedFrames(maximumFps: Int?, frames: List<Long> = frames120Hz): Int {
    val pacer = FrameClockPacer()
    return frames.count { time ->
      pacer.allows(time, maximumFps).also { allowed ->
        if (allowed) pacer.rendered(time, maximumFps)
      }
    }
  }

  @Test
  fun no_cap_allows_every_frame() {
    assertEquals(120, allowedFrames(null))
    assertEquals(120, allowedFrames(0))
  }

  @Test
  fun a_cap_at_the_display_rate_allows_every_frame_despite_jitter() {
    assertEquals(120, allowedFrames(120))
  }

  @Test
  fun a_cap_below_the_display_rate_allows_its_rate() {
    assertEquals(90, allowedFrames(90))
    assertEquals(60, allowedFrames(60))
    assertEquals(30, allowedFrames(30))
  }

  @Test
  fun a_frame_after_an_idle_spell_starts_the_grid_again() {
    val pacer = FrameClockPacer()
    assertTrue(pacer.allows(0, 30))
    pacer.rendered(0, 30)
    // Half a period later is too early, but a frame after a long pause is allowed at once.
    assertEquals(false, pacer.allows(16_666_666, 30))
    assertTrue(pacer.allows(5_000_000_000, 30))
    pacer.rendered(5_000_000_000, 30)
    assertEquals(false, pacer.allows(5_016_666_666, 30))
    assertTrue(pacer.allows(5_033_333_333, 30))
  }

  @Test
  fun a_frame_that_does_not_render_does_not_charge_the_cap() {
    val pacer = FrameClockPacer()
    assertTrue(pacer.allows(0, 1))
    // No rendered() call: the very next display frame is still allowed.
    assertTrue(pacer.allows(16_666_666, 1))
    pacer.rendered(16_666_666, 1)
    assertEquals(false, pacer.allows(33_333_333, 1))
  }

  @Test
  fun raising_the_cap_takes_effect_on_the_next_frame() {
    val pacer = FrameClockPacer()
    assertTrue(pacer.allows(0, 1))
    pacer.rendered(0, 1)
    assertEquals(false, pacer.allows(16_666_666, 1))
    // Raising the cap rebases the grid instead of waiting out the old 1-second deadline.
    assertTrue(pacer.allows(33_333_333, 60))
    pacer.rendered(33_333_333, 60)
    assertTrue(pacer.allows(50_000_000, 60))
  }
}
