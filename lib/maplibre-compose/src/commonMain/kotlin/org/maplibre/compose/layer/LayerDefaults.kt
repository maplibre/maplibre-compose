package org.maplibre.compose.layer

import androidx.compose.ui.graphics.Color
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.expression.dsl.elevation
import org.maplibre.compose.expression.dsl.heatmapDensity
import org.maplibre.compose.expression.dsl.interpolate
import org.maplibre.compose.expression.dsl.linear
import org.maplibre.compose.expression.value.ColorValue
import org.maplibre.compose.expression.value.ListValue
import org.maplibre.compose.expression.value.StringValue

/** Default style expressions used by layer composables. */
public object LayerDefaults {
  public val HeatmapColors: Expression<ColorValue> =
    interpolate(
      linear(),
      heatmapDensity(),
      0 to const(Color.Companion.Transparent),
      0.1 to const(Color(0xFF4169E1)), // royal blue
      0.3 to const(Color(0xFF00FFFF)), // cyan
      0.5 to const(Color(0xFF00FF00)), // lime
      0.7 to const(Color(0xFFFFFF00)), // yellow
      1 to const(Color(0xFFFF0000)), // red
    )

  public val ColorReliefColors: Expression<ColorValue> =
    interpolate(
      linear(),
      elevation(),
      0 to const(Color(0xFF00801E)), // green lowlands
      1500 to const(Color(0xFFF0E68C)), // khaki foothills
      3000 to const(Color(0xFF8B5A2B)), // brown mountains
      4500 to const(Color(0xFFFFFFFF)), // white peaks
    )

  public val FontNames: Expression<ListValue<StringValue>> =
    const(listOf("Open Sans Regular", "Arial Unicode MS Regular"))
}
