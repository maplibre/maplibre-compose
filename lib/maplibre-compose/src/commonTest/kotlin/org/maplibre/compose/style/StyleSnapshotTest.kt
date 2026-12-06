package org.maplibre.compose.style

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.maplibre.compose.layer.Anchor
import org.maplibre.compose.style.internal.LayerDefinition
import org.maplibre.compose.style.internal.SourceDefinition
import org.maplibre.compose.style.internal.StyleSnapshot

class StyleSnapshotTest {
  @Test
  fun a_revision_rejects_a_resource_id_declared_twice() {
    val source = SourceDefinition.Json("duplicate", buildJsonObject { put("type", "vector") })
    val layer = StyleSnapshot.Layer(LayerDefinition(layerJson("twice")), Anchor.Top, null, null)

    assertEquals(
      "Source ID 'duplicate' is declared more than once",
      assertFailsWith<IllegalArgumentException> {
          StyleSnapshot(listOf(source, source), emptyList(), emptyList())
        }
        .message,
    )
    assertEquals(
      "Layer ID 'twice' is declared more than once",
      assertFailsWith<IllegalArgumentException> {
          StyleSnapshot(emptyList(), listOf(layer, layer), emptyList())
        }
        .message,
    )
  }

  private fun layerJson(id: String) = buildJsonObject {
    put("id", id)
    put("type", "background")
  }
}
