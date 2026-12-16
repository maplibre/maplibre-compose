package org.maplibre.compose.interaction

import androidx.compose.runtime.Immutable
import org.maplibre.compose.interaction.internal.CameraComponent
import org.maplibre.compose.interaction.internal.GestureCallbacks
import org.maplibre.compose.interaction.internal.InteractionCallbacks
import org.maplibre.compose.internal.formatToString

/** Keeps configuration blocks scoped to their current gesture or interaction component. */
@DslMarker
@Target(AnnotationTarget.CLASS, AnnotationTarget.TYPE)
public annotation class MapInteractionDsl

/**
 * How the app responds to map clicks, feature clicks, and gesture starts.
 *
 * For each kind of click, the map-wide handler ([Builder.onClick], [Builder.onDoubleClick], or
 * [Builder.onLongClick]) runs first. Feature rows with hits run next, front to back, and then the
 * matching unhandled handler. Returning [ClickResult.Consume] from any of them stops the remaining
 * ones.
 *
 * A second tap that quickly follows a tap makes a double tap or starts a quick zoom, not a second
 * click. So the click handlers of a tap wait for the double-tap interval, about 300 ms, and run
 * only if no second tap follows. They run at once, when the pointer lifts, where a second tap could
 * do nothing. Both of these must hold:
 * - No double-click handler would receive the second tap: [Builder.onDoubleClick] and
 *   [Builder.onUnhandledDoubleClick] are not set, and no feature row with features at the tap has a
 *   double-click handler.
 * - The second tap would not zoom the map: [GestureOptions.doubleTap] and
 *   [GestureOptions.quickZoom] are disabled, or [GestureOptions.zoom] is. Or the frontmost feature
 *   row with a click handler and features at the tap leaves `secondTapGestures` of
 *   [FeatureInteractionsBuilder.onClick] false, which is the default: such a row gives up these
 *   gestures on its features, and a second tap on them is another click.
 *
 * [MapInteractions] updates without restarting input in progress. To control which gestures move
 * the camera and how they feel, see [GestureOptions].
 */
