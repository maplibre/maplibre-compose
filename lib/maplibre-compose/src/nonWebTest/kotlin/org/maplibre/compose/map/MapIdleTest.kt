package org.maplibre.compose.map

import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import org.maplibre.compose.map.internal.BridgeMapFixture
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.testing.runMapTest

/**
 * Proves a map that has finished its work stops asking to be drawn. FFI frames are requested rather
 * than continuous, so a map nobody is touching should draw nothing at all. The fixture draws only
 * when the session asks, so [BridgeMapFixture.countFramesOver] counts the frames the map requested.
 */
class MapIdleTest {

  @Test
  fun a_settled_empty_map_asks_for_no_further_frames() = runMapTest {
    BridgeMapFixture.create().use { fixture ->
      fixture.loadStyle(BaseStyle.Empty)
      fixture.awaitRendered()
      fixture.awaitSettled()

      val drawn = fixture.countFramesOver(IdleWindow)
      assertTrue(
        drawn <= IdleFrameAllowance,
        "A settled map drew $drawn frames across $IdleWindow with nothing asking it to.",
      )
    }
  }

  @Test
  fun reading_style_contents_does_not_request_a_frame() = runMapTest {
    BridgeMapFixture.create().use { fixture ->
      fixture.loadStyle(BaseStyle.Empty)
      fixture.awaitRendered()
      fixture.awaitSettled()

      val style = requireNotNull(fixture.style)
      val _ = style.sources().keys.mapNotNull { style.getSource(it) }
      style.layerSummaries()
      style.getSource("missing")
      style.layerProperty("missing", "type")

      val drawn = fixture.countFramesOver(IdleWindow)
      assertTrue(
        drawn <= IdleFrameAllowance,
        "Style reads made a settled map draw $drawn frames across $IdleWindow.",
      )
    }
  }

  /**
   * While no host frame drives it, MapLibre Native advances a camera transition from each finished
   * frame, so it draws frames on its own; one that ends without clearing that request leaves the
   * map drawing forever.
   */
  @Test
  fun a_map_asks_for_no_further_frames_once_its_camera_stops() = runMapTest {
    BridgeMapFixture.create().use { fixture ->
      fixture.loadStyle(BaseStyle.Empty)
      fixture.awaitRendered()
      fixture.session.setCameraPosition(
        fixture.session.getCameraPosition().copy(zoom = 4.0, bearing = 30.0),
      )
      fixture.awaitSettled()

      val drawn = fixture.countFramesOver(IdleWindow)
      assertTrue(
        drawn <= IdleFrameAllowance,
        "A map drew $drawn frames across $IdleWindow after its camera came to rest.",
      )
    }
  }

  private companion object {
    /** How long the map is watched for after it has settled. */
    val IdleWindow: Duration = 3.seconds

    /**
     * Frames a settled map may still draw across the window. Not zero, because settling is observed
     * rather than announced: work in flight when the quiet period elapses can still land a frame.
     */
    const val IdleFrameAllowance = 2
  }
}
