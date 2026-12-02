package org.maplibre.compose.map

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.maplibre.compose.camera.CameraAnimation
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.testing.MapTestResult
import org.maplibre.compose.testing.createMapFixture
import org.maplibre.compose.testing.runMapTest
import org.maplibre.spatialk.geojson.Position

/** MapLibre translates engine events into the [MapEvent] catalog. */
class EngineEventTest {

  @Test
  fun a_loaded_style_is_reported_once(): MapTestResult = runMapTest {
    createMapFixture().use { fixture ->
      fixture.loadStyle(BaseStyle.Empty)

      assertEquals(1, fixture.engineEvents.count { it is MapEvent.StyleLoaded })
    }
  }

  @Test
  fun an_unreachable_style_reports_a_failure_with_a_reason(): MapTestResult = runMapTest {
    createMapFixture().use { fixture ->
      fixture.session.setBaseStyle(BaseStyle.Uri(UnreachableStyleUri))
      fixture.pumpUntil("the style load to fail") {
        fixture.engineEvents.any { it is MapEvent.StyleLoadFailed }
      }

      val failures = fixture.engineEvents.filterIsInstance<MapEvent.StyleLoadFailed>()
      assertEquals(1, failures.size)
      assertTrue(failures.single().reason.isNotBlank())
    }
  }

  @Test
  fun a_rendered_map_reports_frames_and_an_idle(): MapTestResult = runMapTest {
    createMapFixture().use { fixture ->
      fixture.loadStyle(BaseStyle.Empty)
      fixture.awaitMapReady()
      fixture.settle()

      val frames = fixture.engineEvents.filterIsInstance<MapEvent.FrameRendered>()
      assertTrue(frames.isNotEmpty(), "no frame was reported")
      assertNotNull(frames.first().stats)
      assertTrue(fixture.engineEvents.any { it is MapEvent.Idle }, "no idle was reported")
    }
  }

  @Test
  fun an_animated_camera_reports_a_complete_move(): MapTestResult = runMapTest {
    createMapFixture().use { fixture ->
      fixture.loadStyle(BaseStyle.Empty)
      fixture.awaitMapReady()
      fixture.settle()
      fixture.engineEvents.clear()

      fixture.awaitWhileRendering("the camera animation to finish") {
        fixture.session.animateCamera(
          Destination.toCameraUpdate(),
          CameraAnimation.Fly { duration = AnimationDuration },
        )
      }

      val started = fixture.engineEvents.indexOfFirst { it is MapEvent.CameraMoveStarted }
      val ended = fixture.engineEvents.indexOfLast { it is MapEvent.CameraMoveEnded }
      assertTrue(started >= 0, "no camera move started: ${fixture.engineEvents}")
      assertTrue(ended > started, "no camera move ended after it started: ${fixture.engineEvents}")
      assertTrue(
        fixture.engineEvents.subList(started, ended).any { it is MapEvent.CameraMoved },
        "the move reported no progress: ${fixture.engineEvents}",
      )

      val animated = (fixture.engineEvents[started] as MapEvent.CameraMoveStarted).animated
      assertEquals(true, animated)
    }
  }

  private companion object {
    const val UnreachableStyleUri: String = "https://example.invalid/style.json"

    val Destination = CameraPosition(center = Position(10.0, 10.0), zoom = 4.0)

    val AnimationDuration = 1.seconds
  }
}
