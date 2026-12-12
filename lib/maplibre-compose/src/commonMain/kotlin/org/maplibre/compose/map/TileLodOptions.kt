package org.maplibre.compose.map

import androidx.compose.runtime.Immutable
import org.maplibre.nativeffi.MapOptions as FfiMapOptions

/**
 * How the map picks each tile's zoom level relative to the map's zoom.
 *
 * A tile in the middle of the view loads at the map's zoom. One that the view shows larger or
 * smaller than that—as a pitched view, a globe, or terrain does—can load at a finer or coarser
 * zoom, keeping the map sharp near the camera while loading fewer tiles far from it.
 *
 * [Standard] is the engine default, [Performance] fetches fewer and coarser tiles, and [HighDetail]
 * keeps more of the view at the map's zoom.
 *
 * @property zoomTolerance How many zoom levels a tile's zoom may differ from the zoom its screen
 *   size calls for before the map loads it at another zoom. Must be finite and nonnegative.
 *   Defaults to `2.5`, which keeps a view pitched up to 60° at one zoom. At `0`, every tile loads
 *   at the zoom its screen size calls for, finer near the camera and coarser far from it. Higher
 *   values keep more of the view at the map's zoom (preserving every layer and feature that zoom
 *   shows) and load more tiles.
 * @property zoomShift Zoom levels added to the map's zoom when picking every tile's zoom. Must be
 *   finite. Defaults to `0.0`. Values below `0` load fewer, coarser tiles.
 * @throws IllegalArgumentException if [zoomTolerance] is negative or not finite, or if [zoomShift]
 *   is not finite.
 */
@Immutable
public data class TileLodOptions
private constructor(
  public val zoomTolerance: Double,
  public val zoomShift: Double,
) {
  /** Edits [from]; omitted settings inherit. */
  public constructor(
    from: TileLodOptions = Standard,
    block: Builder.() -> Unit,
  ) : this(Builder(from).apply(block))

  private constructor(builder: Builder) : this(builder.zoomTolerance, builder.zoomShift)

  init {
    require(zoomTolerance.isFinite() && zoomTolerance >= 0.0) {
      "zoomTolerance must be finite and nonnegative, was $zoomTolerance"
    }
    require(zoomShift.isFinite()) { "zoomShift must be finite, was $zoomShift" }
  }

  internal fun toFfi(): FfiMapOptions =
    FfiMapOptions(lodZoomTolerance = zoomTolerance, lodZoomShift = zoomShift)

  /** Mutable builder for [TileLodOptions]. */
  @MapOptionsDsl
  public class Builder internal constructor(from: TileLodOptions) {
    /** See [TileLodOptions.zoomTolerance]. */
    public var zoomTolerance: Double = from.zoomTolerance

    /** See [TileLodOptions.zoomShift]. */
    public var zoomShift: Double = from.zoomShift
  }

  public companion object {
    /** The engine default: keeps views pitched up to 60° at one zoom. */
    public val Standard: TileLodOptions = TileLodOptions(zoomTolerance = 2.5, zoomShift = 0.0)

    /** Fewer, coarser tiles overall and toward the horizon. */
    public val Performance: TileLodOptions = TileLodOptions(zoomTolerance = 0.5, zoomShift = -1.0)

    /** Keeps more of pitched views at the map's zoom, preserving layers and detail. */
    public val HighDetail: TileLodOptions = TileLodOptions(zoomTolerance = 5.0, zoomShift = 0.0)
  }
}
