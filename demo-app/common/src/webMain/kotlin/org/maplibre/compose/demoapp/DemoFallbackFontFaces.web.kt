package org.maplibre.compose.demoapp

import org.maplibre.compose.style.FontFace

private const val NotoBase =
  "https://cdn.jsdelivr.net/gh/notofonts/notofonts.github.io@86ce02c0fe7890f5936c5dffb26fca0797d1be64/fonts"

private fun noto(family: String, vararg ranges: IntRange): FontFace =
  FontFace("$NotoBase/$family/hinted/ttf/$family-Regular.ttf", ranges.toList())

/** Noto fallback fonts for scripts that need shaping in the browser, loaded on demand. */
internal actual fun demoFallbackFontFaces(): List<FontFace> =
  listOf(
    noto(
      "NotoSansArabic",
      0x0600..0x06FF,
      0x0750..0x077F,
      0x0870..0x08FF,
      0xFB50..0xFDFF,
      0xFE70..0xFEFF,
    ),
    noto("NotoSansDevanagari", 0x0900..0x097F, 0xA8E0..0xA8FF),
    noto("NotoSansBengali", 0x0980..0x09FF),
    noto("NotoSansGurmukhi", 0x0A00..0x0A7F),
    noto("NotoSansGujarati", 0x0A80..0x0AFF),
    noto("NotoSansOriya", 0x0B00..0x0B7F),
    noto("NotoSansTamil", 0x0B80..0x0BFF),
    noto("NotoSansTelugu", 0x0C00..0x0C7F),
    noto("NotoSansKannada", 0x0C80..0x0CFF),
    noto("NotoSansMalayalam", 0x0D00..0x0D7F),
    noto("NotoSansSinhala", 0x0D80..0x0DFF),
    noto("NotoSansThai", 0x0E00..0x0E7F),
    noto("NotoSansLao", 0x0E80..0x0EFF),
    noto("NotoSerifTibetan", 0x0F00..0x0FFF),
    noto("NotoSansMyanmar", 0x1000..0x109F, 0xA9E0..0xA9FF, 0xAA60..0xAA7F),
    noto("NotoSansKhmer", 0x1780..0x17FF, 0x19E0..0x19FF),
  )
