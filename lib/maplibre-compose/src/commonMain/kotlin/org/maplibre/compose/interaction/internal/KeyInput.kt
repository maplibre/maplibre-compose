package org.maplibre.compose.interaction.internal

import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import org.maplibre.compose.interaction.CameraAction
import org.maplibre.compose.interaction.FocusAction
import org.maplibre.compose.interaction.InputAction
import org.maplibre.compose.interaction.KeyAction
import org.maplibre.compose.interaction.UnspecifiedAction

/**
 * The focus and engagement of one [mapInput] node. The node writes both states, and [onChanged]
 * reports each engagement write.
 *
 * A focused node holds Compose focus. An engaged node consumes the keys that pan, zoom, rotate, and
 * pitch. A node that is focused and not engaged passes those keys through, so focus traversal
 * continues from the map.
 */
internal class InputFocus(private val onChanged: (engaged: Boolean) -> Unit) {
  /**
   * Focus interactions for the indication the node draws. The map reports focus only while it is a
   * traversal candidate: an engaged map is a mode, and the camera moving under the keys is its
   * indication.
   */
  val indicationInteractions = MutableInteractionSource()

  /** A null action retains only consumption until release after cancellation. */
  val claimedKeys = mutableStateMapOf<Key, KeyAction?>()

  /** Engagement belongs to the key handler, so a map without one never engages or stays engaged. */
  var hasKeyBindings = false
    set(value) {
      field = value
      if (!value) disengage()
    }

  var isFocused = false
    private set

  private var engagedByKey = false
  private var shownFocus: FocusInteraction.Focus? = null

  var isEngaged: Boolean by mutableStateOf(false)
    private set

  /** Whether Back releases the map. A recognized pointer gesture engages without claiming Back. */
  val consumesBack: Boolean
    get() = isEngaged && engagedByKey

  fun onFocusChanged(focused: Boolean) {
    isFocused = focused
    if (!focused) {
      disengage()
      claimedKeys.clear()
    }
    showFocus()
  }

  /** Returns false when the node is not focused, because only a focused node engages. */
  fun engage(byKey: Boolean): Boolean {
    if (!isFocused || !hasKeyBindings) return false
    isEngaged = true
    engagedByKey = byKey
    showFocus()
    onChanged(true)
    return true
  }

  /** Returns false when the node was not engaged. */
  fun disengage(): Boolean {
    if (!isEngaged) return false
    isEngaged = false
    showFocus()
    onChanged(false)
    return true
  }

  private fun showFocus() {
    val show = isFocused && !isEngaged
    val shown = shownFocus
    if (show && shown == null) {
      shownFocus = FocusInteraction.Focus().also { indicationInteractions.tryEmit(it) }
    } else if (!show && shown != null) {
      shownFocus = null
      indicationInteractions.tryEmit(FocusInteraction.Unfocus(shown))
    }
  }

  /** Reports the current state again, for a listener that missed earlier writes. */
  fun replay() = onChanged(isEngaged)
}

internal val KeyAction.isCamera: Boolean
  get() =
    when (this) {
      CameraAction.PanLeft,
      CameraAction.PanRight,
      CameraAction.PanUp,
      CameraAction.PanDown,
      CameraAction.ZoomIn,
      CameraAction.ZoomOut,
      CameraAction.RotateLeft,
      CameraAction.RotateRight,
      CameraAction.PitchUp,
      CameraAction.PitchDown -> true
      FocusAction.Engage,
      FocusAction.Disengage,
      FocusAction.Back,
      InputAction.None,
      UnspecifiedAction -> false
    }
