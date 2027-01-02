package org.maplibre.compose.style

import androidx.compose.ui.text.intl.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.maplibre.compose.map.MapRuntimeOptions
import org.maplibre.compose.map.internal.isBcp47LanguageTag
import org.maplibre.compose.map.internal.toEngineTextLanguage

class FontFaceTest {
  @Test
  fun validates_url_and_unicode_ranges() {
    assertFailsWith<IllegalArgumentException> { FontFace(url = "  ") }
    assertFailsWith<IllegalArgumentException> {
      FontFace(url = "https://example.test/a.ttf", unicodeRange = listOf(0x097F..0x0900))
    }
    assertFailsWith<IllegalArgumentException> {
      FontFace(url = "https://example.test/a.ttf", unicodeRange = listOf(-1..0x007F))
    }
    assertFailsWith<IllegalArgumentException> {
      FontFace(url = "https://example.test/a.ttf", unicodeRange = listOf(0x0000..0x110000))
    }
  }

  @Test
  fun copies_ranges_redacts_url_and_serializes_engine_json() {
    val ranges = mutableListOf(0x0900..0x097F, 0x0905..0x0905, 0x1F600..0x1F64F)
    val restricted =
      FontFace("https://fonts.example.test/private/Noto.ttf?token=secret", unicodeRange = ranges)
    ranges += 0xA8E0..0xA8FF

    assertEquals(3, restricted.unicodeRange.size)
    val rendered = restricted.toString()
    assertTrue("https://fonts.example.test" in rendered && "U+0900-097F" in rendered, rendered)
    assertFalse("secret" in rendered || "Noto.ttf" in rendered, rendered)

    assertNull(emptyList<FontFace>().toFallbackFontFacesJson())
    val array =
      Json.parseToJsonElement(
          assertNotNull(
            listOf(restricted, FontFace("https://example.test/all.ttf")).toFallbackFontFacesJson(),
          ),
        )
        .jsonArray
    assertEquals(
      listOf("U+0900-097F", "U+0905-0905", "U+1F600-1F64F"),
      array[0].jsonObject["unicode-range"]?.jsonArray?.map { it.jsonPrimitive.content },
    )
    assertFalse("unicode-range" in array[1].jsonObject)

    val faces = mutableListOf(restricted)
    val options = MapRuntimeOptions { fallbackFontFaces = faces }
    faces.clear()
    assertEquals(listOf(restricted), options.fallbackFontFaces)
  }

  @Test
  fun converts_locale_and_checks_bcp47_tags() {
    assertEquals("", (null as Locale?).toEngineTextLanguage())
    assertEquals("sr", Locale("sr").toEngineTextLanguage())
    assertEquals("zh-Hant-TW", Locale("zh-Hant-TW").toEngineTextLanguage())

    for (invalid in listOf("", "en_US.UTF-8", "sr-", "-sr", "sr Latn", "toolongsubtag")) {
      assertFalse(isBcp47LanguageTag(invalid), invalid)
    }
  }
}
