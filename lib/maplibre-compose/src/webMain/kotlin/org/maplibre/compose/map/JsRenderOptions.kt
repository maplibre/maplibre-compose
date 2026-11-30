package org.maplibre.compose.map

import androidx.compose.runtime.Immutable
import org.maplibre.compose.map.internal.validate

@Immutable
public actual data class RenderOptions
private constructor(
  public actual val maximumFps: Int?,
  public actual val tileLod: TileLodOptions,
  /** Overlays that show how the map renders. */
  public val debug: DebugOverlays,
) {
  public actual constructor(
    from: RenderOptions,
    block: Builder.() -> Unit,
  ) : this(Builder(from).apply(block))

  private constructor(
    builder: Builder,
  ) : this(builder.maximumFps, builder.tileLod, builder.debugBuilder.build())

  init {
    validate()
  }

  @MapOptionsDsl
  public actual class Builder internal actual constructor(from: RenderOptions) {
    public actual var maximumFps: Int? = from.maximumFps
    public actual var tileLod: TileLodOptions = from.tileLod
    internal val debugBuilder = DebugOverlays.Builder(from.debug)

    /** See [RenderOptions.debug]. */
    public fun debug(block: DebugOverlays.Builder.() -> Unit) {
      debugBuilder.apply(block)
    }
  }

  public actual companion object {
    public actual val Standard: RenderOptions =
      RenderOptions(null, TileLodOptions.Standard, DebugOverlays.None)

    /** [Standard] with tile borders and collision boxes drawn. */
    public val Debug: RenderOptions =
      RenderOptions(Standard) {
        debug {
          tileBorders = true
          collisionBoxes = true
        }
      }
  }
}

/** Overlays that show how the map renders. */
@Immutable
public data class DebugOverlays
private constructor(
  /** Draws the boundary of every tile the map is built from. */
  public val tileBorders: Boolean,
  /** Draws the boxes symbol placement uses to decide what to hide. */
  public val collisionBoxes: Boolean,
  /** Draws the camera's padding, which is where it considers its center to be. */
  public val padding: Boolean,
  /** Shades the map by how many times each pixel was drawn. */
  public val overdrawInspector: Boolean,
) {
  /** Edits [from]; omitted overlays inherit. */
  public constructor(
    from: DebugOverlays = None,
    block: Builder.() -> Unit,
  ) : this(Builder(from).apply(block))

  private constructor(
    builder: Builder,
  ) : this(
    builder.tileBorders,
    builder.collisionBoxes,
    builder.padding,
    builder.overdrawInspector,
  )

  @MapOptionsDsl
  public class Builder internal constructor(from: DebugOverlays) {
    /** See [DebugOverlays.tileBorders]. */
    public var tileBorders: Boolean = from.tileBorders
    /** See [DebugOverlays.collisionBoxes]. */
    public var collisionBoxes: Boolean = from.collisionBoxes
    /** See [DebugOverlays.padding]. */
    public var padding: Boolean = from.padding
    /** See [DebugOverlays.overdrawInspector]. */
    public var overdrawInspector: Boolean = from.overdrawInspector

    internal fun build(): DebugOverlays =
      DebugOverlays(tileBorders, collisionBoxes, padding, overdrawInspector)
  }

  internal companion object {
    val None: DebugOverlays = DebugOverlays(false, false, false, false)
  }
}
