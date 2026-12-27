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
   * The graphics API to use. Changing it recreates the renderer but keeps the map state and camera.
   *
   * Leave this null to use Metal on iOS and macOS or Vulkan on Linux and Windows. On Android, the
   * runtime chooses between Vulkan and OpenGL ES for the device’s GPU. Devices without Vulkan 1.1
   * use OpenGL ES.
   *
   * If an Android map using the default loses its Vulkan target after three render session
   * rebuilds, OpenGL ES becomes the default for existing and new maps until the process restarts.
   *
   * An explicit choice disables fallback. If the backend is unavailable, the map renders nothing.
   * `MapLogging.logger` receives the error. `AndroidMapPresentation` also records it in `failure`.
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
