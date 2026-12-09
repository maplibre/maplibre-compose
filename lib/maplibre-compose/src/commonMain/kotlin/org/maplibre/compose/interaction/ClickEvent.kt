package org.maplibre.compose.interaction

import androidx.compose.runtime.Immutable
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.DpOffset
import kotlinx.library.watchdog.ExemptionReason
import kotlinx.library.watchdog.IntentionallyOpen
import org.maplibre.compose.internal.formatToString
import org.maplibre.spatialk.geojson.Position

/**
 * A map click in map-local dp, before camera padding. [position] is where the click landed on the
 * map when the map recognized it, and can be null when projection is unavailable. [buttons]
 * contains only physical buttons, including for touch and classified trackpad input.
 *
 * The map creates these for its click handlers. Create one yourself to call a [ClickHandler]
 * directly, such as in a test. The constructor copies the sets.
 */
@Immutable
public class ClickEvent(
  uptimeMillis: Long,
  screenOffset: DpOffset,
  position: Position?,
  pointerTypes: Set<PointerType>,
  buttons: Set<PointerButton> = emptySet(),
  modifierKeys: Set<KeyModifier> = emptySet(),
) {
  public val uptimeMillis: Long = uptimeMillis
  public val screenOffset: DpOffset = screenOffset
  /** Geographic position in the pointed-to world copy; longitude may fall outside ±180°. */
  public val position: Position? = position
  /** Android accessibility gestures may report [PointerType.Unknown]. */
  public val pointerTypes: Set<PointerType> = pointerTypes.toSet()
  public val buttons: Set<PointerButton> = buttons.toSet()
  public val modifierKeys: Set<KeyModifier> = modifierKeys.toSet()

  override fun toString(): String =
    formatToString(
      "ClickEvent",
      "uptimeMillis" to uptimeMillis,
      "screenOffset" to screenOffset,
      "position" to position,
      "pointerTypes" to pointerTypes,
      "buttons" to buttons,
      "modifierKeys" to modifierKeys,
    )
}

/**
 * Responds to a map or location-puck click. Set it with [MapInteractions.Builder.onClick],
 * [MapInteractions.Builder.onUnhandledClick],
 * [LocationPuckInteractionsBuilder.onClick][org.maplibre.compose.layer.LocationPuckInteractionsBuilder.onClick],
 * and the related builder functions.
 */
@IntentionallyOpen(
  reason = ExemptionReason.API_DESIGN,
  description = "Functional callback interface implemented by callers.",
)
public fun interface ClickHandler {
  /**
   * Returns [ClickResult.Pass] to continue map click handling or [ClickResult.Consume] to stop it.
   *
   * The map calls this on the main thread, for one click at a time. The map does not catch
   * exceptions it throws.
   */
  public fun onClick(event: ClickEvent): ClickResult
}
