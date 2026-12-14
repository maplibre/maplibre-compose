package org.maplibre.compose.overlay

import dev.sargunv.regionalpreferences.MeasurementSystem
import kotlin.test.Test
import kotlin.test.assertEquals

class ScaleBarMeasuresTest {
  @Test
  fun systemMeasurementSystemIsPrimary() {
    assertEquals(
      ScaleBarMeasures(ScaleBarMeasure.YardsAndMiles, ScaleBarMeasure.Metric),
      defaultScaleBarMeasures(MeasurementSystem.Uk, "DE"),
    )
    assertEquals(
      ScaleBarMeasures(ScaleBarMeasure.Metric),
      defaultScaleBarMeasures(MeasurementSystem.Metric, "FR"),
    )
  }

  @Test
  fun metricUserInImperialRegionAlsoSeesTheRegionsMeasure() {
    assertEquals(
      ScaleBarMeasures(ScaleBarMeasure.Metric, ScaleBarMeasure.FeetAndMiles),
      defaultScaleBarMeasures(MeasurementSystem.Metric, "US"),
    )
  }

  @Test
  fun missingSystemMeasurementSystemFallsBackToTheRegion() {
    assertEquals(
      ScaleBarMeasures(ScaleBarMeasure.FeetAndMiles, ScaleBarMeasure.Metric),
      defaultScaleBarMeasures(null, "US"),
    )
    assertEquals(ScaleBarMeasures(ScaleBarMeasure.Metric), defaultScaleBarMeasures(null, null))
  }
}
