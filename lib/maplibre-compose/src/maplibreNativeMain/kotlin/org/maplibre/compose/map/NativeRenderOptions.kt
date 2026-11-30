package org.maplibre.compose.map

import androidx.compose.runtime.Immutable
import org.maplibre.compose.map.internal.validate

@Immutable
public actual data class RenderOptions
private constructor(
  public actual val maximumFps: Int?,
  public actual val tileLod: TileLodOptions,
  /** The camera projection MapLibre Native renders with. */
  public val cameraProjection: CameraProjection,
  /**
   * The graphics API the map renders with, or null for the platform default: Metal on iOS and
   * macOS, and Vulkan on Android, Linux, and Windows.
   *
   * The map doesn't fall back to another backend. When the platform or the window host can't use
   * the chosen or default backend, the map doesn't render, the map runtime's logger reports why,
   * and a presentation such as `AndroidMapPresentation` records it as its failure. Choose
   * [RenderBackend.OpenGl] on Android devices without a Vulkan driver.
   *
   * Changing this setting re-creates the map's renderer; the map state and its camera are kept.
   */
  public val renderBackend: RenderBackend?,
) {
  public actual constructor(
    from: RenderOptions,
    block: Builder.() -> Unit,
  ) : this(Builder(from).apply(block))

  private constructor(
    builder: Builder,
  ) : this(
    builder.maximumFps,
    builder.tileLod,
    builder.cameraProjection,
    builder.renderBackend,
  )

  init {
    validate()
  }

  @MapOptionsDsl
  public actual class Builder internal actual constructor(from: RenderOptions) {
    public actual var maximumFps: Int? = from.maximumFps
    public actual var tileLod: TileLodOptions = from.tileLod

    /** See [RenderOptions.cameraProjection]. */
    public var cameraProjection: CameraProjection = from.cameraProjection

    /** See [RenderOptions.renderBackend]. */
    public var renderBackend: RenderBackend? = from.renderBackend
  }

  public actual companion object {
    public actual val Standard: RenderOptions =
      RenderOptions(null, TileLodOptions.Standard, CameraProjection.Perspective, null)
  }
}
