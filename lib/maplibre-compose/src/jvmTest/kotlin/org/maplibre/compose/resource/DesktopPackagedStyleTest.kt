package org.maplibre.compose.resource

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.maplibre.compose.map.internal.BridgeMapFixture
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.testing.runMapTest

/** A style loaded by a real map from the URI shapes an application ships one in. */
class DesktopPackagedStyleTest {

  private val resources = PackagedResourceFixture()

  @AfterTest
  fun cleanUp() {
    resources.close()
  }

  @Test
  fun `a style packaged in a jar loads`() = runMapTest {
    val url =
      resources.jarEntry(
        jarName = "demo app.jar",
        entryPath = "composeResources/thé mé/style.json",
        entries = mapOf("composeResources/thé mé/style.json" to style("packaged-in-jar")),
      )

    assertStyleLoads(url, "packaged-in-jar")
  }

  /**
   * MapLibre Native routes `file:` styles to its local file source. This tests that source's
   * handling of percent-encoded non-ASCII paths.
   */
  @Test
  fun `a style beside the application loads from a path with spaces and no ASCII`() = runMapTest {
    val url = resources.file("style sheets/スタイル/style.json", style("read-from-file"))

    assertStyleLoads(url, "read-from-file")
  }

  private suspend fun assertStyleLoads(url: String, layerId: String) {
    BridgeMapFixture.create().use { fixture ->
      fixture.loadStyle(BaseStyle.Uri(url))

      assertEquals(emptyList(), fixture.errors, "the map reported errors loading $url")
      val style = assertNotNull(fixture.style, "the style should have reached the callbacks")
      val layerIds = style.layerSummaries().map { it.id }
      assertTrue(layerId in layerIds, "Expected the packaged style's own layer. Got $layerIds")
    }
  }

  /**
   * A style with one identifiable layer and no sources, sprites, or glyphs, so the style itself is
   * the only resource the map asks for.
   */
  private fun style(layerId: String) =
    """
    {
      "version": 8,
      "name": "packaged",
      "sources": {},
      "layers": [
        { "id": "$layerId", "type": "background", "paint": { "background-color": "#402060" } }
      ]
    }
    """
      .trimIndent()
}