@Immutable
public data class MapInteractions
private constructor(
  internal val callbacks: InteractionCallbacks,
  internal val gestureCallbacks: GestureCallbacks,
) {
  /** Edits [from]; omitted callbacks and feature rows inherit. */
  public constructor(
    from: MapInteractions = None,
    block: Builder.() -> Unit,
  ) : this(Builder(from).apply(block))

  private constructor(
    builder: Builder,
  ) : this(builder.buildCallbacks(), builder.buildGestureCallbacks())

  // Callbacks are functions, so only their presence is shown.
  override fun toString(): String =
    formatToString(
      "MapInteractions",
      "callbacks" to
        listOfNotNull(
          callbacks.click?.let { "click" },
          callbacks.unhandledClick?.let { "unhandledClick" },
          callbacks.doubleClick?.let { "doubleClick" },
          callbacks.unhandledDoubleClick?.let { "unhandledDoubleClick" },
          callbacks.longClick?.let { "longClick" },
          callbacks.unhandledLongClick?.let { "unhandledLongClick" },
          gestureCallbacks.onGestureStart?.let { "gestureStart" },
          gestureCallbacks.onStart[CameraComponent.Pan]?.let { "panStart" },
          gestureCallbacks.onStart[CameraComponent.Zoom]?.let { "zoomStart" },
          gestureCallbacks.onStart[CameraComponent.Rotate]?.let { "rotateStart" },
          gestureCallbacks.onStart[CameraComponent.Pitch]?.let { "pitchStart" },
        ),
      "featureRows" to callbacks.features.map { "${it.layerIds}@${it.interactions.hitPadding}" },
    )

  /** Mutable builder for [MapInteractions]. */
  @MapInteractionDsl
  public class Builder internal constructor(from: MapInteractions) {
    private var click = from.callbacks.click
    private var unhandledClick = from.callbacks.unhandledClick
    private var doubleClick = from.callbacks.doubleClick
    private var unhandledDoubleClick = from.callbacks.unhandledDoubleClick
    private var longClick = from.callbacks.longClick
    private var unhandledLongClick = from.callbacks.unhandledLongClick
    private var features = from.callbacks.features

    private var gestureStart = from.gestureCallbacks.onGestureStart
    private var panStart = from.gestureCallbacks.onStart[CameraComponent.Pan]
    private var zoomStart = from.gestureCallbacks.onStart[CameraComponent.Zoom]
    private var rotateStart = from.gestureCallbacks.onStart[CameraComponent.Rotate]
    private var pitchStart = from.gestureCallbacks.onStart[CameraComponent.Pitch]

    /**
     * Runs for each click or tap before any feature row. Return [ClickResult.Pass] to let feature
     * rows receive the click. Null removes the handler.
     *
     * [MapInteractions] describes which taps are clicks at once and which wait for the double-tap
     * interval.
     */
    public fun onClick(handler: ClickHandler?) {
      click = handler
    }

    /**
     * Runs for a click that neither [onClick] nor a feature row consumed, including a click where
     * no feature row has hits. Use it, for example, to clear a selection when the user clicks an
     * empty part of the map. Null removes the handler.
     */
    public fun onUnhandledClick(handler: ClickHandler?) {
      unhandledClick = handler
    }

    /**
     * Runs for each double click or double tap before any feature row. To prevent the map from also
     * zooming on double tap, disable [GestureOptions.doubleTap]. Null removes the handler.
     *
     * While this handler is set, every tap waits for the double-tap interval before it is a click.
     */
    public fun onDoubleClick(handler: ClickHandler?) {
      doubleClick = handler
    }

    /**
     * Runs for a double click that neither [onDoubleClick] nor a feature row consumed. Null removes
     * the handler.
     *
     * While this handler is set, every tap waits for the double-tap interval before it is a click.
     */
    public fun onUnhandledDoubleClick(handler: ClickHandler?) {
      unhandledDoubleClick = handler
    }

    /**
     * Runs for each touch long press or secondary mouse click before any feature row. Null removes
     * the handler.
     */
    public fun onLongClick(handler: ClickHandler?) {
      longClick = handler
    }

    /**
     * Runs for a long click that neither [onLongClick] nor a feature row consumed. Null removes the
     * handler.
     */
    public fun onUnhandledLongClick(handler: ClickHandler?) {
      unhandledLongClick = handler
    }

    /**
     * Replaces the feature rows, which respond to clicks on features of any layer in the style,
     * including base-style layers. Without this block, the rows of `from` are kept.
     */
    public fun features(block: FeatureRowsBuilder.() -> Unit) {
      features = FeatureRowsBuilder().apply(block).rows.toList()
    }

    /**
     * Runs as a gesture starts moving the camera: a drag, a pinch, a scroll, a key, or a gesture
     * passed to [org.maplibre.compose.map.MapState.panBy] and the like. Use it, for example, to
     * stop an app behavior when the user moves the map. To keep following a position while the user
     * zooms or rotates around the camera center, stop following in [onPanStart] instead. A tap that
     * moves nothing doesn't run it. Null removes the handler.
     */
    public fun onGestureStart(block: (() -> Unit)?) {
      gestureStart = block
    }

    /**
     * Runs as a gesture starts panning the camera. A gesture that does not pan doesn't run it. Null
     * removes the handler.
     */
    public fun onPanStart(block: (() -> Unit)?) {
      panStart = block
    }

    /**
     * Runs as a gesture starts zooming the camera. A gesture that does not zoom doesn't run it.
     * Null removes the handler.
     */
    public fun onZoomStart(block: (() -> Unit)?) {
      zoomStart = block
    }

    /**
     * Runs as a gesture starts rotating the camera. A gesture that does not rotate doesn't run it.
     * Null removes the handler.
     */
    public fun onRotateStart(block: (() -> Unit)?) {
      rotateStart = block
    }

    /**
     * Runs as a gesture starts pitching the camera. A gesture that does not pitch doesn't run it.
     * Null removes the handler.
     */
    public fun onPitchStart(block: (() -> Unit)?) {
      pitchStart = block
    }

    internal fun buildCallbacks(): InteractionCallbacks =
      InteractionCallbacks(
        click = click,
        unhandledClick = unhandledClick,
        doubleClick = doubleClick,
        unhandledDoubleClick = unhandledDoubleClick,
        longClick = longClick,
        unhandledLongClick = unhandledLongClick,
        features = features,
      )

    internal fun buildGestureCallbacks(): GestureCallbacks =
      GestureCallbacks(
        onStart =
          buildMap {
            panStart?.let { put(CameraComponent.Pan, it) }
            zoomStart?.let { put(CameraComponent.Zoom, it) }
            rotateStart?.let { put(CameraComponent.Rotate, it) }
            pitchStart?.let { put(CameraComponent.Pitch, it) }
          },
        onGestureStart = gestureStart,
      )
  }

  public companion object {
    /** No callbacks and no feature rows. */
    public val None: MapInteractions =
      MapInteractions(callbacks = InteractionCallbacks(), gestureCallbacks = GestureCallbacks())
  }
}
