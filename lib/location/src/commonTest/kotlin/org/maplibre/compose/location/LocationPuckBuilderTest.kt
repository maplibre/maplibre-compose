package org.maplibre.compose.location

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import org.maplibre.compose.style.TransitionOptions

class LocationPuckBuilderTest {
  @Test
  fun location_puck_builder_cascades_transitions() {
    val loc = TransitionOptions(duration = 300.milliseconds)
    val bear = TransitionOptions(duration = 150.milliseconds)

    val inherited = LocationPuckLayerBuilder().apply { locationTransition = loc }
    assertEquals(loc, inherited.bearingTransition)
    assertEquals(loc, inherited.accuracyRadiusTransition)
    assertEquals(loc, inherited.bearingAccuracyTransition)

    val partial =
      LocationPuckLayerBuilder().apply {
        locationTransition = loc
        bearingTransition = bear
      }
    assertEquals(bear, partial.bearingTransition)
    assertEquals(loc, partial.accuracyRadiusTransition)
    assertEquals(bear, partial.bearingAccuracyTransition)
  }

  @Test
  fun location_puck_interactions_reject_negative_or_non_finite_padding() {
    for (padding in listOf((-1).dp, Float.NaN.dp, Float.POSITIVE_INFINITY.dp)) {
      val error =
        assertFailsWith<IllegalArgumentException> {
          LocationPuckInteractionsBuilder().hitPadding = padding
        }
      assertTrue("was $padding" in error.message.orEmpty(), error.message)
    }
  }
}
