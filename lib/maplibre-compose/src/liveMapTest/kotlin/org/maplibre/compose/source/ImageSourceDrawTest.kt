package org.maplibre.compose.source

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.layer.TestLayer
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.PreparedImage
import org.maplibre.compose.style.install
import org.maplibre.compose.testing.MapTestResult
import org.maplibre.compose.testing.RgbaPixel
import org.maplibre.compose.testing.createMapFixture
import org.maplibre.compose.testing.pumpUntilPixel
import org.maplibre.compose.testing.runMapTest
import org.maplibre.spatialk.geojson.Position

/** MapLibre accepts any four corners without validating which is which. */
class ImageSourceDrawTest {

  @Test
  fun a_bitmap_image_source_draws_its_pixels_at_the_corners_it_was_given(): MapTestResult =
    runMapTest {
      createMapFixture().use { fixture ->
        fixture.loadStyle(BlackStyle)
        val style = assertNotNull(fixture.style)

        val source = ImageSource("image", WesternHalf, splitImage(64, Color.Red, Color.Green))
        val handle = assertIs<ImageSourceHandle>(fixture.state.style.sources.add(source))
        style.install(TestLayer("image-layer", "raster", source))

        // The western half of the world fills the western half of the viewport at zoom 0, with the
        // image's own halves either side of a quarter in.
        fixture.pumpUntilPixel("the image's western half to be drawn", 64, Equator, Red)
        assertTrue(
          fixture.readPixel(192, Equator).isNear(Green),
          "The image's eastern half should be east of its middle; a swapped corner pair mirrors it",
        )
        assertTrue(
          fixture.readPixel(384, Equator).isNear(Black),
          "The image should not reach past the corners it was given",
        )

        assertNotNull(handle.asMutable).setImage(splitImage(64, Color.Green, Color.Red))
        fixture.pumpUntilPixel(
          "the replacement image's western half to be drawn",
          64,
          Equator,
          Green,
        )
        assertTrue(fixture.readPixel(192, Equator).isNear(Red))
      }
    }

  /** Premultiplying twice would draw a quarter of the red; not at all would draw all of it. */
  @Test
  fun a_translucent_image_source_blends_once(): MapTestResult = runMapTest {
    createMapFixture().use { fixture ->
      fixture.loadStyle(BlackStyle)
      val style = assertNotNull(fixture.style)

      val translucent = splitImage(64, Color(255, 0, 0, 128), Color(255, 0, 0, 128))
      val source = ImageSource("image", WesternHalf, translucent)
      fixture.state.style.sources.add(source)
      style.install(
        TestLayer("image-layer", "raster", source).apply {
          paint("raster-fade-duration", JsonPrimitive(0))
        },
      )

      fixture.pumpUntilPixel("the half-alpha image over black", 64, Equator, HalfRed)
    }
  }

  @Test
  fun handle_writes_apply_in_call_order(): MapTestResult = runMapTest {
    createMapFixture().use { fixture ->
      fixture.loadStyle(BlackStyle)
      val style = assertNotNull(fixture.style)
      val red = splitImage(64, Color.Red, Color.Red)
      val green = splitImage(64, Color.Green, Color.Green)

      val source = ImageSource("image", WesternHalf, green)
      val handle = checkNotNull(fixture.state.style.sources.add(source))
      style.install(TestLayer("image-layer", "raster", source))
      handle.setImage(red)
      handle.setBounds(EasternHalf)
      handle.setImage(green)

      fixture.pumpUntilPixel("the last image at the last bounds", 384, Equator, Green)
      assertTrue(fixture.readPixel(128, Equator).isNear(Black), "The first bounds were replaced")
    }
  }

  @Test
  fun write_while_bitmap_image_source_add_is_pending_is_not_overwritten(): MapTestResult =
    runMapTest {
      createMapFixture().use { fixture ->
        fixture.loadStyle(BlackStyle)
        val style = assertNotNull(fixture.style)
        val red = splitImage(64, Color.Red, Color.Red)
        val green = splitImage(64, Color.Green, Color.Green)
        val corners =
          listOf(
            WesternHalf.topLeft,
            WesternHalf.topRight,
            WesternHalf.bottomRight,
            WesternHalf.bottomLeft,
          )

        val added = style.addImageSourceImage("image", corners, red)
        // Submitted before the initial add completes; must execute after the initial bitmap upload.
        style.updateImageSource("image", image = green)
        style.install(TestLayer("image-layer", "raster", ImageSource("image", WesternHalf, red)))
        added.await()

        fixture.pumpUntilPixel("the newer image to win over the initial bitmap", 64, Equator, Green)
      }
    }

