package org.maplibre.compose.location

import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class LocationPuckPluginJvmTest {
  @Test
  fun extraction_uses_fresh_private_temp_directory() {
    val first = Path.of(extractLocationPuckLibrary())
    val second = Path.of(extractLocationPuckLibrary())
    try {
      assertTrue(Files.isRegularFile(first))
      assertTrue(Files.isRegularFile(second))
      assertNotEquals(first.parent, second.parent)
      assertContentEquals(Files.readAllBytes(first), Files.readAllBytes(second))
      if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
        val perms = PosixFilePermissions.toString(Files.getPosixFilePermissions(first.parent))
        assertEquals("rwx------", perms)
      }
    } finally {
      Files.deleteIfExists(first)
      Files.deleteIfExists(first.parent)
      Files.deleteIfExists(second)
      Files.deleteIfExists(second.parent)
    }
  }
}
