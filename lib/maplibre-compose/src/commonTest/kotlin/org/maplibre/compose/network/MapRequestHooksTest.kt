package org.maplibre.compose.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import org.maplibre.compose.network.internal.MapResourceConfig
import org.maplibre.compose.network.internal.toCommon
import org.maplibre.compose.network.internal.transformResponse
import org.maplibre.nativeffi.HttpHeader
import org.maplibre.nativeffi.ResourceKind
import org.maplibre.nativeffi.ResourceTransformResponse

class MapRequestHooksTest {

  @Test
  fun a_kind_takes_the_engine_name() {
    assertEquals(MapResourceKind.SpriteJson, ResourceKind.SPRITE_JSON.toCommon())
    assertEquals(MapResourceKind.Unknown, ResourceKind.UNKNOWN.toCommon())
  }

  @Test
  fun a_kind_from_a_newer_engine_keeps_its_number() {
    assertEquals("99", ResourceKind(rawValue = 99u).toCommon().value)
  }

  @Test
  fun interceptor_produces_rewritten_url_and_headers_in_one_transform_response() {
    val interceptor = MapRequestInterceptor { request ->
      if (
        request.kind == MapResourceKind.Tile && request.url.startsWith("https://tiles.example.com/")
      ) {
        MapRequestTransform(
          url = "${request.url}?key=k",
          headers = mapOf("Authorization" to "Bearer t"),
        )
      } else {
        null
      }
    }
    val config = MapResourceConfig(interceptor = interceptor)

    assertEquals(
      ResourceTransformResponse(
        url = "https://tiles.example.com/0.pbf?key=k",
        headers = listOf(HttpHeader("Authorization", "Bearer t")),
      ),
      assertNotNull(config.transformResponse(ResourceKind.TILE, "https://tiles.example.com/0.pbf")),
    )
    assertNull(config.transformResponse(ResourceKind.STYLE, "https://other.example.com/style.json"))
  }

  @Test
  fun a_no_op_interceptor_returns_no_transform_response() {
    val returningNull = MapResourceConfig(interceptor = MapRequestInterceptor { null })
    assertNull(
      returningNull.transformResponse(ResourceKind.TILE, "https://tiles.example.com/0.pbf"),
    )

    val returningEmpty =
      MapResourceConfig(interceptor = MapRequestInterceptor { MapRequestTransform() })
    assertNull(
      returningEmpty.transformResponse(ResourceKind.TILE, "https://tiles.example.com/0.pbf"),
    )
  }
}
