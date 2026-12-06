package org.maplibre.compose.source

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.maplibre.compose.source.internal.TileSourceType

class TileSourceTypeTest {
  @Test
  fun reads_the_key_from_compact_or_spaced_json() {
    assertEquals(
      42L,
      TileSourceType.sourceKey(
        """{"type":"org.maplibre.compose.tiles","org.maplibre.compose.key":42,"minzoom":0}""",
      ),
    )
    assertEquals(
      -7L,
      TileSourceType.sourceKey("{ \"org.maplibre.compose.key\" :\n\t-7 }"),
    )
  }

  @Test
  fun skips_the_key_text_as_a_string_value() {
    assertEquals(
      3L,
      TileSourceType.sourceKey(
        """{"name":"org.maplibre.compose.key","org.maplibre.compose.key":3}""",
      ),
    )
  }

  @Test
  fun rejects_a_missing_or_non_integer_key() {
    assertNull(TileSourceType.sourceKey("""{"type":"org.maplibre.compose.tiles"}"""))
    assertNull(TileSourceType.sourceKey("""{"org.maplibre.compose.key":1.5}"""))
    assertNull(TileSourceType.sourceKey("""{"org.maplibre.compose.key":"1"}"""))
  }
}
