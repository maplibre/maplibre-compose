package org.maplibre.compose.location

import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class LocationPuckPluginJvmTest {
  @Test
  fun concurrent_first_launches_and_reuse_preserve_and_verify_cached_library() {
    val root = Files.createTempDirectory("mlc-puck-jvm-test-")
    val baseDir = root.resolve("location-puck")
    val workers = 8
    val executor = Executors.newFixedThreadPool(workers)
    val startGate = CountDownLatch(1)
    try {
      val futures =
        List(workers) {
          executor.submit<Path> {
            startGate.await()
            Path.of(extractLocationPuckLibrary(baseDir = baseDir))
          }
        }
      startGate.countDown()
      val paths = futures.map { it.get(30, TimeUnit.SECONDS) }
      val first = paths.first()
      assertTrue(paths.all { it == first }, "All concurrent launches should resolve the same path")
      assertTrue(Files.isRegularFile(first))
      val expectedBytes = Files.readAllBytes(first)

      val isPosix = FileSystems.getDefault().supportedFileAttributeViews().contains("posix")
      if (isPosix) {
        assertEquals(
          "rwx------",
          PosixFilePermissions.toString(Files.getPosixFilePermissions(baseDir)),
        )
        assertEquals(
          "rwx------",
          PosixFilePermissions.toString(Files.getPosixFilePermissions(first.parent)),
        )
        assertEquals(
          "rw-------",
          PosixFilePermissions.toString(Files.getPosixFilePermissions(first)),
        )
      }

      // Tampering with the cached bytes is detected and replaced.
      Files.write(first, byteArrayOf(0, 1, 2, 3))
      val repaired = Path.of(extractLocationPuckLibrary(baseDir = baseDir))
      assertEquals(first, repaired)
      assertContentEquals(expectedBytes, Files.readAllBytes(repaired))

      // Loosening permissions on the cached library file on POSIX is detected and replaced.
      if (isPosix) {
        Files.setPosixFilePermissions(first, PosixFilePermissions.fromString("rw-rw-rw-"))
        val resecured = Path.of(extractLocationPuckLibrary(baseDir = baseDir))
        assertEquals(first, resecured)
        assertEquals(
          "rw-------",
          PosixFilePermissions.toString(Files.getPosixFilePermissions(resecured)),
        )
      }
    } finally {
      executor.shutdownNow()
      root.toFile().deleteRecursively()
    }
  }

  @Test
  fun rejects_symlink_or_world_writable_cache_directory() {
    val root = Files.createTempDirectory("mlc-puck-jvm-test-")
    try {
      val isPosix = FileSystems.getDefault().supportedFileAttributeViews().contains("posix")
      if (isPosix) {
        val target = Files.createDirectory(root.resolve("target"))
        val symlink = Files.createSymbolicLink(root.resolve("symlink-cache"), target)
        assertFailsWith<IllegalStateException> {
          extractLocationPuckLibrary(baseDir = symlink)
        }

        val sharedDir = Files.createDirectory(root.resolve("shared-cache"))
        Files.setPosixFilePermissions(sharedDir, PosixFilePermissions.fromString("rwxrwxrwx"))
        assertFailsWith<IllegalStateException> {
          extractLocationPuckLibrary(baseDir = sharedDir)
        }
      }
    } finally {
      root.toFile().deleteRecursively()
    }
  }
}
