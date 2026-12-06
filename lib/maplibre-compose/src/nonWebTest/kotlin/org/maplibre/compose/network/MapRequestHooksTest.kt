package org.maplibre.compose.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import org.maplibre.compose.network.internal.toCommon
import org.maplibre.compose.network.internal.toHttpHeaderRules
import org.maplibre.compose.network.internal.toResourceTransform
import org.maplibre.nativeffi.HttpHeader
import org.maplibre.nativeffi.HttpHeaderRule
import org.maplibre.nativeffi.ResourceKind
import org.maplibre.nativeffi.ResourceKindFlag
import org.maplibre.nativeffi.ResourceTransformRule
import org.maplibre.nativeffi.UrlMatchFlag
import org.maplibre.nativeffi.UrlQueryParameter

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
  fun request_rules_become_native_rules_that_need_no_callback() {
    val rules = MapRequestRules {
      addQueryParameters(
        "https://tiles.example.com/**",
        mapOf("key" to "k"),
        setOf(MapResourceKind.Tile, MapResourceKind.SpriteJson),
      )
      addHeaders("https://tiles.example.com/*", mapOf("Authorization" to "Bearer t"))
    }

    val transform = assertNotNull(rules.toResourceTransform())
    assertNull(transform.callback)
    assertEquals(
      listOf(
        ResourceTransformRule(
          kinds = ResourceKindFlag.TILE or ResourceKindFlag.SPRITE_JSON,
          flags = UrlMatchFlag.GLOB,
          url = "https://tiles.example.com/**",
          parameters = listOf(UrlQueryParameter("key", "k")),
        ),
      ),
      transform.rules,
    )
    assertEquals(
      listOf(
        HttpHeaderRule(
          kinds = ResourceKindFlag.NONE,
          flags = UrlMatchFlag.GLOB,
          url = "https://tiles.example.com/*",
          headers = listOf(HttpHeader("Authorization", "Bearer t")),
        ),
      ),
      rules.toHttpHeaderRules(),
    )
  }

  @Test
  fun an_empty_rule_list_installs_no_transform() {
    assertNull(MapRequestRules.Empty.toResourceTransform())
    assertEquals(emptyList(), MapRequestRules.Empty.toHttpHeaderRules())
  }
}
