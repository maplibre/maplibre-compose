package org.maplibre.compose.map

import androidx.compose.runtime.Immutable
import kotlin.jvm.JvmInline
import kotlin.time.Duration
import org.maplibre.compose.style.MapStyleState
import org.maplibre.compose.style.StyleLoadState

/**
 * One fact reported by the MapLibre engine behind a map.
 *
 * Values may be added in minor releases; use an `else` branch when matching.
 */
@Immutable
public sealed interface MapEvent {

  /**
   * The engine parsed the base style. The composition applies after this, so
   * [MapStyleState.loadState] reaches [StyleLoadState.Ready] later.
   */
  public data object StyleLoaded : MapEvent

  /**
   * The engine could not load the base style.
   *
   * @property reason The engine's failure text, or a message from this library when the engine
   *   reports none.
   */
  public data class StyleLoadFailed internal constructor(val reason: String) : MapEvent

  /**
   * The engine could not asynchronously install GeoJSON data on [sourceId].
   *
   * The source retains its previously installed data, or remains empty if its initial data failed.
   * Superseded submissions and removed sources do not report failures. This event belongs to the
   * loaded base style that accepted the submission. URL loading errors are not reported here.
   */
  public data class SourceDataFailed
  internal constructor(val sourceId: String, val cause: Throwable) : MapEvent

  /** The engine finished every pending load and render, and has nothing more to draw. */
  public data object Idle : MapEvent

  /**
   * A gesture started moving the camera: a drag, a pinch, a scroll, a key, or a gesture passed to
   * [MapState.panBy] and the like. Fires once per gesture, at the same point as
   * [org.maplibre.compose.interaction.MapInteractions.Builder.onGestureStart], and does not fire
   * for a tap that moves nothing.
   */
  public data object GestureStarted : MapEvent

  /**
   * The engine started one camera change. A drag reports one change per pointer move.
   *
   * @property animated True for an animated transition and false for an immediate change.
   */
  public data class CameraMoveStarted internal constructor(val animated: Boolean) : MapEvent

  /** The camera reached a new value inside a change that [CameraMoveStarted] began. */
  public data object CameraMoved : MapEvent

  /**
   * The engine finished one camera change.
   *
   * @property animated True for an animated transition and false for an immediate change.
   */
  public data class CameraMoveEnded internal constructor(val animated: Boolean) : MapEvent

  /**
   * The engine finished rendering one frame.
   *
   * @property stats The engine's measurements for the frame.
   */
  public data class FrameRendered internal constructor(val stats: RenderStats) : MapEvent
}

/** Keeps [MapEvent] open: callers' `when` needs an `else` branch. The library never emits it. */
internal data object UnspecifiedMapEvent : MapEvent

/** The engine's measurements of one rendered frame. */
public data class RenderStats
internal constructor(
  public val mode: Mode,
  /** Whether the engine needs another frame to finish work this one started. */
  public val needsRepaint: Boolean,
  /** Whether symbol placement changed during the frame. */
  public val placementChanged: Boolean,
  /** Time the engine spent encoding this frame's draw commands. */
  public val encodingTime: Duration,
  /** Time the engine spent rendering this frame. */
  public val renderingTime: Duration,
  /** Frames the engine has rendered, including this one. */
  public val frameCount: Long,
  /** Draw calls the engine issued for this frame. */
  public val drawCallCount: Long,
  /** Draw calls the engine has issued, including this frame's. */
  public val totalDrawCallCount: Long,
) {
  /**
   * Whether everything the frame needed had loaded when the engine drew it.
   *
   * Values may be added in minor releases; use an `else` branch when matching.
   *
   * @property value The engine's name for the mode, such as `Full`. A mode that has no name here
   *   holds the number that the engine reports, as decimal text.
   */
  @Immutable
  @JvmInline
  public value class Mode internal constructor(public val value: String) {
    public companion object {
      /** The engine drew before every tile and image the frame needed had loaded. */
      public val Partial: Mode = Mode("Partial")

      /** The engine drew with everything the frame needed. */
      public val Full: Mode = Mode("Full")
    }
  }
}
