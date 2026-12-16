package org.maplibre.compose.demoapp

import org.maplibre.compose.demoapp.generated.Res
import org.maplibre.compose.style.BaseStyle

/**
 * The demo key for api.protomaps.com, shared by the Protomaps styles and MaterialStyleDemo. Get
 * your own key at https://app.protomaps.com/ when copying this code.
 */
internal const val ProtomapsApiKey = "73c45a97eddd43fb"

/**
 * A base map style plus the metadata a demo needs to draw on it.
 *
 * The enums in this file are the styles the user can pick from the settings, independent of the
 * selected demo. Define a private style with [Demo.preferredLightStyle] when it requires the demo's
 * layers and should not appear in settings. See MaterialStyleDemo for an example.
 */
interface DemoStyle {
  val displayName: String
  val base: BaseStyle
  val isDark: Boolean

  /**
   * The font stack a demo's own symbol layers should ask for. Per-style, because each style's glyph
   * endpoint serves a different set of font names.
   */
  val textFont: List<String>
    get() = listOf("Noto Sans Regular")
}

/**
 * The styles the user can pick from, in picker order.
 *
 * Top-level rather than on [DemoStyle] because a list of implementors must not live on the type
 * they implement: initializing an enum entry first initializes the interface, and reading `entries`
 * there would re-enter the enum before its entries array is assigned.
 */
val allDemoStyles: List<DemoStyle> =
  OpenFreeMap.entries + Protomaps.entries + Versatiles.entries + OtherStyles.entries

enum class OpenFreeMap(
  override val isDark: Boolean = false,
  label: String? = null,
  slug: String? = null,
) : DemoStyle {
  Bright,
  Liberty,
  Positron,
  DarkMatter(isDark = true, label = "Dark Matter", slug = "dark"),
  Fiord(isDark = true);

  override val displayName = "${label ?: name} (OpenFreeMap)"

  override val base =
    BaseStyle.Uri("https://tiles.openfreemap.org/styles/${slug ?: name.lowercase()}")
}

enum class Protomaps(override val isDark: Boolean = false) : DemoStyle {
  Light,
  Dark(true),
  White,
  Grayscale,
  Black(true);

  override val displayName = "$name (Protomaps)"

  override val base =
    BaseStyle.Uri(
      "https://api.protomaps.com/styles/v5/${name.lowercase()}/en.json?key=$ProtomapsApiKey",
    )
}

enum class Versatiles(
  override val isDark: Boolean = false,
  // VersaTiles vector styles name their fonts in snake case; Satellite uses OpenFreeMap glyphs.
  override val textFont: List<String> = listOf("noto_sans_regular"),
) : DemoStyle {
  Colorful,
  Eclipse(isDark = true),
  Graybeard,
  Satellite(isDark = true, textFont = listOf("Noto Sans Regular"));

  override val displayName = "$name (Versatiles)"

  override val base = BaseStyle.Uri(Res.getUri("files/styles/${name.lowercase()}.json"))
}

enum class OtherStyles(
  override val displayName: String,
  override val base: BaseStyle,
  override val isDark: Boolean = false,
  override val textFont: List<String> = listOf("Noto Sans Regular"),
) : DemoStyle {
  OpenStreetMaps(
    displayName = "OpenStreetMaps Carto",
    base = BaseStyle.Uri(Res.getUri("files/styles/osm-raster.json")),
  ),
  Americana(
    displayName = "Americana",
    base = BaseStyle.Uri("https://americanamap.org/style.json"),
    textFont = listOf("Americana-Regular"),
  ),
  Gouache(
    displayName = "Gouache",
    base = BaseStyle.Uri("https://code.sargunv.dev/gouache/style.json"),
    textFont = listOf("Mona Sans Regular", "Noto Sans Regular"),
  ),
}