  @Test
  fun refused_removal_while_bitmap_image_source_add_is_pending_still_uploads_pixels():
    MapTestResult = runMapTest {
    createMapFixture().use { fixture ->
      fixture.loadStyle(BlackStyle)
      val style = assertNotNull(fixture.style)
      val red = splitImage(64, Color.Red, Color.Red)
      val corners =
        listOf(
          WesternHalf.topLeft,
          WesternHalf.topRight,
          WesternHalf.bottomRight,
          WesternHalf.bottomLeft,
        )

      val added = style.addImageSourceImage("image", corners, red)
      style.install(TestLayer("image-layer", "raster", ImageSource("image", WesternHalf, red)))
      // Refused by the engine because image-layer references the source; initial pixels must still
      // upload.
      val removed = style.removeSource("image")
      assertTrue(runCatching { removed.await() }.isFailure)
      added.await()

      fixture.pumpUntilPixel("the retained image source to draw its pixels", 64, Equator, Red)
    }
  }

  @Test
  fun updating_url_replacement_before_old_bitmap_removal_completes_applies_update(): MapTestResult =
    runMapTest {
      createMapFixture().use { fixture ->
        fixture.loadStyle(BlackStyle)
        val style = assertNotNull(fixture.style)
        val red = splitImage(64, Color.Red, Color.Red)
        val green = splitImage(64, Color.Green, Color.Green)
        val corners =
          listOf(
            WesternHalf.topLeft,
            WesternHalf.topRight,
            WesternHalf.bottomRight,
            WesternHalf.bottomLeft,
          )

        val addedOld = style.addImageSourceImage("image", corners, red)
        val removedOld = style.removeSource("image")
        val addedReplacement = style.addSource("image", imageSourceJson(url = null, corners))
        // Update the URL-backed replacement before the old bitmap source's removal completes.
        style.updateImageSource("image", image = green)
        style.install(TestLayer("image-layer", "raster", ImageSource("image", WesternHalf, green)))
        addedOld.await()
        removedOld.await()
        addedReplacement.await()

        fixture.pumpUntilPixel(
          "the replacement source's first update to survive old removal",
          64,
          Equator,
          Green,
        )
      }
    }

  @Test
  fun a_prepared_image_is_reused_across_style_reloads(): MapTestResult = runMapTest {
    createMapFixture().use { fixture ->
      val red = splitImage(64, Color.Red, Color.Red)
      for (baseStyle in listOf(BlackStyle, OtherBlackStyle)) {
        fixture.loadStyle(baseStyle)
        val source = ImageSource("image", WesternHalf, red)
        fixture.state.style.sources.add(source)
        assertNotNull(fixture.style).install(TestLayer("image-layer", "raster", source))
        fixture.pumpUntilPixel("the prepared image in $baseStyle", 64, Equator, Red)
      }
    }
  }

  private fun splitImage(size: Int, left: Color, right: Color): PreparedImage {
    val bitmap = ImageBitmap(size, size)
    val canvas = Canvas(bitmap)
    val half = size / 2f
    canvas.drawRect(Rect(0f, 0f, half, size.toFloat()), Paint().apply { color = left })
    canvas.drawRect(Rect(half, 0f, size.toFloat(), size.toFloat()), Paint().apply { color = right })
    return PreparedImage.fromBitmap(bitmap)
  }

  private companion object {
    const val Equator = 256

    val Red = RgbaPixel(red = 255, green = 0, blue = 0, alpha = 255)
    val Green = RgbaPixel(red = 0, green = 255, blue = 0, alpha = 255)
    val Black = RgbaPixel(red = 0, green = 0, blue = 0, alpha = 255)
    val HalfRed = RgbaPixel(red = 128, green = 0, blue = 0, alpha = 255)

    val WesternHalf =
      PositionQuad(
        topLeft = Position(-180.0, 85.0),
        topRight = Position(0.0, 85.0),
        bottomRight = Position(0.0, -85.0),
        bottomLeft = Position(-180.0, -85.0),
      )

    val EasternHalf =
      PositionQuad(
        topLeft = Position(0.0, 85.0),
        topRight = Position(180.0, 85.0),
        bottomRight = Position(180.0, -85.0),
        bottomLeft = Position(0.0, -85.0),
      )

    val BlackStyle =
      BaseStyle.Json(
        """
        {
          "version": 8,
          "sources": {},
          "layers": [
            { "id": "bg", "type": "background", "paint": { "background-color": "#000000" } }
          ]
        }
        """
          .trimIndent(),
      )

    val OtherBlackStyle =
      BaseStyle.Json(
        """
        {
          "version": 8,
          "sources": {},
          "layers": [
            { "id": "other-bg", "type": "background", "paint": { "background-color": "#000000" } }
          ]
        }
        """
          .trimIndent(),
      )
  }
}
