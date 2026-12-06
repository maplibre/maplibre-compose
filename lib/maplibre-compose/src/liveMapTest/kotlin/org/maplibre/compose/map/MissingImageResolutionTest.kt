package org.maplibre.compose.map

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.MissingImageResolver
import org.maplibre.compose.style.PreparedImage
import org.maplibre.compose.style.ResolvedStyleImage
import org.maplibre.compose.testing.MapTestResult
import org.maplibre.compose.testing.createMapFixture
import org.maplibre.compose.testing.runMapTest
import org.maplibre.compose.testing.setImage

/** How the map state calls its [MissingImageResolver] for the images that the engine reports. */
class MissingImageResolutionTest {
  @Test
  fun concurrent_requests_for_one_image_share_one_resolver_call(): MapTestResult = runMapTest {
    createMapFixture().use { fixture ->
      fixture.loadStyle(BaseStyle.Empty)
      val release = CompletableDeferred<Unit>()
      var calls = 0
      fixture.state.missingImageResolver = {
        calls++
        release.await()
        icon()
      }

      val first = assertNotNull(fixture.resolve("icon"))
      val second = assertNotNull(fixture.resolve("icon"))
      assertSame(first, second)
      release.complete(Unit)
      first.await()

      assertEquals(1, calls)
      assertTrue(assertNotNull(fixture.style).imageExists("icon"))
    }
  }

  @Test
  fun a_declined_image_is_not_asked_again_until_the_resolver_is_replaced(): MapTestResult =
    runMapTest {
      createMapFixture().use { fixture ->
        fixture.loadStyle(BaseStyle.Empty)
        var declined = 0
        fixture.state.missingImageResolver = {
          declined++
          null
        }
        assertNotNull(fixture.resolve("icon")).await()
        fixture.resolve("icon")?.await()
        assertEquals(1, declined)

        var answered = 0
        fixture.state.missingImageResolver = {
          answered++
          icon()
        }
        assertNotNull(fixture.resolve("icon")).await()
        assertEquals(1, answered)
        assertTrue(assertNotNull(fixture.style).imageExists("icon"))
      }
    }

  @Test
  fun an_image_set_through_the_style_is_never_resolved(): MapTestResult = runMapTest {
    createMapFixture().use { fixture ->
      fixture.loadStyle(BaseStyle.Empty)
      var calls = 0
      fixture.state.missingImageResolver = {
        calls++
        icon()
      }
      fixture.state.style.setImage("icon", FakeImageBitmap(1, 1))

      assertNull(fixture.resolve("icon"))
      assertEquals(0, calls)
    }
  }

  @Test
  fun switching_styles_cancels_a_suspended_resolver_and_the_new_style_can_resolve_the_same_id():
    MapTestResult = runMapTest {
    createMapFixture().use { fixture ->
      fixture.loadStyle(BaseStyle.Empty)
      val started = CompletableDeferred<Unit>()
      val release = CompletableDeferred<Unit>()
      var cancelled = false
      fixture.state.missingImageResolver = {
        started.complete(Unit)
        try {
          release.await()
          icon()
        } catch (error: CancellationException) {
          cancelled = true
          throw error
        }
      }

      try {
        val pending = assertNotNull(fixture.resolve("icon"))
        started.await()

        fixture.loadStyle(
          BaseStyle.Json(
            """{"version":8,"sources":{},"layers":[{"id":"bg","type":"background"}]}""",
          ),
        )
        assertTrue(pending.isCancelled, "switching styles cancels in-flight image resolution")
        pending.join()

        assertTrue(cancelled, "the suspended resolver observes cancellation")

        var calls = 0
        fixture.state.missingImageResolver = {
          calls++
          icon()
        }
        assertNotNull(fixture.resolve("icon")).await()
        assertEquals(1, calls)
        assertTrue(assertNotNull(fixture.style).imageExists("icon"))
      } finally {
        release.complete(Unit)
      }
    }
  }

  private fun org.maplibre.compose.testing.MapFixture.resolve(id: String) =
    state.styleAuthority.resolveMissingImage(session, id)

  private fun icon() = ResolvedStyleImage(PreparedImage.fromBitmap(FakeImageBitmap(1, 1)))
}
