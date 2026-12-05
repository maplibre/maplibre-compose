package org.maplibre.compose.interaction

import androidx.compose.runtime.Immutable

/**
 * A physical mouse button. Touch and stylus match [Primary] without reporting a mouse button.
 *
 * Values may be added in minor releases; use an `else` branch when matching.
 */
@Immutable
public sealed interface PointerButton {
  /** The left mouse button. */
  public data object Primary : PointerButton

  /** The right mouse button. */
  public data object Secondary : PointerButton

  /** The middle mouse button, often the scroll wheel pressed down. */
  public data object Tertiary : PointerButton

  /** The side mouse button that navigates back. */
  public data object Back : PointerButton

  /** The side mouse button that navigates forward. */
  public data object Forward : PointerButton
}

/**
 * Keeps [PointerButton] open: callers' `when` needs an `else` branch. The library never reports it.
 */
internal data object UnspecifiedPointerButton : PointerButton

/**
 * A keyboard modifier key reported with an input sample.
 *
 * Values may be added in minor releases; use an `else` branch when matching.
 */
@Immutable
public sealed interface KeyModifier {
  /** The Shift key. */
  public data object Shift : KeyModifier

  /** The Control key. */
  public data object Ctrl : KeyModifier

  /** The Alt key, labeled Option on Apple keyboards. */
  public data object Alt : KeyModifier

  /** The Meta key: Command on Apple keyboards and the Windows key on others. */
  public data object Meta : KeyModifier
}

/**
 * Keeps [KeyModifier] open: callers' `when` needs an `else` branch. The library never reports it.
 */
internal data object UnspecifiedKeyModifier : KeyModifier
