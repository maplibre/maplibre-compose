package org.maplibre.compose.camera

import androidx.compose.ui.graphics.TransformOrigin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.maplibre.spatialk.geojson.Position

class CameraPositionTest {
  @Test
  fun partial_updates_preserve_omitted_fields_through_serialization() {
    val update = CameraUpdate(zoom = 0.0, focus = TransformOrigin.Center)
    val restored = Json.decodeFromString<CameraUpdate>(Json.encodeToString(update))
    val initial = CameraPosition(bearing = 90.0, zoom = 5.0, focus = TransformOrigin(0.5f, 0.75f))
    assertEquals(
      initial.copy(zoom = 0.0, focus = TransformOrigin.Center),
      restored.applyTo(initial),
    )
    assertEquals(initial, initial.toCameraUpdate().applyTo(CameraPosition()))
    assertFailsWith<IllegalArgumentException> { CameraUpdate() }
    assertFailsWith<IllegalArgumentException> { CameraUpdate(zoom = Double.NaN) }
    assertFailsWith<IllegalArgumentException> {
      CameraPosition(focus = TransformOrigin(1.5f, 0.5f))
    }
    assertFailsWith<IllegalArgumentException> {
      CameraUpdate(focus = TransformOrigin(0.5f, Float.NaN))
    }
  }

  @Test
  fun roundTripsCameraThroughJson() {
    val expected =
      CameraPosition(
        bearing = 42.5,
        center = Position(longitude = -122.675, latitude = 45.521, altitude = 12.0),
        pitch = 30.0,
        zoom = 13.0,
        focus = TransformOrigin(0.25f, 0.75f),
      )

    val encoded = Json.encodeToString(expected)

    assertEquals(expected, Json.decodeFromString<CameraPosition>(encoded))
  }

  @Test
  fun restoresOmittedFieldsToConstructorDefaults() {
    val restored = Json.decodeFromString<CameraPosition>("{}")

    assertEquals(CameraPosition(), restored)
  }

  @Test
  fun restoresCameraValuesWithOldTargetKey() {
    val json = """{"target":[-122.675,45.521]}"""
    val position = Position(longitude = -122.675, latitude = 45.521)

    assertEquals(position, Json.decodeFromString<CameraPosition>(json).center)
    assertEquals(position, Json.decodeFromString<CameraUpdate>(json).center)
  }
}
