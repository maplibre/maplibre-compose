package org.maplibre.compose.logging

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import org.maplibre.compose.map.internal.BridgeMapFixture
import org.maplibre.compose.network.MapResourceError
import org.maplibre.compose.network.MapResourceLoad
import org.maplibre.compose.network.MapResourceProvider
import org.maplibre.compose.network.internal.MapResourceConfig
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.testing.RecordingList
import org.maplibre.compose.testing.runMapTest
import org.maplibre.compose.testing.withTestMapRuntime

/** A map still draws without the parts it can't use, so only the log says what is missing. */
class EngineDiagnosticsTest {

  private val previousLogger = MapLogging.logger

  @BeforeTest
  fun captureEngineRecords() {
    Captured.clear()
    MapLogging.logger = MapLogger { record ->
      if (record.source == MapLogSource.Engine) Captured += record
      previousLogger?.log(record)
    }
  }

  @AfterTest
  fun restoreLogger() {
    MapLogging.logger = previousLogger
  }

  @Test
  fun a_map_logs_each_warning_of_its_style_once() = runMapTest {
    BridgeMapFixture.create().use { fixture ->
      fixture.loadStyle(StyleWithWarnings)
      fixture.awaitUntil("the style warning") { Captured.any() }
      fixture.awaitRendered()
      assertStyleWarning()
    }
  }

  @Test
  fun a_snapshotter_logs_each_warning_of_its_style_once() = runMapTest {
    withTestMapRuntime { runtime ->
      val snapshotter = runtime.createSnapshotter(StyleWithWarnings)
      try {
        repeat(2) { snapshotter.capture(DpSize(64.dp, 64.dp)) }
        assertStyleWarning()
      } finally {
        snapshotter.close()
        snapshotter.awaitClosed()
      }
    }
  }

  @Test
  fun a_map_logs_the_tiles_glyphs_and_sprites_that_failed_to_load() = runMapTest {
    val provider =
      MapResourceProvider(
        accepts = { it.url.startsWith(Host) },
        load = {
          if (it.url.endsWith(".geojson")) MapResourceLoad.Bytes(Point.encodeToByteArray())
          else MapResourceLoad.Failed(MapResourceError.Server, "fixture failure")
        },
      )
    BridgeMapFixture.create(resourceConfig = MapResourceConfig(null, provider)).use { fixture ->
      fixture.loadStyle(StyleWithFailingResources)
      for (resource in listOf("tile 0/0/0 of source 'tiles'", "glyphs 0-255", "sprite")) {
        fixture.awaitUntil("the failed $resource to be logged") {
          Captured.any { resource in it.message && "fixture failure" in it.message }
        }
      }
      assertEquals(setOf(MapLogLevel.Warning), Captured.toList().map { it.level }.toSet())
    }
  }

  private fun assertStyleWarning() {
    val record = Captured.toList().single()
    assertEquals(MapLogLevel.Warning, record.level)
    assertEquals(
      "Style warning: center coordinate must be a longitude, latitude pair",
      record.message,
    )
  }

  private companion object {
    val Captured = RecordingList<MapLogRecord>()

    const val Host = "https://resources.example.test"

    const val Point =
      """{"type":"Feature","geometry":{"type":"Point","coordinates":[0,0]},"properties":{}}"""

    val StyleWithWarnings =
      BaseStyle.Json("""{"version":8,"center":[false],"sources":{},"layers":[]}""")

    val StyleWithFailingResources =
      BaseStyle.Json(
        """
        {
          "version": 8,
          "glyphs": "$Host/{fontstack}/{range}.pbf",
          "sprite": "$Host/sprite",
          "sources": {
            "tiles": {"type": "vector", "tiles": ["$Host/{z}/{x}/{y}.pbf"], "maxzoom": 0},
            "point": {"type": "geojson", "data": "$Host/point.geojson"}
          },
          "layers": [
            {"id": "circles", "type": "circle", "source": "tiles", "source-layer": "circles"},
            {
              "id": "labels",
              "type": "symbol",
              "source": "point",
              "layout": {"text-field": "label", "icon-image": "icon"}
            }
          ]
        }
        """
          .trimIndent(),
      )
  }
}
