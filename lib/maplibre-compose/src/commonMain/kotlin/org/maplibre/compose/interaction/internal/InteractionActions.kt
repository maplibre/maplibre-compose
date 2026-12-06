package org.maplibre.compose.interaction.internal

import androidx.compose.runtime.Immutable

/**
 * A camera step or [FocusAction] command that a key performs. Camera actions require the map to be
 * engaged. A camera key press moves one step; holding the key continues movement. Focus commands
 * execute on key press without camera motion.
 */
@Immutable internal sealed interface KeyAction

/** Camera steps that keys perform. Movement requires a ready map presentation. */
@Immutable
internal sealed interface CameraAction : KeyAction {
  /** Increases zoom by one step. */
  data object ZoomIn : CameraAction

  /** Decreases zoom by one step. */
  data object ZoomOut : CameraAction

  /** Moves the camera left by one pan step. */
  data object PanLeft : CameraAction

  /** Moves the camera right by one pan step. */
  data object PanRight : CameraAction

  /** Moves the camera up by one pan step. */
  data object PanUp : CameraAction

  /** Moves the camera down by one pan step. */
  data object PanDown : CameraAction

  /** Decreases bearing by one rotate step. */
  data object RotateLeft : CameraAction

  /** Increases bearing by one rotate step. */
  data object RotateRight : CameraAction

  /** Increases pitch by one pitch step. */
  data object PitchUp : CameraAction

  /** Decreases pitch by one pitch step. */
  data object PitchDown : CameraAction
}

/**
 * Key commands for the focused map's engagement mode. They do not move the camera. Losing Compose
 * focus disengages the map.
 */
@Immutable
internal sealed interface FocusAction : KeyAction {
  /** Engages the focused map so camera keys move it rather than traverse Compose focus. */
  data object Engage : FocusAction

  /** Disengages the map. A new press is unclaimed when the map is already disengaged. */
  data object Disengage : FocusAction

  /**
   * Disengages a map engaged through a key. Pointer engagement leaves Back unclaimed so the
   * application's navigation can handle it.
   */
  data object Back : FocusAction
}
