package org.maplibre.compose.interaction

import androidx.compose.runtime.Immutable
import org.maplibre.compose.interaction.internal.CameraConfiguration
import org.maplibre.compose.interaction.internal.InteractionCallbacks
import org.maplibre.compose.internal.formatToString

/** Keeps configuration blocks scoped to their current input or camera component. */
@DslMarker
@Target(AnnotationTarget.CLASS, AnnotationTarget.TYPE)
public annotation class MapInteractionDsl

/**
 * Which camera movements the user's gestures may make, how they settle, and how the app responds to
 * clicks. MapLibre recognizes the gestures, so each one does the same thing on every map. Callbacks
 * can update without restarting input. Changes to permissions or tuning cancel input in progress.
 */
@Immutable
public data class MapInteractions
private constructor(
  internal val camera: CameraConfiguration,
  internal val callbacks: InteractionCallbacks,
) {
  /** Edits [from]; omitted settings inherit. */
  public constructor(
    from: MapInteractions = Standard,
    block: Builder.() -> Unit,
  ) : this(Builder(from).apply(block))

  private constructor(
    builder: Builder,
  ) : this(builder.cameraBuilder.build(), builder.callbacksBuilder.build())

  // Callbacks are functions, so only their presence is shown.
  override fun toString(): String =
    formatToString(
      "MapInteractions",
      "camera" to camera.settings,
      "onGestureStart" to (camera.onGestureStart != null),
      "callbacks" to
        listOfNotNull(
          callbacks.click?.let { "click" },
          callbacks.unhandledClick?.let { "unhandledClick" },
          callbacks.doubleClick?.let { "doubleClick" },
          callbacks.unhandledDoubleClick?.let { "unhandledDoubleClick" },
          callbacks.longClick?.let { "longClick" },
          callbacks.unhandledLongClick?.let { "unhandledLongClick" },
        ),
      "featureRows" to callbacks.features.map { "${it.layerIds}@${it.interactions.hitPadding}" },
    )

  /** Mutable builder for [MapInteractions]. */
  @MapInteractionDsl
  public class Builder internal constructor(from: MapInteractions) {
    internal val cameraBuilder = CameraBuilder(from.camera)
    internal val callbacksBuilder = InteractionCallbacksBuilder(from.callbacks)

    /** Configures camera gesture, mouse, and keyboard controls. */
    public fun camera(block: CameraBuilder.() -> Unit) {
      cameraBuilder.apply(block)
    }

    /** Configures map-wide click callbacks and feature click rows. */
    public fun callbacks(block: InteractionCallbacksBuilder.() -> Unit) {
      callbacksBuilder.apply(block)
    }
  }

  public companion object {
    /** Every camera movement allowed, with no callbacks. */
    public val Standard: MapInteractions =
      MapInteractions(camera = CameraConfiguration(), callbacks = InteractionCallbacks())

    /** No camera movement allowed and no callbacks. */
    public val None: MapInteractions =
      MapInteractions(Standard) {
        camera {
          pan { enabled = false }
          zoom { enabled = false }
          rotate { enabled = false }
          pitch { enabled = false }
        }
      }
  }
}
