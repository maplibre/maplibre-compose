package org.maplibre.compose.interaction.internal

import androidx.compose.runtime.mutableStateOf
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import org.maplibre.compose.mlnffi.BridgeMapFixture
import org.maplibre.compose.style.MlnFfiStyleBinding
import org.maplibre.compose.testing.runMapTest

class MapClickTargetDetachTest {
  @Test
  fun a_waiting_click_target_cancels_promptly_when_the_presentation_detaches() = runMapTest {
    BridgeMapFixture.create(present = false).use { fixture ->
      val state = fixture.state
      val token = state.reservePresentation()
      fixture.session.beginPresentationAttachment()
      state.publishPresentation(token, fixture.session)
      // The style stays loading: nothing reconciles a composition into it.
      val target =
        assertNotNull(state.captureClickTarget(mutableStateOf<MlnFfiStyleBinding?>(null)))
      val waiting = async(start = CoroutineStart.UNDISPATCHED) { target.layerOrder() }
      yield()
      assertFalse(waiting.isCompleted, "layerOrder waits while the style has not loaded")

      state.releasePresentation(token, fixture.session)

      assertNotNull(
        withTimeoutOrNull(5.seconds) { waiting.join() },
        "detaching cancels a waiting click",
      )
      assertTrue(waiting.isCancelled)
      assertFalse(target.isCurrent)
    }
  }
}
