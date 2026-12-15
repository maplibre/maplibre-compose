package org.maplibre.compose.style

import androidx.compose.runtime.Immutable
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.maplibre.compose.internal.formatToString
import org.maplibre.compose.internal.redactUrl

private const val MaxUnicodeCodePoint = 0x10FFFF

/**
 * A font file that MapLibre loads on demand to shape and draw text.
 *
 * Supply a list to
 * [MapRuntimeOptions.fallbackFontFaces][org.maplibre.compose.map.MapRuntimeOptions.fallbackFontFaces]
 * for scripts that a style's fonts cannot shape (such as Arabic, Devanagari, or Myanmar) or glyphs
 * that a style lacks.
 *
 * [toString] shortens [url] to its scheme and host, because the rest can hold an access token.
 *
 * @property url The font file's URL. MapLibre fetches `http:` and `https:` URLs over the network
 *   and reads other URLs, such as `file:` URLs and Compose Multiplatform's `Res.getUri` URIs, as
 *   packaged resources (or fetches them in the browser). The runtime's
 *   [MapRequestInterceptor][org.maplibre.compose.network.MapRequestInterceptor] and
 *   [MapResourceProvider][org.maplibre.compose.network.MapResourceProvider] receive these requests
 *   with [MapResourceKind.Glyphs][org.maplibre.compose.network.MapResourceKind.Glyphs].
 * @property unicodeRange Inclusive Unicode code point ranges that this font covers, such as
 *   `0x0900..0x097F` for Devanagari. Empty (the default) covers all Unicode code points. Specifying
 *   ranges lets MapLibre load the file only when a label uses one of those code points.
 * @throws IllegalArgumentException if [url] is blank, or if any range in [unicodeRange] is empty or
 *   outside `0x0000..0x10FFFF`.
 */
@Immutable
public class FontFace
private constructor(
  public val url: String,
  public val unicodeRange: List<IntRange>,
  @Suppress("UNUSED_PARAMETER") copied: Unit,
) {
  /** Creates a font face for [url] covering [unicodeRange] (or all code points when empty). */
  public constructor(
    url: String,
    unicodeRange: List<IntRange> = emptyList(),
  ) : this(url = url, unicodeRange = unicodeRange.toList(), copied = Unit)

  init {
    require(url.isNotBlank()) { "FontFace url must not be blank" }
    for (range in unicodeRange) {
      require(!range.isEmpty()) { "FontFace unicodeRange entry must not be empty, was $range" }
      require(range.first >= 0 && range.last <= MaxUnicodeCodePoint) {
        "FontFace unicodeRange must be within U+0000..U+10FFFF, was $range"
      }
    }
  }

  override fun equals(other: Any?): Boolean =
    other is FontFace && url == other.url && unicodeRange == other.unicodeRange

  override fun hashCode(): Int = 31 * url.hashCode() + unicodeRange.hashCode()

  override fun toString(): String =
    formatToString(
      "FontFace",
      "url" to redactUrl(url),
      "unicodeRange" to unicodeRange.map(::formatUnicodeRange),
    )
}

/**
 * Serializes [this] as the JSON array that MapLibre Native's `fallbackFontFaces` option expects, or
 * an empty string when no fallback font faces are configured.
 */
internal fun List<FontFace>.toFallbackFontFacesJson(): String {
  if (isEmpty()) return ""
  return buildJsonArray {
    for (face in this@toFallbackFontFacesJson) {
      addJsonObject {
        put("url", face.url)
        if (face.unicodeRange.isNotEmpty()) {
          putJsonArray("unicode-range") {
            for (range in face.unicodeRange) {
              add(formatUnicodeRange(range))
            }
          }
        }
      }
    }
  }
    .toString()
}

internal fun formatUnicodeRange(range: IntRange): String =
  "U+${range.first.toUnicodeHex()}-${range.last.toUnicodeHex()}"

private fun Int.toUnicodeHex(): String = toString(16).uppercase().padStart(4, '0')
