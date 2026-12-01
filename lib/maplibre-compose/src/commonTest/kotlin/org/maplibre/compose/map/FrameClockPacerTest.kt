package org.maplibre.compose.map

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FrameClockPacerTest {
  /** Frame times of a 120 Hz display over one second, each up to 0.3 ms off. */
  private val frames120Hz =
    List(120) { i ->
      val jitter = if (i % 2 == 0) 300_000L else -300_000L
      i * 1_000_000_000L / 120 + jitter
    }

  private fun allowedFrames(maximumFps: Int?, frames: List<Long> = frames120Hz): Int {
    val pacer = FrameClockPacer()
    return frames.count { pacer.allows(it, maximumFps) }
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
    // Half a period later is too early, but a frame after a long pause is allowed at once.
    assertEquals(false, pacer.allows(16_666_666, 30))
    assertTrue(pacer.allows(5_000_000_000, 30))
    assertEquals(false, pacer.allows(5_016_666_666, 30))
    assertTrue(pacer.allows(5_033_333_333, 30))
  }

  @Test
  fun a_frame_drawn_between_frames_takes_the_next_frame_place() {
    val pacer = FrameClockPacer()
    pacer.drewBetweenFrames()
    // The next frame anchors the grid without drawing, so the cap holds after the resize.
    assertEquals(false, pacer.allows(0, 30))
    assertEquals(false, pacer.allows(16_666_666, 30))
    assertTrue(pacer.allows(33_333_333, 30))
  }
}
