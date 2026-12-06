package org.maplibre.compose.map

import androidx.compose.runtime.Immutable

/**
 * How the map chooses tile zoom when the camera is pitched.
 *
 * At high pitch, the view extends far toward the horizon. The map can fetch coarser tiles there so
 * it requests fewer of them. [Standard] is the engine default, [Performance] fetches fewer tiles,
 * and [HighDetail] keeps more detail.
 */
@Immutable
public data class TileLodOptions
internal constructor(
  /**
   * The tile-detail algorithm and its parameters. To retain settings while editing an algorithm,
   * pass the previous value to its constructor.
   */
  public val algorithm: TileLodAlgorithm,
) {
  /** Edits [from]; omitted settings inherit. */
  public constructor(
    from: TileLodOptions = Standard,
    block: Builder.() -> Unit,
  ) : this(Builder(from).apply(block))

  private constructor(builder: Builder) : this(builder.algorithm)

  /** Mutable builder for [TileLodOptions]. */
  @MapOptionsDsl
  public class Builder internal constructor(from: TileLodOptions) {
    /** See [TileLodOptions.algorithm]. */
    public var algorithm: TileLodAlgorithm = from.algorithm
  }

  public companion object {
    /** The engine default. */
    public val Standard: TileLodOptions = TileLodOptions(TileLodAlgorithm.ScreenCenter.Standard)

    /** Fewer tiles when the camera is pitched, at the cost of coarser tiles toward the horizon. */
    public val Performance: TileLodOptions =
      TileLodOptions(
        TileLodAlgorithm.ScreenCenter {
          minRadius = 2.0
          scale = 1.5
          pitchThreshold = 45.0
          zoomShift = -1.0
        },
      )

    /** More tiles when the camera is pitched, keeping more detail toward the horizon. */
    public val HighDetail: TileLodOptions =
      TileLodOptions(
        TileLodAlgorithm.ScreenCenter {
          minRadius = 5.0
          pitchThreshold = 85.0
        },
      )
  }
}
