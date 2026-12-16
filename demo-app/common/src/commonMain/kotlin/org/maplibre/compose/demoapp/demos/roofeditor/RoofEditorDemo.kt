package org.maplibre.compose.demoapp.demos.roofeditor

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.demoapp.Demo
import org.maplibre.compose.demoapp.DemoAppState
import org.maplibre.compose.demoapp.DemoDestination
import org.maplibre.compose.demoapp.DemoParameter
import org.maplibre.compose.demoapp.DemoPointerPin
import org.maplibre.compose.demoapp.DemoStyle
import org.maplibre.compose.demoapp.Protomaps
import org.maplibre.compose.expression.dsl.and
import org.maplibre.compose.expression.dsl.asNumber
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.expression.dsl.contains
import org.maplibre.compose.expression.dsl.convertToString
import org.maplibre.compose.expression.dsl.eq
import org.maplibre.compose.expression.dsl.feature
import org.maplibre.compose.expression.dsl.not
import org.maplibre.compose.expression.value.FillExtrusionRoofShape
import org.maplibre.compose.expression.value.IlluminationAnchor
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.interaction.MapInteractions
import org.maplibre.compose.layer.Anchor
import org.maplibre.compose.layer.FillExtrusionLayer
import org.maplibre.compose.layer.LineLayer
import org.maplibre.compose.map.MapState
import org.maplibre.compose.source.VectorTileSource
import org.maplibre.compose.source.getBaseSource
import org.maplibre.compose.style.Light
import org.maplibre.compose.style.StyleOptions
import org.maplibre.spatialk.geojson.Position

object RoofEditorDemo : Demo {
  override val name = "Roof editor"
  override val description =
    "Tap any 3D building on the map to reshape its roof, height, colors, and shadows."

  // Protomaps keeps each building as its own polygon with a unique feature ID (unlike
  // OpenFreeMap, which merges adjacent buildings into multipolygons), and has no built-in 3D layer.
  override val preferredLightStyle = Protomaps.Light
  override val preferredDarkStyle = Protomaps.Dark

  // Amsterdam's canal ring has dense courtyard, L-shaped, and pitched-block footprints.
  private val startCenter = Position(longitude = 4.8920, latitude = 52.3695)

  override val destination =
    DemoDestination.ExactCamera(
      CameraPosition(center = startCenter, zoom = 16.5, bearing = -18.0, pitch = 54.0),
    )

  override val pointerPin = DemoPointerPin(startCenter, destination)

  private val state = RoofEditorState()

  override val parameters =
    listOf(
      DemoParameter.Number("shadows", state::shadowIntensity),
      DemoParameter.Number("sun-azimuth", state::sunAzimuth),
      DemoParameter.Number("sun-polar", state::sunPolar),
      DemoParameter.Toggle("ambient-occlusion", state::ambientOcclusion),
    )

  override fun interactions(mapState: MapState) = MapInteractions {
    onUnhandledClick {
      if (state.selectedId != null) {
        state.clearSelection()
        ClickResult.Consume
      } else {
        ClickResult.Pass
      }
    }
  }

  @Composable
  override fun styleOptions(base: StyleOptions, style: DemoStyle): StyleOptions {
    val azimuth = state.sunAzimuth
    val polar = state.sunPolar
    val shadows = state.shadowIntensity
    return StyleOptions(base) {
      light = Light {
        anchor = const(IlluminationAnchor.Map)
        color = const(Color(0xFFFFF8EE))
        intensity = const(0.5f)
        position = const(listOf(1.5f, azimuth, polar))
        shadowIntensity = const(shadows)
      }
    }
  }

  @Composable
  override fun MapContent(style: DemoStyle) {
    val tiles = getBaseSource<VectorTileSource>(id = "protomaps") ?: return
    val defaultWallColor = if (style.isDark) Color(0xFF363C47) else Color(0xFFE6E0D4)
    val aoIntensity = if (state.ambientOcclusion) 0.3f else 0f
    val editedBuildings = state.buildings.toList()
    val editedIds = editedBuildings.map { it.id }
    val selectedId = state.selectedId
    val isBuilding = feature["kind"].eq(const("building"))

    Anchor.Below({ it.type == "symbol" }) {
      FillExtrusionLayer(id = "roof-editor-buildings", source = tiles, sourceLayer = "buildings") {
        minZoom = 14f
        filter =
          if (editedIds.isEmpty()) isBuilding
          else isBuilding and !const(editedIds).contains(feature.id().convertToString())
        height = feature["height"].asNumber(const(10f))
        base = feature["min_height"].asNumber(const(0f))
        color = const(defaultWallColor)
        ambientOcclusionWallIntensity = const(aoIntensity)
        ambientOcclusionWallRadius = const(4f)
        ambientOcclusionGroundIntensity = const(aoIntensity)
        ambientOcclusionGroundRadius = const(2.5f)
        interactions {
          onClick { event ->
            val hit = event.hits.first().feature
            val id = hit.id?.content ?: return@onClick ClickResult.Pass
            val baseHeight = hit.properties?.get("min_height")?.jsonPrimitive?.floatOrNull ?: 0f
            val totalHeight = hit.properties?.get("height")?.jsonPrimitive?.floatOrNull ?: 10f
            state.selectRealBuilding(
              id = id,
              baseHeight = baseHeight,
              totalHeight = totalHeight,
              defaultWallColor = defaultWallColor,
            )
            ClickResult.Consume
          }
        }
      }

      for (building in editedBuildings) key(building.id) {
        FillExtrusionLayer(
          id = "roof-editor-building-${building.id}",
          source = tiles,
          sourceLayer = "buildings",
        ) {
          minZoom = 14f
          filter = isBuilding and feature.id().convertToString().eq(const(building.id))
          roofShape = const(building.roofShape)
          roofHeight = const(building.effectiveRoofHeight)
          roofDirection = building.customDirection?.let(::const)
          height = const(building.totalHeight)
          base = const(building.baseHeight)
          color = const(building.wallColor)
          roofColor =
            if (building.roofShape == FillExtrusionRoofShape.Flat) null
            else const(building.roofColor)
          ambientOcclusionWallIntensity = const(aoIntensity)
          ambientOcclusionWallRadius = const(4f)
          ambientOcclusionGroundIntensity = const(aoIntensity)
          ambientOcclusionGroundRadius = const(2.5f)
          interactions {
            onClick {
              state.selectExisting(building.id)
              ClickResult.Consume
            }
          }
        }
      }

      if (selectedId != null) {
        val highlightColor = MaterialTheme.colorScheme.primary
        LineLayer(id = "roof-editor-selection", source = tiles, sourceLayer = "buildings") {
          minZoom = 14f
          filter = isBuilding and feature.id().convertToString().eq(const(selectedId))
          color = const(highlightColor)
          width = const(3.dp)
        }
      }
    }
  }

  @Composable
  override fun PeekPanel(state: DemoAppState) {
    RoofEditorPeekPanel(this.state)
  }

  @Composable
  override fun Panel(state: DemoAppState) {
    RoofEditorPanel(this.state)
  }
}
