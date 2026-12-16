package org.maplibre.compose.demoapp.demos.roofeditor

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import org.maplibre.compose.expression.value.FillExtrusionRoofShape

internal data class ColorSwatch(val label: String, val color: Color)

internal val RoofColorSwatches =
  listOf(
    ColorSwatch("Terracotta", Color(0xFFB85A3A)),
    ColorSwatch("Slate", Color(0xFF52697D)),
    ColorSwatch("Barn red", Color(0xFF9D3B32)),
    ColorSwatch("Verdigris", Color(0xFF3E7C71)),
    ColorSwatch("Ochre", Color(0xFFC27D38)),
    ColorSwatch("Charcoal", Color(0xFF475569)),
    ColorSwatch("Walnut", Color(0xFF7C5C43)),
    ColorSwatch("Concrete", Color(0xFF8F98A3)),
  )

internal val WallColorSwatches =
  listOf(
    ColorSwatch("Limestone", Color(0xFFE6E0D4)),
    ColorSwatch("Sandstone", Color(0xFFE3D5BD)),
    ColorSwatch("Chalk", Color(0xFFECE8E0)),
    ColorSwatch("Warm gray", Color(0xFFDCD9D2)),
    ColorSwatch("Blush plaster", Color(0xFFEADCD0)),
    ColorSwatch("Dark slate", Color(0xFF363C47)),
  )

@Stable
internal class EditedBuilding(
  val id: String,
  val baseHeight: Float,
  val originalWallHeight: Float,
  val originalWallColor: Color,
) {
  var roofShape by mutableStateOf(FillExtrusionRoofShape.Flat)
  var wallHeight by mutableFloatStateOf(originalWallHeight)
  var roofHeight by mutableFloatStateOf((originalWallHeight * 0.45f).coerceIn(3f, 12f))
  var customDirection by mutableStateOf<Float?>(null)
  var roofColor by mutableStateOf(RoofColorSwatches.first().color)
  var wallColor by mutableStateOf(originalWallColor)

  val isCustomized: Boolean
    get() =
      roofShape != FillExtrusionRoofShape.Flat ||
        wallHeight != originalWallHeight ||
        wallColor != originalWallColor

  val effectiveRoofHeight: Float
    get() = if (roofShape == FillExtrusionRoofShape.Flat) 0f else roofHeight

  val totalHeight: Float
    get() = baseHeight + wallHeight + effectiveRoofHeight

  fun reset() {
    roofShape = FillExtrusionRoofShape.Flat
    wallHeight = originalWallHeight
    roofHeight = (originalWallHeight * 0.45f).coerceIn(3f, 12f)
    customDirection = null
    roofColor = RoofColorSwatches.first().color
    wallColor = originalWallColor
  }
}

@Stable
internal class RoofEditorState {
  val buildings = mutableStateListOf<EditedBuilding>()

  var selectedId by mutableStateOf<String?>(null)
  var shadowIntensity by mutableFloatStateOf(0.75f)
  var sunAzimuth by mutableFloatStateOf(215f)
  var sunPolar by mutableFloatStateOf(52f)
  var ambientOcclusion by mutableStateOf(true)

  val selectedBuilding: EditedBuilding?
    get() = buildings.firstOrNull { it.id == selectedId }

  val customizedCount: Int
    get() = buildings.count { it.isCustomized }

  fun selectExisting(id: String) {
    pruneUnmodified(exceptId = id)
    selectedId = id
  }

  fun selectRealBuilding(
    id: String,
    baseHeight: Float,
    totalHeight: Float,
    defaultWallColor: Color,
  ) {
    pruneUnmodified(exceptId = id)
    if (buildings.none { it.id == id }) {
      val wallHeight = (totalHeight - baseHeight).coerceAtLeast(3f)
      buildings.add(
        EditedBuilding(
          id = id,
          baseHeight = baseHeight,
          originalWallHeight = wallHeight,
          originalWallColor = defaultWallColor,
        ),
      )
    }
    selectedId = id
  }

  fun clearSelection() {
    pruneUnmodified(exceptId = null)
    selectedId = null
  }

  fun resetSelected() {
    val id = selectedId ?: return
    buildings.removeAll { it.id == id }
    selectedId = null
  }

  fun resetAll() {
    buildings.clear()
    selectedId = null
  }

  private fun pruneUnmodified(exceptId: String?) {
    buildings.removeAll { it.id != exceptId && !it.isCustomized }
  }
}

internal fun FillExtrusionRoofShape.displayName(): String =
  when (this) {
    FillExtrusionRoofShape.HalfHipped -> "Half-hipped"
    else -> value.replace('_', ' ').replaceFirstChar(Char::uppercaseChar)
  }
