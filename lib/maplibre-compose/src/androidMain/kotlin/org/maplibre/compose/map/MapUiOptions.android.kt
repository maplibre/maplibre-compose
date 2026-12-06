package org.maplibre.compose.map

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

@Immutable
public actual data class MapUiOptions
private constructor(
  public actual val loadColor: Color,
  /** Which Android view draws the map. */
  public val renderMode: AndroidRenderMode,
) {
  public actual constructor(
    from: MapUiOptions,
    block: Builder.() -> Unit,
  ) : this(Builder(from).apply(block))

  private constructor(builder: Builder) : this(builder.loadColor, builder.renderMode)

  @MapOptionsDsl
  public actual class Builder internal actual constructor(from: MapUiOptions) {
    public actual var loadColor: Color = from.loadColor

    /** See [MapUiOptions.renderMode]. */
    public var renderMode: AndroidRenderMode = from.renderMode
  }

  public actual companion object {
    public actual val Standard: MapUiOptions =
      MapUiOptions(Color.Transparent, AndroidRenderMode.Surface)
  }
}
