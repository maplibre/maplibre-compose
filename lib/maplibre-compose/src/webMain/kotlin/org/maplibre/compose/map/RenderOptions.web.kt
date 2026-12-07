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
  }

  public actual companion object {
    public actual val Standard: RenderOptions =
      RenderOptions(
        maximumFps = null,
        tileLod = TileLodOptions.Standard,
        cameraProjection = CameraProjection.Perspective,
        placementTransitions = true,
      )
  }
}
