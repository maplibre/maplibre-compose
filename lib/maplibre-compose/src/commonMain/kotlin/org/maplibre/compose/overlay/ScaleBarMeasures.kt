package org.maplibre.compose.overlay

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import dev.sargunv.regionalpreferences.MeasurementSystem
import dev.sargunv.regionalpreferences.RegionDefaults

/** Which measures to show on the scale bar. */
@Immutable
public data class ScaleBarMeasures(
  val primary: ScaleBarMeasure,
  val secondary: ScaleBarMeasure? = null,
)

/**
 * Reads the OS measurement system for the locale the composition uses, again whenever that locale
 * changes, or `null` when the platform doesn't report one.
 */
@Composable internal expect fun systemMeasurementSystem(): MeasurementSystem?

/**
 * Shows the [system] measurement system first, or the [region]'s when the system reports none.
 * Imperial measures always come with metric, and a metric user in an imperial region also sees the
 * region's measure.
 */
internal fun defaultScaleBarMeasures(
  system: MeasurementSystem?,
  region: String?,
): ScaleBarMeasures {
  val regional = RegionDefaults.measurementSystem(region)
  val primary = system ?: regional
  val secondary =
    when {
      primary != MeasurementSystem.Metric -> MeasurementSystem.Metric
      regional != MeasurementSystem.Metric -> regional
      else -> null
    }
  return ScaleBarMeasures(primary.toScaleBarMeasure(), secondary?.toScaleBarMeasure())
}

private fun MeasurementSystem.toScaleBarMeasure(): ScaleBarMeasure =
  when (this) {
    MeasurementSystem.Metric -> ScaleBarMeasure.Metric
    MeasurementSystem.Us -> ScaleBarMeasure.FeetAndMiles
    MeasurementSystem.Uk -> ScaleBarMeasure.YardsAndMiles
  }
