package org.maplibre.compose.map.internal

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlinx.io.files.Path

class CachePathTest {
  @Test
  fun a_missing_file_still_gets_one_absolute_lexical_form() {
    val phantom = File(File(".").canonicalFile, "cache-path-missing-${System.nanoTime()}")
    val missing = File(phantom, "nested/../cache.db")
    assertFalse(missing.exists())
    assertEquals(File(phantom, "cache.db").path, normalizeCachePath(Path(missing.path)).toString())
  }

  @Test
  fun two_spellings_of_the_same_location_compare_equal() {
    val phantom = File(File(".").canonicalFile, "cache-path-missing-${System.nanoTime()}")
    val dotted = Path(File(phantom, "./nested/../cache.db").path)
    val plain = Path(File(phantom, "cache.db").path)
    assertEquals(normalizeCachePath(dotted), normalizeCachePath(plain))
  }
}
