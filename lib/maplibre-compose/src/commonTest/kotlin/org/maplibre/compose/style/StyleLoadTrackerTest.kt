package org.maplibre.compose.style

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.maplibre.compose.style.internal.StyleIdentity
import org.maplibre.compose.style.internal.StyleLoadTracker
import org.maplibre.compose.style.internal.StylePresentation

class StyleLoadTrackerTest {
  @Test
  fun initial_presentation_waits_for_load_and_reconciliation() {
    val tracker = StyleLoadTracker()
    val identity = StyleIdentity.create()
    assertTrue(tracker.loaded(tracker.requestId, identity))
    assertEquals(StylePresentation.Hidden, tracker.presentation)
    assertFalse(tracker.isReady)

    assertTrue(tracker.reconciled(identity))
    assertEquals(StylePresentation.Live, tracker.presentation)
    assertTrue(tracker.isReady)
    assertFalse(
      tracker.reconciled(identity),
      "readiness is reported only once per initialization",
    )
  }

  @Test
  fun replacement_retains_the_frame_until_content_is_complete() {
    val tracker = StyleLoadTracker()
    val first = StyleIdentity.create()
    assertTrue(tracker.loaded(tracker.requestId, first))
    assertTrue(tracker.reconciled(first))

    val replacement = tracker.request()
    assertEquals(StylePresentation.Retained, tracker.presentation)
    val second = StyleIdentity.create()
    assertTrue(tracker.loaded(replacement, second))
    assertEquals(StylePresentation.Retained, tracker.presentation)
    assertTrue(tracker.reconciled(second))
    assertEquals(StylePresentation.Live, tracker.presentation)
    assertTrue(tracker.isReady)

    assertFalse(tracker.reconciled(second), "ordinary updates do not repeat readiness")
    assertEquals(StylePresentation.Live, tracker.presentation)
  }

  @Test
  fun failed_reconciliation_can_recover_with_a_new_revision() {
    val tracker = StyleLoadTracker()
    val identity = StyleIdentity.create()
    assertTrue(tracker.loaded(tracker.requestId, identity))
    assertTrue(tracker.reconciled(identity))
    tracker.failed(identity)
    assertEquals(StylePresentation.Hidden, tracker.presentation)
    assertFalse(tracker.isReady)
    assertTrue(tracker.reconciled(identity))
    assertEquals(StylePresentation.Live, tracker.presentation)
  }

  @Test
  fun a_new_presentation_or_engine_waits_for_current_content() {
    val tracker = StyleLoadTracker()
    val identity = StyleIdentity.create()
    assertTrue(tracker.loaded(tracker.requestId, identity))
    assertTrue(tracker.reconciled(identity))
    tracker.resetPresentation()
    assertEquals(StylePresentation.Hidden, tracker.presentation)
    assertTrue(tracker.reconciled(identity))
    assertEquals(StylePresentation.Live, tracker.presentation)

    tracker.engineBecameUnavailable()
    assertEquals(StylePresentation.Hidden, tracker.presentation)
  }
}
