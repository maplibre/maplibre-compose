package org.maplibre.compose.style

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.time.Duration.Companion.milliseconds
import org.maplibre.compose.map.RenderOptions
import org.maplibre.compose.style.internal.scaledBy
import org.maplibre.compose.style.internal.systemAnimatorDurationScale
import org.maplibre.compose.testing.MapTestResult
import org.maplibre.compose.testing.createMapFixture
import org.maplibre.compose.testing.runMapTest

class PlacementTransitionsTest {
  @Test
  fun placement_transitions_follow_render_options_and_persist_across_style_changes():
    MapTestResult = runMapTest {
    createMapFixture().use { fixture ->
      fixture.loadStyle(BaseStyle.Json("""{"version":8,"sources":{},"layers":[]}"""))
      val map = assertNotNull(fixture.session.mapForTest)
      assertEquals(true, map.getSnapshot().transitions.enablePlacementTransitions)

      fixture.session.setRenderSettings(RenderOptions { placementTransitions = false })
      // Fence behind the queued setOptions command before reading the snapshot.
      map.getCamera().await()
      assertEquals(false, map.getSnapshot().transitions.enablePlacementTransitions)

      val transition = fixture.state.style.transition
      transition.set(TransitionOptions(duration = 10.milliseconds))
      assertEquals(
        TransitionOptions(duration = 10.milliseconds).scaledBy(systemAnimatorDurationScale()),
        transition.get(),
      )
      assertEquals(false, map.getSnapshot().transitions.enablePlacementTransitions)

      // Map-level placement transitions persist across base-style reloads.
      fixture.loadStyle(
        BaseStyle.Json("""{"version":8,"name":"reloaded","sources":{},"layers":[]}"""),
      )
      assertEquals(false, map.getSnapshot().transitions.enablePlacementTransitions)

      fixture.session.setRenderSettings(RenderOptions.Standard)
      map.getCamera().await()
      assertEquals(true, map.getSnapshot().transitions.enablePlacementTransitions)
    }
  }
}
