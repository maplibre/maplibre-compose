package org.maplibre.compose.overlay

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalLocale
import kotlin.math.pow
import kotlinx.library.watchdog.ExemptionReason
import kotlinx.library.watchdog.IntentionallyOpen
import org.jetbrains.compose.resources.stringResource
import org.maplibre.compose.generated.Res
import org.maplibre.compose.generated.feet_symbol
import org.maplibre.compose.generated.kilometers_symbol
import org.maplibre.compose.generated.meters_symbol
import org.maplibre.compose.generated.miles_symbol
import org.maplibre.compose.generated.yards_symbol
import org.maplibre.compose.overlay.internal.rememberNumberFormatter
import org.maplibre.spatialk.units.Imperial.Feet
import org.maplibre.spatialk.units.Imperial.Miles
import org.maplibre.spatialk.units.Imperial.Yards
import org.maplibre.spatialk.units.International.Kilometers
import org.maplibre.spatialk.units.International.Meters
import org.maplibre.spatialk.units.Length
import org.maplibre.spatialk.units.LengthUnit
import org.maplibre.spatialk.units.extensions.centimeters
import org.maplibre.spatialk.units.extensions.kilometers
import org.maplibre.spatialk.units.extensions.toLength

/** A measurement system to show in the scale bar. */
@IntentionallyOpen(
  reason = ExemptionReason.API_DESIGN,
  description = "Implemented by callers supplying custom scale bar measurement systems.",
)
public interface ScaleBarMeasure {
  /**
   * List of stops, sorted ascending, at which the scalebar should show. For best results, each stop
   * should be no more than 2.5x times as big as the one before.
   */
  public val stops: List<Length>

  /** Get the formatted text to show for a given stop. */
  @Composable public fun getText(stop: Length): String

  /**
   * A scale bar measurement system that generates stops based on given units and m * 10^e.
   *
   * For example, if the units are [Meters, Kilometers] and the mantissas are [1, 2, 5], the stops
   * will be: 0.1m, 0.2m, 0.5m, 1m, 2m, 5m, 10m, 20m, 50m, 100m, 200m, 500m, 1km, 2km, 5km, 10km,
   * ...
   */
  public class Default
  internal constructor(
    units: Set<LengthUnit>,
    mantissas: Set<Int>,
    lowerBound: Length,
    upperBound: Length,
    private val formatUnit: @Composable (LengthUnit) -> String,
  ) : ScaleBarMeasure {

    /**
     * Creates a measure from [units], [mantissas], and bounds.
     *
     * @param units the units to generate stops for.
     * @param mantissas the mantissas to generate stops for. Must be single digit positive integers.
     * @param lowerBound the lower bound for generated stops.
     * @param upperBound the upper bound for generated stops.
     */
    public constructor(
      units: Set<LengthUnit>,
      mantissas: Set<Int> = setOf(1, 2, 5),
      lowerBound: Length = 100.centimeters,
      upperBound: Length = 50000.kilometers,
    ) : this(units, mantissas, lowerBound, upperBound, { it.symbol })

    /** Creates a measure from [units] with the default mantissas and bounds. */
    public constructor(vararg units: LengthUnit) : this(units.toSet())

    init {
      require(units.isNotEmpty()) { "At least one unit must be provided" }
      require(mantissas.isNotEmpty()) { "At least one mantissa must be provided" }
      require(mantissas.all { it in 1..<10 }) {
        "Mantissas must be single digit positive integers, were $mantissas"
      }
    }

    private val sortedUnits = units.sortedBy { it.metersPerUnit }
    private val sortedMantissas = mantissas.sorted()

    override val stops: List<Length> = buildList {
      // select the largest e that results in a stop below the lower bound
      val firstE =
        (0 downTo Int.MIN_VALUE).first { e ->
          sortedMantissas.first().toDouble().toLength(sortedUnits.first()) * 10.0.pow(e) <=
            lowerBound
        }

      // generate stops, switching units when the next larger unit is reached
      val unboundedStops = sequence {
        sortedUnits.forEachIndexed { i, unit ->
          val unitStops = sequence {
            val e1 = if (i > 0) 0 else firstE
            for (e in e1..<Int.MAX_VALUE) {
              for (m in sortedMantissas) yield((m * 10.0.pow(e)).toLength(unit))
            }
          }

          val threshold =
            sortedUnits.getOrNull(i + 1)?.let { sortedMantissas.first().toDouble().toLength(it) }
          unitStops.takeWhile { threshold == null || it < threshold }.forEach { yield(it) }
        }
      }

      // take stops until the upper bound
      unboundedStops.takeWhile { it <= upperBound }.forEach { add(it) }
    }

    @Composable
    override fun getText(stop: Length): String {
      val unit = sortedUnits.lastOrNull { 1.0.toLength(it) <= stop } ?: sortedUnits.last()
      val formatter = rememberNumberFormatter(LocalLocale.current)
      return "${formatter.format(stop.toDouble(unit))}\u202F${formatUnit(unit)}"
    }

    override fun toString(): String =
      "ScaleBarMeasure.Default(units=${sortedUnits.map { it.symbol }}, mantissas=$sortedMantissas)"
  }

  /** Metric scale bar measure using localized meters and kilometers. */
  public data object Metric :
    ScaleBarMeasure by Default(
      units = setOf(Meters, Kilometers),
      mantissas = setOf(1, 2, 5),
      lowerBound = 100.centimeters,
      upperBound = 50000.kilometers,
      formatUnit = { unit ->
        when (unit) {
          Meters -> stringResource(Res.string.meters_symbol)
          Kilometers -> stringResource(Res.string.kilometers_symbol)
          else -> error("impossible")
        }
      },
    )

  /** Imperial scale bar measure using localized feet and miles. */
  public data object FeetAndMiles :
    ScaleBarMeasure by Default(
      units = setOf(Feet, Miles),
      mantissas = setOf(1, 2, 5),
      lowerBound = 100.centimeters,
      upperBound = 50000.kilometers,
      formatUnit = { unit ->
        when (unit) {
          Feet -> stringResource(Res.string.feet_symbol)
          Miles -> stringResource(Res.string.miles_symbol)
          else -> error("impossible")
        }
      },
    )

  /** Imperial scale bar measure using localized yards and miles. */
  public data object YardsAndMiles :
    ScaleBarMeasure by Default(
      units = setOf(Yards, Miles),
      mantissas = setOf(1, 2, 5),
      lowerBound = 100.centimeters,
      upperBound = 50000.kilometers,
      formatUnit = { unit ->
        when (unit) {
          Yards -> stringResource(Res.string.yards_symbol)
          Miles -> stringResource(Res.string.miles_symbol)
          else -> error("impossible")
        }
      },
    )
}
