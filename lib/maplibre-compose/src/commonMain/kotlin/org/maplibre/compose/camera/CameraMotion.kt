package org.maplibre.compose.camera

import androidx.compose.runtime.Immutable

/**
 * Whether a gesture or camera animation is in progress in the engine.
 *
 * A gesture counts from the press through any glide, spring, or snap after release, so a loop that
 * checks [gestureInProgress] leaves a held finger alone. [animationInProgress] covers programmatic
 * animations as well as a gesture's glide, spring, or snap.
 */
@Immutable
public data class CameraMotion
internal constructor(
  /** Whether a gesture, or the glide, spring, or snap after it, is in progress. */
  public val gestureInProgress: Boolean,
  /** Whether any camera animation, including a gesture's glide, spring, or snap, is in progress. */
  public val animationInProgress: Boolean,
) {
  /** Whether either a gesture or a camera animation is in progress. */
  public val inProgress: Boolean
    get() = gestureInProgress || animationInProgress

  internal companion object {
    val Resting: CameraMotion = CameraMotion(gestureInProgress = false, animationInProgress = false)
    private val GestureOnly: CameraMotion =
      CameraMotion(gestureInProgress = true, animationInProgress = false)
    private val AnimationOnly: CameraMotion =
      CameraMotion(gestureInProgress = false, animationInProgress = true)
    private val GestureAndAnimation: CameraMotion =
      CameraMotion(gestureInProgress = true, animationInProgress = true)

    fun of(gestureInProgress: Boolean, animationInProgress: Boolean): CameraMotion =
      when {
        gestureInProgress && animationInProgress -> GestureAndAnimation
        gestureInProgress -> GestureOnly
        animationInProgress -> AnimationOnly
        else -> Resting
      }
  }
}
