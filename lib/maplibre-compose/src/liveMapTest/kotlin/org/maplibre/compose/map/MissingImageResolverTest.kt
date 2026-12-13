package org.maplibre.compose.map

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import org.maplibre.compose.camera.CameraUpdate
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.PreparedImage
import org.maplibre.compose.style.ResolvedStyleImage
import org.maplibre.compose.testing.MapFixture
import org.maplibre.compose.testing.MapTestResult
import org.maplibre.compose.testing.MissingIconId
import org.maplibre.compose.testing.RecordingList
import org.maplibre.compose.testing.RgbaPixel
import org.maplibre.compose.testing.createMapFixture
import org.maplibre.compose.testing.missingIconStyle
import org.maplibre.compose.testing.pumpUntilPixel
import org.maplibre.compose.testing.runMapTest
import org.maplibre.compose.testing.setImage
import org.maplibre.spatialk.geojson.Position

/** MapLibre asks [MapState.missingImageResolver] for an image that the style draws and lacks. */
class MissingImageResolverTest {

  @Test
  fun a_delayed_resolved_image_is_drawn(): MapTestResult = runMapTest {
    createMapFixture().use { fixture ->
      val requested = CompletableDeferred<Unit>()
      val release = CompletableDeferred<Unit>()
      fixture.state.missingImageResolver = {
        requested.complete(Unit)
        release.await()
        ResolvedStyleImage.fromPainter(ColorPainter(Color.Red), Density(1f), LayoutDirection.Ltr)
      }
      fixture.loadStyle(BaseStyle.Json(missingIconStyle()))
      fixture.pumpUntil("the missing image request") { requested.isCompleted }
      fixture.settle()
      assertFalse(fixture.readPixel(256, 256).isNear(RgbaPixel(255, 0, 0, 255)))
      release.complete(Unit)
      assertNotNull(fixture.style)
      fixture.pumpUntil("the delayed image to reach the style") {
        fixture.state.style.images.get(MissingIconId) != null
      }
      fixture.pumpUntilPixel("the delayed icon to be drawn", 256, 256, RgbaPixel(255, 0, 0, 255))
    }
  }

  @Test
  fun an_image_registered_after_missing_layout_is_drawn(): MapTestResult = runMapTest {
    createMapFixture().use { fixture ->
      val requested = CompletableDeferred<Unit>()
      fixture.state.missingImageResolver = {
        requested.complete(Unit)
        null
      }
      fixture.loadStyle(BaseStyle.Json(missingIconStyle()))
      fixture.pumpUntil("the declined missing image request") { requested.isCompleted }
      fixture.settle()
      assertFalse(fixture.readPixel(256, 256).isNear(RgbaPixel(255, 0, 0, 255)))
      val image =
        ResolvedStyleImage.fromPainter(ColorPainter(Color.Red), Density(1f), LayoutDirection.Ltr)
      fixture.state.style.images.set(MissingIconId, image)
      fixture.pumpUntilPixel(
        "the late registered icon to be drawn",
        256,
        256,
        RgbaPixel(255, 0, 0, 255),
      )
    }
  }

  @Test
  fun a_resolved_image_reaches_the_style(): MapTestResult = runMapTest {
    createMapFixture().use { fixture ->
      val requests = RecordingList<String>()
      fixture.state.missingImageResolver = { request ->
        requests += request.id
        ResolvedStyleImage.fromPainter(ColorPainter(Color.Red), Density(1f), LayoutDirection.Ltr)
      }

      fixture.loadStyle(BaseStyle.Json(missingIconStyle()))
      assertNotNull(fixture.style)
      fixture.pumpUntil("the resolved image to reach the style", timeout = 20.seconds) {
        fixture.state.style.images.get(MissingIconId) != null
      }
      fixture.settle()

      assertEquals(listOf(MissingIconId), requests.toList(), "the resolver ran more than once")
      fixture.state.style.images[MissingIconId]!!.asMutable!!.remove()
    }
  }

