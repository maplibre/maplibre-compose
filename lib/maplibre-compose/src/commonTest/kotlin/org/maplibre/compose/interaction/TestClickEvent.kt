package org.maplibre.compose.interaction

import androidx.compose.ui.unit.DpOffset
import org.maplibre.compose.interaction.internal.GesturePointerSample
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.Point
import org.maplibre.spatialk.geojson.Position

internal fun testClickEvent(offset: DpOffset = DpOffset.Zero): ClickEvent =
  ClickEvent(GesturePointerSample(0, offset, null, emptySet(), emptySet(), emptySet()))

internal fun testFeatureClickEvent(
  click: ClickEvent = testClickEvent(),
  hits: List<FeatureHit> = listOf(FeatureHit("layer", Feature(Point(Position(0.0, 0.0)), null))),
): FeatureClickEvent = FeatureClickEvent(click, hits)
