package org.maplibre.compose.map

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeout
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.layer.CircleLayer
import org.maplibre.compose.network.MapResourceError
import org.maplibre.compose.network.MapResourceLoad
import org.maplibre.compose.source.GeoJsonData
import org.maplibre.compose.source.GeoJsonSource
import org.maplibre.compose.source.GeoJsonSourceHandle
import org.maplibre.compose.source.VectorTileSource
import org.maplibre.compose.source.VectorTileSourceHandle
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.PreparedImage
import org.maplibre.compose.style.ResolvedStyleImage
import org.maplibre.compose.style.StyleLoadState
import org.maplibre.compose.testing.MapTestResult
import org.maplibre.compose.testing.RgbaPixel
import org.maplibre.compose.testing.runMapTest
import org.maplibre.compose.testing.setImage

/** How a snapshotter publishes its style state, on a real offscreen runtime. */
class SnapshotStyleStateTest {
  @Test
  fun a_published_snapshot_style_accepts_imperative_source_and_image_commands(): MapTestResult =
    runMapTest {
      val source =
        GeoJsonSource(
          id = "imperative",
          data = GeoJsonData.JsonString("""{"type":"FeatureCollection","features":[]}"""),
        )
      withTestSnapshotter(EmptyStyle) { _, snapshotter ->
        val style = snapshotter.style
        snapshotter.capture(Size)

        val sourceHandle = checkNotNull(style.sources.add(source))
        assertEquals("imperative", sourceHandle.id)
        assertIs<GeoJsonSourceHandle>(style.sources["imperative"])
        val imageHandle = style.setImage("imperative", ImageBitmap(1, 1))
        imageHandle.remove()
        sourceHandle.remove()
        assertTrue(style.sources.none())
        assertNull(style.images["imperative"])

        val currentSource = checkNotNull(style.sources.add(source))
        val currentImage = style.setImage("imperative", ImageBitmap(1, 1))
        // These handles removed their own resources: using them again is misuse.
        assertFailsWith<IllegalStateException> { sourceHandle.remove() }
        assertFailsWith<IllegalStateException> { imageHandle.remove() }
        assertNotNull(style.sources["imperative"])
        assertNotNull(style.images["imperative"])

        style.asMutable!!.baseStyle = backgroundStyle("#000000")
        // Handles that expired with the base style ignore their removal.
        currentSource.remove()
        currentImage.remove()
      }
    }

  @Test
  fun a_closed_snapshotter_rejects_style_calls_before_its_cleanup_finishes(): MapTestResult =
    runMapTest {
      withTestSnapshotter(EmptyStyle) { _, snapshotter ->
        snapshotter.capture(Size)
        val source = vectorSource("imperative")
        assertNotNull(snapshotter.style.sources.add(source))
        val handle = checkNotNull(snapshotter.style.sources[source])
        val baseStyle = checkNotNull(snapshotter.style.asMutable)

        snapshotter.close()

        assertFailsWith<IllegalStateException> { handle.resetFeatureStates("layer") }
        assertFailsWith<IllegalStateException> { baseStyle.baseStyle = BaseStyle.Json("{}") }
        assertFailsWith<IllegalStateException> {
          snapshotter.style.images.set(
            "late",
            ResolvedStyleImage(PreparedImage.fromBitmap(ImageBitmap(1, 1))),
          )
        }
        snapshotter.awaitClosed()
      }
    }

  @Test
  fun reused_snapshot_style_preserves_existing_resource_handles(): MapTestResult = runMapTest {
    val baseStyle =
      BaseStyle.Json(
        """
        {
          "version": 8,
          "sources": {
            "base-source": {"type": "geojson", "data": {"type": "FeatureCollection", "features": []}}
          },
          "layers": [{"id": "base-layer", "type": "background"}]
        }
        """
          .trimIndent(),
      )
    withTestSnapshotter(baseStyle) { _, snapshotter ->
      val style = snapshotter.style
      snapshotter.capture(Size)
      val sourceHandle = checkNotNull(style.sources["base-source"])
      val layerHandle = checkNotNull(style.layers["base-layer"])

      snapshotter.capture(Size)

      assertSame(sourceHandle, style.sources["base-source"])
      assertSame(layerHandle, style.layers["base-layer"])
      assertEquals("", sourceHandle.attributionHtml)
      assertNull(layerHandle.getProperty("background-opacity"))
      style.asMutable!!.baseStyle = EmptyStyle
      assertNull(sourceHandle.asMutable)
      assertNull(layerHandle.getProperty("background-opacity"))
    }
  }

