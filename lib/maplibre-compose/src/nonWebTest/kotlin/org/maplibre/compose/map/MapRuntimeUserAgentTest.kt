package org.maplibre.compose.map

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class MapRuntimeUserAgentTest {

  @Test
  fun a_user_agent_must_be_printable_ascii() {
    MapRuntimeOptions(MapRuntimeOptions.Standard) { userAgent = "App/1.0 (tab\tok)" }
    for (invalid in listOf("", "App/1.0\n", "Äpp/1.0")) {
      assertFailsWith<IllegalArgumentException>(invalid) {
        MapRuntimeOptions(MapRuntimeOptions.Standard) { userAgent = invalid }
      }
    }
  }

  @Test
  fun a_default_user_agent_replaces_characters_that_are_not_printable_ascii() {
    assertEquals(
      "com.example/1.0-? MapLibreCompose",
      userAgentOf("com.example/1.0-β", null, "MapLibreCompose"),
    )
  }
}
