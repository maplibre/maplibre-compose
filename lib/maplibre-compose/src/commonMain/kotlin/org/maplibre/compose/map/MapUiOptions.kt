package org.maplibre.compose.map

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/**
 * Settings for the Compose UI that shows the map, such as what shows before the first frame. The
 * Android render mode and frame rate preference are available in Android source sets.
 *
 * @property loadColor Shown in place of the map until the first style can be presented. Transparent
 *   leaves the content behind the map visible.
 */
@Immutable
public expect class MapUiOptions {
  public val loadColor: Color

  /** Edits [from]; omitted settings inherit. */
  public constructor(from: MapUiOptions = Standard, block: Builder.() -> Unit)

  override fun equals(other: Any?): Boolean

  override fun hashCode(): Int

  override fun toString(): String

  /** Mutable builder for [MapUiOptions]. */
  @MapOptionsDsl
  public class Builder internal constructor(from: MapUiOptions) {
    public var loadColor: Color
  }

  public companion object {
    /** A transparent placeholder. */
    public val Standard: MapUiOptions
  }
}