  @Test
  fun reused_snapshot_style_invalidates_a_structurally_replaced_source(): MapTestResult =
    runMapTest {
      var attribution by mutableStateOf("original")
      withTestSnapshotter(
        EmptyStyle,
        HeldTiles(hold = { false }).provider,
        content = { CircleLayer("circles", vectorSource(attribution), sourceLayer = "points") },
      ) { _, snapshotter ->
        snapshotter.capture(Size)
        val stale = assertIs<VectorTileSourceHandle>(snapshotter.style.sources["shared"])
        assertEquals("original", stale.attributionHtml)

        attribution = "replacement"
        snapshotter.capture(Size)

        // The replaced source's handle expired: it does nothing rather than throw.
        stale.resetFeatureStates("layer")
        val current = assertIs<VectorTileSourceHandle>(snapshotter.style.sources["shared"])
        assertNotSame(stale, current)
        assertEquals("replacement", current.attributionHtml)
      }
    }

  @Test
  fun writes_during_a_capture_that_reuses_the_style_apply_at_once(): MapTestResult = runMapTest {
    val tiles = HeldTiles(hold = { it.url.startsWith("$SnapshotTileHost/1/") })
    withTestSnapshotter(snapshotTileStyle(), tiles.provider) { _, snapshotter ->
      try {
        snapshotter.capture(Size) { cameraPosition = CameraPosition(zoom = 0.0) }
        val source = vectorSource("imperative")
        assertNotNull(snapshotter.style.sources.add(source))
        val handle = checkNotNull(snapshotter.style.sources[source])

        val capture = async {
          snapshotter.capture(Size) { cameraPosition = CameraPosition(zoom = 1.0) }
        }
        tiles.awaitHeld(capture)

        // The capture reuses the loaded style, so it stays ready and takes writes immediately.
        assertEquals(StyleLoadState.Ready, snapshotter.style.loadState)
        assertNotNull(snapshotter.style.sources[handle.id]?.asMutable)
        snapshotter.style.images.set(
          "crossing",
          ResolvedStyleImage(PreparedImage.fromBitmap(ImageBitmap(1, 1))),
        )
        assertNotNull(withTimeout(30.seconds) { snapshotter.style.images["crossing"] })

        tiles.release.complete(Unit)
        capture.await()
        assertEquals(StyleLoadState.Ready, snapshotter.style.loadState)
      } finally {
        tiles.release.complete(Unit)
      }
    }
  }

  @Test
  fun a_stale_capture_failure_does_not_claim_a_newer_base_style(): MapTestResult = runMapTest {
    val tiles =
      HeldTiles(
        hold = { it.url.startsWith("$SnapshotTileHost/0/") },
        respond = { MapResourceLoad.Failed(MapResourceError.Server, "fixture server failure") },
      )
    withTestSnapshotter(snapshotTileStyle(), tiles.provider) { _, snapshotter ->
      try {
        supervisorScope {
          val stale = async {
            snapshotter.capture(Size) { cameraPosition = CameraPosition(zoom = 0.0) }
          }
          tiles.awaitHeld(stale)

          snapshotter.style.asMutable!!.baseStyle = backgroundStyle("#00ff00")
          tiles.release.complete(Unit)

          assertFailsWith<MapSnapshotException> { stale.await() }
        }
        assertEquals(StyleLoadState.Pending, snapshotter.style.loadState)
        val image = snapshotter.capture(Size)
        assertEquals(RgbaPixel(red = 0, green = 255, blue = 0, alpha = 255), image.pixelAt(0, 0))
        assertEquals(StyleLoadState.Ready, snapshotter.style.loadState)
      } finally {
        tiles.release.complete(Unit)
      }
    }
  }

  private companion object {
    val Size = DpSize(64.dp, 64.dp)
    val EmptyStyle = backgroundStyle("#ffffff")

    fun vectorSource(attribution: String): VectorTileSource =
      VectorTileSource(id = "shared", tiles = listOf("$SnapshotTileHost/{z}/{x}/{y}.pbf")) {
        attributionHtml = attribution
      }
  }
}
