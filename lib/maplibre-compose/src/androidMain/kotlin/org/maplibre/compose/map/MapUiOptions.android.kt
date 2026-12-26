package org.maplibre.compose.map

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

@Immutable
public actual data class MapUiOptions
private constructor(
  public actual val loadColor: Color,
  /** Which Android view draws the map. */
  public val renderMode: AndroidRenderMode,
  /**
   * Preferred presentation rate in frames per second, or null for no preference. Must be finite and
   * positive. On Android 11 and later, [AndroidRenderMode.Surface] asks Android to match this rate
   * when choosing a display refresh rate. Android may ignore the request or choose a multiple. The
   * choice can affect the whole window. [AndroidRenderMode.Texture] ignores this setting.
   *
   * Use [RenderOptions.maximumFps] to limit how often the map renders.
   */
  public val preferredFps: Float?,
) {
  public actual constructor(
    from: MapUiOptions,
    block: Builder.() -> Unit,
  ) : this(Builder(from).apply(block))

  private constructor(
    builder: Builder,
  ) : this(builder.loadColor, builder.renderMode, builder.preferredFps)

  init {
    require(preferredFps == null || (preferredFps.isFinite() && preferredFps > 0f)) {
      "preferredFps must be finite and positive, was $preferredFps"
    }
  }

  @MapOptionsDsl
  public actual class Builder internal actual constructor(from: MapUiOptions) {
    public actual var loadColor: Color = from.loadColor

    /** See [MapUiOptions.renderMode]. */
    public var renderMode: AndroidRenderMode = from.renderMode

    /** See [MapUiOptions.preferredFps]. */
    public var preferredFps: Float? = from.preferredFps
  }

  public actual companion object {
    public actual val Standard: MapUiOptions =
      MapUiOptions(Color.Transparent, AndroidRenderMode.Surface, preferredFps = null)
  }
}
