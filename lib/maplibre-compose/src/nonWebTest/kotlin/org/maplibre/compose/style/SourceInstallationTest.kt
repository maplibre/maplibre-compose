package org.maplibre.compose.style

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.maplibre.compose.layer.TestLayer
import org.maplibre.compose.map.FakeImageBitmap
import org.maplibre.compose.map.internal.BridgeMapFixture
import org.maplibre.compose.network.MapResourceLoad
import org.maplibre.compose.network.MapResourceProvider
import org.maplibre.compose.network.internal.MapResourceConfig
import org.maplibre.compose.source.GeoJsonData
import org.maplibre.compose.source.GeoJsonSource
import org.maplibre.compose.source.ImageSource
import org.maplibre.compose.source.PositionQuad
import org.maplibre.compose.style.internal.SourceInstallation
import org.maplibre.compose.testing.MapTestResult
import org.maplibre.compose.testing.NonWebMapFixture
import org.maplibre.compose.testing.RgbaPixel
import org.maplibre.compose.testing.captureWarnings
import org.maplibre.compose.testing.createMapFixture
import org.maplibre.compose.testing.pumpUntilPixel
import org.maplibre.compose.testing.runMapTest
import org.maplibre.spatialk.geojson.Position

class SourceInstallationTest {
  @Test
  fun an_image_source_update_applies_corners_url_and_pixels_in_place(): MapTestResult = runMapTest {
    val imageUrl = "https://example.test/green.png"
    val provider =
      MapResourceProvider(
        accepts = { it.url == imageUrl },
        load = { MapResourceLoad.Bytes(GreenPngBytes) },
      )
    NonWebMapFixture(
        BridgeMapFixture.create(resourceConfig = MapResourceConfig(provider = provider)),
      )
      .use { fixture ->
        fixture.loadStyle(BlackStyle)
        val binding = assertNotNull(fixture.style)
        val bounds =
          PositionQuad(
            Position(-180.0, 85.0),
            Position(180.0, 85.0),
            Position(180.0, -85.0),
            Position(-180.0, -85.0),
          )
        val changedBounds = bounds.copy(topLeft = Position(-170.0, 85.0))
        val redBitmap =
          PreparedImage.fromBitmap(FakeImageBitmap(1, 1, intArrayOf(0xffff0000.toInt())))
        val initialSource = ImageSource("image", bounds, redBitmap)
        val initial = initialSource.definition()
        val next = ImageSource("image", changedBounds, imageUrl).definition()
        val installation = SourceInstallation(binding, initial)
        installation.added.await()
        binding.install(TestLayer("image-layer", "raster", initialSource))
        fixture.pumpUntilPixel("initial red pixels to render", Center, Center, Red)

        installation.update(next)
        assertEquals(next, installation.definition)
        val updatedJson =
          Json.parseToJsonElement(
              assertNotNull(binding.mapForTest.getStyleSourceJson("image").await()),
            )
            .jsonObject
        val corners = updatedJson["coordinates"]!!.jsonArray
        assertEquals(changedBounds.topLeft.longitude, corners[0].jsonArray[0].jsonPrimitive.double)
        assertEquals(changedBounds.topLeft.latitude, corners[0].jsonArray[1].jsonPrimitive.double)
        assertEquals(imageUrl, updatedJson["url"]?.jsonPrimitive?.content)
        fixture.pumpUntilPixel("replacement URL image to render", Center, Center, Green)

        installation.update(initial)
        assertEquals(initial, installation.definition)
        val restoredJson =
          Json.parseToJsonElement(
              assertNotNull(binding.mapForTest.getStyleSourceJson("image").await()),
            )
            .jsonObject
        val restored = restoredJson["coordinates"]!!.jsonArray
        assertEquals(bounds.topLeft.longitude, restored[0].jsonArray[0].jsonPrimitive.double)
        assertEquals(bounds.topLeft.latitude, restored[0].jsonArray[1].jsonPrimitive.double)
        fixture.pumpUntilPixel("restored red pixels to render", Center, Center, Red)
        assertTrue(fixture.errors.isEmpty(), "updates do not fail the loaded style")
      }
  }

  @Test
  fun a_rejected_geojson_url_write_is_logged_without_recreating_a_removed_source(): MapTestResult =
    runMapTest {
      captureWarnings { warnings ->
        createMapFixture().use { fixture ->
          fixture.loadStyle(BaseStyle.Empty)
          val binding = assertNotNull(fixture.style)
          val initial =
            GeoJsonSource(
                "geojson",
                GeoJsonData.Uri("https://example.invalid/first.json"),
              )
              .definition()
          val next =
            GeoJsonSource(
                "geojson",
                GeoJsonData.Uri("https://example.invalid/next.json"),
              )
              .definition()
          val installation = SourceInstallation(binding, initial)
          binding.removeSource(initial.id)
          installation.update(next)
          assertNull(binding.getSource(initial.id))
          fixture.pumpUntil("the rejected GeoJSON URL warning") {
            warnings.any { "Could not update GeoJSON source 'geojson'" in it }
          }
          assertEquals(next, installation.definition)
          binding.addSource(initial)
          installation.update(initial)
          installation.update(next)
          assertEquals(next, installation.definition)
          val sourceJson =
            Json.parseToJsonElement(
                assertNotNull(binding.mapForTest.getStyleSourceJson(initial.id).await()),
              )
              .jsonObject
          assertEquals(
            "https://example.invalid/next.json",
            sourceJson["data"]?.jsonPrimitive?.content,
          )
        }
      }
    }

  private companion object {
    const val Center = 256
    val Red = RgbaPixel(red = 255, green = 0, blue = 0, alpha = 255)
    val Green = RgbaPixel(red = 0, green = 255, blue = 0, alpha = 255)
    val BlackStyle =
      BaseStyle.Json(
        """{"version":8,"sources":{},"layers":[{"id":"bg","type":"background","paint":{"background-color":"#000000"}}]}""",
      )

    /** 1x1 opaque green PNG (`#00ff00`). */
    val GreenPngBytes =
      byteArrayOf(
        -119,
        80,
        78,
        71,
        13,
        10,
        26,
        10,
        0,
        0,
        0,
        13,
        73,
        72,
        68,
        82,
        0,
        0,
        0,
        1,
        0,
        0,
        0,
        1,
        8,
        6,
        0,
        0,
        0,
        31,
        21,
        -60,
        -119,
        0,
        0,
        0,
        13,
        73,
        68,
        65,
        84,
        120,
        -100,
        99,
        96,
        -8,
        -49,
        -16,
        31,
        0,
        4,
        1,
        1,
        -1,
        113,
        -21,
        71,
        -27,
        0,
        0,
        0,
        0,
        73,
        69,
        78,
        68,
        -82,
        66,
        96,
        -126,
      )
  }
}