  @Test
  fun an_image_removed_by_the_engine_is_resolved_again(): MapTestResult = runMapTest {
    createMapFixture().use { fixture ->
      val requests = RecordingList<String>()
      fixture.state.missingImageResolver = { request ->
        requests += request.id
        ResolvedStyleImage(PreparedImage.fromBitmap(ImageBitmap(1, 1)))
      }
      fixture.loadStyle(BaseStyle.Json(missingIconStyle()))
      assertNotNull(fixture.style)
      fixture.pumpUntil("the first resolution to reach the style") {
        fixture.state.style.images.get(MissingIconId) != null
      }
      fixture.settle()

      // Bypass Compose's ownership records, as Native does when evicting unused images.
      val style = checkNotNull(fixture.style)
      style.run { style.removeImage(MissingIconId) }
      fixture.state.moveCamera(
        CameraUpdate(center = Position(0.0, 0.0), zoom = 4.0),
      )
      fixture.pumpUntil("the removed image to be requested and restored") {
        requests.size >= 2 && fixture.state.style.images.get(MissingIconId) != null
      }
      fixture.settle()
      assertEquals(listOf(MissingIconId, MissingIconId), requests.toList())
    }
  }

  @Test
  fun a_reloaded_style_asks_the_resolver_again(): MapTestResult = runMapTest {
    createMapFixture().use { fixture ->
      val requests = RecordingList<String>()
      fixture.state.missingImageResolver = { request ->
        requests += request.id
        ResolvedStyleImage(PreparedImage.fromBitmap(ImageBitmap(1, 1)))
      }

      fixture.loadStyle(BaseStyle.Json(missingIconStyle()))
      assertNotNull(fixture.style)
      fixture.pumpUntil("the first resolution to reach the style", timeout = 20.seconds) {
        fixture.state.style.images.get(MissingIconId) != null
      }
      fixture.settle()

      // The name differs because the native fixture times out reloading identical style JSON.
      fixture.loadStyle(BaseStyle.Json(missingIconStyle(name = "missing icon again")))
      assertNotNull(fixture.style)
      fixture.pumpUntil("the resolved image to reach the reloaded style", timeout = 20.seconds) {
        fixture.state.style.images.get(MissingIconId) != null
      }
      fixture.settle()

      assertEquals(listOf(MissingIconId, MissingIconId), requests.toList())
      fixture.state.style.images[MissingIconId]!!.asMutable!!.remove()
    }
  }

  @Test
  fun a_replacement_resolver_answers_an_id_the_first_declined(): MapTestResult = runMapTest {
    createMapFixture().use { fixture ->
      val declined = RecordingList<String>()
      val supplied = RecordingList<String>()
      fixture.state.missingImageResolver = { request ->
        declined += request.id
        null
      }

      fixture.loadStyle(BaseStyle.Json(missingIconStyle()))
      fixture.pumpUntil("the missing icon to be declined", timeout = 20.seconds) {
        declined.size == 1
      }
      fixture.settle()
      assertNull(
        fixture.state.style.images[MissingIconId],
        "a declined image reached the style",
      )

      fixture.state.missingImageResolver = { request ->
        supplied += request.id
        ResolvedStyleImage(PreparedImage.fromBitmap(ImageBitmap(1, 1)))
      }
      // MapLibre asks once per tile parse, so a new zoom is what puts the request in front of
      // the replacement resolver.
      fixture.state.moveCamera(
        CameraUpdate(center = Position(0.0, 0.0), zoom = 4.0),
      )
      assertNotNull(fixture.style)
      fixture.pumpUntil(
        "the replacement resolver's image to reach the style",
        timeout = 20.seconds,
      ) {
        fixture.state.style.images.get(MissingIconId) != null
      }
      fixture.settle()

      assertEquals(listOf(MissingIconId), supplied.toList())
      assertEquals(listOf(MissingIconId), declined.toList(), "the replaced resolver ran again")
      fixture.state.style.images[MissingIconId]!!.asMutable!!.remove()
    }
  }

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

  private fun MapFixture.resolve(id: String) = state.styleAuthority.resolveMissingImage(session, id)

  private fun icon() = ResolvedStyleImage(PreparedImage.fromBitmap(FakeImageBitmap(1, 1)))
}
