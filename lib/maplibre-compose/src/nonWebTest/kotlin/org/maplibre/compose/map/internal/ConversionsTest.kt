package org.maplibre.compose.map.internal

import androidx.compose.ui.graphics.TransformOrigin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.maplibre.nativeffi.Focus
import org.maplibre.nativeffi.RenderedFeature
import org.maplibre.spatialk.geojson.Feature as GeoJsonFeature
import org.maplibre.spatialk.geojson.GeometryCollection
import org.maplibre.spatialk.geojson.Point
import org.maplibre.spatialk.geojson.Position

class ConversionsTest {

  @Test
  fun engine_focus_clamps_floating_point_residue_into_range() {
    // The engine can report a focus a rounding error past an edge, which CameraPosition rejects.
    assertEquals(
      TransformOrigin(1.0f, 0.0f),
      Focus(x = 1.0000000000000002, y = -1e-17).toTransformOrigin(),
    )
    assertEquals(TransformOrigin(0.5f, 0.75f), Focus(x = 0.5, y = 0.75).toTransformOrigin())
  }

  @Test
  fun unsigned_feature_id_remains_a_json_number() {
    val feature =
      queriedFeature(
          """{"type":"Feature","id":9223372036854775808,"geometry":{"type":"Point","coordinates":[0.0,0.0]},"properties":{}}""",
        )
        .toGeoJsonFeature()

    val id = requireNotNull(feature).id as JsonPrimitive
    assertFalse(id.isString)
    assertEquals("9223372036854775808", id.content)
  }

  @Test
  fun queried_feature_metadata_stays_off_the_geojson_feature() {
    val feature =
      queriedFeature(
          json =
            """{"type":"Feature","geometry":{"type":"Point","coordinates":[1.0,2.0]},"properties":{"name":"a"}}""",
          sourceId = "s",
          sourceLayerId = "l",
          state = """{"selected":true}""",
        )
        .toGeoJsonFeature()

    assertEquals(Point(Position(1.0, 2.0)), requireNotNull(feature).geometry)
    assertEquals(buildJsonObject { put("name", "a") }, feature.properties)
  }

  @Test
  fun a_cluster_id_reads_from_any_numeric_shape() {
    fun clusterId(value: JsonPrimitive) =
      GeoJsonFeature(
          geometry = GeometryCollection(emptyList()),
          properties = buildJsonObject { put("cluster_id", value) },
          id = null,
        )
        .clusterIdOrNull()

    assertEquals(42u, clusterId(JsonPrimitive(42)))
    assertEquals(42u, clusterId(JsonPrimitive("42")))
    assertEquals(42u, clusterId(JsonPrimitive(42.0)))
    assertNull(clusterId(JsonPrimitive(-1)))
    assertNull(clusterId(JsonPrimitive(1.5)))
    assertNull(clusterId(JsonPrimitive("cluster")))
  }

  private fun queriedFeature(
    json: String,
    sourceId: String? = null,
    sourceLayerId: String? = null,
    state: String? = null,
  ) =
    RenderedFeature(
      feature = json,
      sourceId = sourceId.orEmpty(),
      sourceLayerId = sourceLayerId.orEmpty(),
      state = state.orEmpty(),
      layerId = "layer",
    )
}
