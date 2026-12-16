package org.maplibre.compose.demoapp.demos.roofeditor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.max
import kotlin.math.roundToInt
import org.jetbrains.compose.resources.vectorResource
import org.maplibre.compose.demoapp.design.ButtonRow
import org.maplibre.compose.demoapp.design.DropdownRow
import org.maplibre.compose.demoapp.design.SectionHeader
import org.maplibre.compose.demoapp.design.SliderRow
import org.maplibre.compose.demoapp.design.SwitchRow
import org.maplibre.compose.demoapp.generated.Res
import org.maplibre.compose.demoapp.generated.check_24px
import org.maplibre.compose.expression.value.FillExtrusionRoofShape

@Composable
internal fun RoofEditorPeekPanel(state: RoofEditorState) {
  val selected = state.selectedBuilding
  if (selected != null) {
    DropdownRow(
      label = "Roof shape",
      options = FillExtrusionRoofShape.entries,
      selected = selected.roofShape,
      optionLabel = { it.displayName() },
      onSelect = { selected.roofShape = it },
    )
  } else {
    Text(
      text = "Tap any 3D building on the map to edit its roof.",
      style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
    )
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RoofEditorPanel(state: RoofEditorState) {
  val selected = state.selectedBuilding
  if (selected != null) {
    SectionHeader("Selected building")
    FlowRow(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      for (shape in FillExtrusionRoofShape.entries) {
        FilterChip(
          selected = selected.roofShape == shape,
          onClick = { selected.roofShape = shape },
          label = { Text(shape.displayName()) },
        )
      }
    }
    if (selected.roofShape != FillExtrusionRoofShape.Flat) {
      val maxRoofHeight = max(20f, selected.wallHeight)
      SliderRow(
        label = "Roof height",
        value = selected.roofHeight.coerceIn(1f, maxRoofHeight),
        range = 1f..maxRoofHeight,
        valueLabel = { "${(it * 10f).roundToInt() / 10f} m" },
        onChange = { selected.roofHeight = it },
      )
    }
    val maxWallHeight =
      maxOf(
        60f,
        selected.originalWallHeight,
        (selected.originalWallHeight * 1.5f).coerceAtMost(400f),
      )
    SliderRow(
      label = "Wall height",
      value = selected.wallHeight.coerceIn(3f, maxWallHeight),
      range = 3f..maxWallHeight,
      valueLabel = { "${(it * 10f).roundToInt() / 10f} m" },
      onChange = {
        selected.wallHeight = it
        selected.roofHeight = selected.roofHeight.coerceAtMost(max(20f, it))
      },
    )
    if (
      selected.roofShape != FillExtrusionRoofShape.Flat &&
        selected.roofShape != FillExtrusionRoofShape.Dome
    ) {
      SwitchRow(
        label = "Custom roof direction",
        checked = selected.customDirection != null,
        onCheckedChange = { enabled -> selected.customDirection = if (enabled) 0f else null },
      )
      selected.customDirection?.let { direction ->
        SliderRow(
          label = "Direction",
          value = direction,
          range = 0f..360f,
          valueLabel = { "${it.roundToInt()}°" },
          onChange = { selected.customDirection = it },
        )
      }
    }
    if (selected.roofShape != FillExtrusionRoofShape.Flat) {
      ColorSwatchRow(
        label = "Roof color",
        swatches = RoofColorSwatches,
        selectedColor = selected.roofColor,
        onSelect = { selected.roofColor = it.color },
      )
    }
    ColorSwatchRow(
      label = "Wall color",
      swatches = WallColorSwatches,
      selectedColor = selected.wallColor,
      onSelect = { selected.wallColor = it.color },
    )
    if (selected.isCustomized) {
      ButtonRow("Reset this building") { state.resetSelected() }
    }
  }

  SectionHeader("Lighting & shadows")
  SliderRow(
    label = "Shadows",
    value = state.shadowIntensity,
    range = 0f..1f,
    valueLabel = { if (it <= 0.01f) "Off" else "${(it * 100).roundToInt()}%" },
    onChange = { state.shadowIntensity = it },
  )
  SliderRow(
    label = "Sun angle",
    value = state.sunAzimuth,
    range = 0f..360f,
    valueLabel = { "${it.roundToInt()}°" },
    onChange = { state.sunAzimuth = it },
  )
  SliderRow(
    label = "Sun tilt",
    value = state.sunPolar,
    range = 10f..80f,
    valueLabel = { "${it.roundToInt()}°" },
    onChange = { state.sunPolar = it },
  )
  SwitchRow(
    label = "Ambient occlusion",
    checked = state.ambientOcclusion,
    onCheckedChange = { state.ambientOcclusion = it },
  )
  val customizedCount = state.customizedCount
  if (customizedCount > 0) {
    ButtonRow("Reset all edits ($customizedCount)") { state.resetAll() }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColorSwatchRow(
  label: String,
  swatches: List<ColorSwatch>,
  selectedColor: Color,
  onSelect: (ColorSwatch) -> Unit,
) {
  Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
    Text(label, style = MaterialTheme.typography.bodyLarge)
    FlowRow(
      modifier = Modifier.fillMaxWidth().padding(top = 8.dp).selectableGroup(),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      for (swatch in swatches) {
        val selected = swatch.color == selectedColor
        val checkTint = if (swatch.color.luminance() > 0.45f) Color.Black else Color.White
        Box(
          modifier =
            Modifier.size(32.dp)
              .clip(CircleShape)
              .background(swatch.color, CircleShape)
              .border(
                width = if (selected) 2.dp else 1.dp,
                color =
                  if (selected) MaterialTheme.colorScheme.primary
                  else MaterialTheme.colorScheme.outlineVariant,
                shape = CircleShape,
              )
              .selectable(
                selected = selected,
                role = Role.RadioButton,
                onClick = { onSelect(swatch) },
              )
              .semantics { contentDescription = "$label: ${swatch.label}" },
          contentAlignment = Alignment.Center,
        ) {
          if (selected) {
            Icon(
              imageVector = vectorResource(Res.drawable.check_24px),
              contentDescription = null,
              tint = checkTint,
              modifier = Modifier.size(18.dp),
            )
          }
        }
      }
    }
  }
}
