package org.maplibre.compose.interaction

import androidx.compose.runtime.Immutable
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.DpOffset
import org.maplibre.compose.interaction.internal.GesturePointerSample
import org.maplibre.spatialk.geojson.Position

/**
 * A map click in map-local dp, before camera padding. [position] is where the click landed on the
 * map when the map recognized it, and can be null when projection is unavailable. [buttons]
 * contains only physical buttons, including for touch and classified trackpad input.
 */
@Immutable
public class ClickEvent internal constructor(sample: GesturePointerSample) {
  public val uptimeMillis: Long = sample.uptimeMillis
  public val screenOffset: DpOffset = sample.screenOffset
  /** Geographic position in the pointed-to world copy; longitude may fall outside ±180°. */
  public val position: Position? = sample.position
  /** Android accessibility gestures may report [PointerType.Unknown]. */
  public val pointerTypes: Set<PointerType> = sample.pointerTypes.toSet()
  public val buttons: Set<PointerButton> = sample.buttons.toSet()
  public val modifierKeys: Set<KeyModifier> = sample.modifierKeys.toSet()
}

/**
 * Creates a [ClickEvent] with the given values, for tests that call a [ClickHandler] directly. The
 * defaults describe a touch click at the map's top-left corner with no geographic position.
 */
public fun ClickEvent(
  uptimeMillis: Long = 0L,
  screenOffset: DpOffset = DpOffset.Zero,
  position: Position? = null,
  pointerTypes: Set<PointerType> = setOf(PointerType.Touch),
  buttons: Set<PointerButton> = emptySet(),
  modifierKeys: Set<KeyModifier> = emptySet(),
): ClickEvent =
  ClickEvent(
    GesturePointerSample(uptimeMillis, screenOffset, position, pointerTypes, buttons, modifierKeys),
  )

/**
 * Responds to a map or location-puck click. Set it with [ClickCallbackBuilder.onEvent],
 * [ClickCallbackBuilder.onUnhandled],
 * [LocationPuckInteractionsBuilder.onClick][org.maplibre.compose.layer.LocationPuckInteractionsBuilder.onClick],
 * and the related builder functions.
 */
public fun interface ClickHandler {
  /**
   * Returns [ClickResult.Pass] to continue map click handling or [ClickResult.Consume] to stop it.
   *
   * The map calls this on the main thread, for one click at a time. The map does not catch
   * exceptions it throws.
   */
  public fun onClick(event: ClickEvent): ClickResult
}
