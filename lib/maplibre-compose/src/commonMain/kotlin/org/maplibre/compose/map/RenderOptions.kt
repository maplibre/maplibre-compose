package org.maplibre.compose.map

import androidx.compose.runtime.Immutable
import org.maplibre.compose.camera.CameraProjection

/**
 * How the map renders.
 *
 * Platform settings are available in source sets whose targets support them.
 *
 * @property maximumFps Caps how often the map renders. Null uses the display refresh rate. On the
 *   macOS Kotlin/Native target, that is the refresh rate of the main display, the one with the menu
 *   bar, even when the map's window is on another display.
 * @property tileLod How the map chooses tile zoom when the camera is pitched.
 * @property cameraProjection The camera projection MapLibre renders with.
 * @property placementTransitions Whether symbol placement changes cross-fade. Disabling this
 *   applies placement changes on the next rendered frame, which suits features that move at pointer
 *   frequency.
 */
@Immutable
public expect class RenderOptions {
  public val maximumFps: Int?
  public val tileLod: TileLodOptions
  public val cameraProjection: CameraProjection
  public val placementTransitions: Boolean

  /** Edits [from]; omitted settings inherit. */
  public constructor(from: RenderOptions = Standard, block: Builder.() -> Unit)

  override fun equals(other: Any?): Boolean

  override fun hashCode(): Int

  override fun toString(): String

  /** Mutable builder for [RenderOptions]. */
  @MapOptionsDsl
  public class Builder internal constructor(from: RenderOptions) {
    public var maximumFps: Int?
    public var tileLod: TileLodOptions
    public var cameraProjection: CameraProjection
    public var placementTransitions: Boolean
  }

  public companion object {
    /** The platform defaults. */
    public val Standard: RenderOptions
  }
}
