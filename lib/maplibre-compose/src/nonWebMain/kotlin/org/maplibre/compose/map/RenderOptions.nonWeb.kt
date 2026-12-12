package org.maplibre.compose.map

import androidx.compose.runtime.Immutable
import org.maplibre.compose.camera.CameraProjection
import org.maplibre.compose.map.internal.validate

@Immutable
public actual data class RenderOptions
private constructor(
  public actual val maximumFps: Int?,
  public actual val tileLod: TileLodOptions,
  public actual val cameraProjection: CameraProjection,
  public actual val placementTransitions: Boolean,
  /**
   * The graphics API the map renders with, or null for the platform default: Metal on iOS and
   * macOS, Vulkan on Linux and Windows, and on Android Vulkan where the device has Vulkan 1.1 and
   * OpenGL ES elsewhere.
   *
   * The map doesn't fall back to another backend. When the platform or the window host can't use
   * the chosen or default backend, the map doesn't render, `MapLogging.logger` receives the reason,
   * and a presentation such as `AndroidMapPresentation` records it as its failure.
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
    builder.placementTransitions,
    builder.renderBackend,
  )

  init {
    validate()
  }

  @MapOptionsDsl
  public actual class Builder internal actual constructor(from: RenderOptions) {
    public actual var maximumFps: Int? = from.maximumFps
    public actual var tileLod: TileLodOptions = from.tileLod
    public actual var cameraProjection: CameraProjection = from.cameraProjection
    public actual var placementTransitions: Boolean = from.placementTransitions

    /** See [RenderOptions.renderBackend]. */
    public var renderBackend: RenderBackend? = from.renderBackend
  }

  public actual companion object {
    public actual val Standard: RenderOptions =
      RenderOptions(
        maximumFps = null,
        tileLod = TileLodOptions.Standard,
        cameraProjection = CameraProjection.Perspective,
        placementTransitions = true,
        renderBackend = null,
      )
  }
}
