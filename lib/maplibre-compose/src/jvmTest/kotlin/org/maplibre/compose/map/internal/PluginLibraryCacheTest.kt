package org.maplibre.compose.map.internal

import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PluginLibraryCacheTest {
  private val libraryBytes = ByteArray(4096) { it.toByte() }
  private val resourcePath =
    "plugins/native/${hostPlatformDirectory()}/${System.mapLibraryName("example")}"

  private fun resolve(classLoader: ClassLoader, baseDir: Path): Path =
    Path.of(
      resolvePluginLibrary(
        libraryName = "example",
        resourceDirectory = "plugins/native",
        classLoader = classLoader,
        baseDir = baseDir,
      ),
    )

  @Test
  fun concurrentJarLaunchesExtractOnceAndReuseCachedLibrary() {
    val root = Files.createTempDirectory("mlc-plugin-cache-test-")
    val baseDir = root.resolve("plugins")
    val workers = 8
    val executor = Executors.newFixedThreadPool(workers)
    val startGate = CountDownLatch(1)
    try {
      val jarPath = root.resolve("plugin.jar")
      ZipOutputStream(Files.newOutputStream(jarPath)).use { zip ->
        zip.putNextEntry(ZipEntry(resourcePath))
        zip.write(libraryBytes)
        zip.closeEntry()
      }

      URLClassLoader(arrayOf(jarPath.toUri().toURL()), null).use { loader ->
        val futures =
          List(workers) {
            executor.submit<Path> {
              startGate.await()
              resolve(loader, baseDir)
            }
          }
        startGate.countDown()
        val paths = futures.map { it.get(30, TimeUnit.SECONDS) }
        val first = paths.first()
        assertTrue(
          paths.all { it == first },
          "All concurrent launches should resolve the same path",
        )
        assertContentEquals(libraryBytes, Files.readAllBytes(first))

        val sentinelTime = FileTime.from(Instant.now().minus(1, ChronoUnit.HOURS))
        Files.setLastModifiedTime(first, sentinelTime)
        val warm = resolve(loader, baseDir)
        assertEquals(first, warm)
        assertEquals(
          sentinelTime,
          Files.getLastModifiedTime(warm),
          "Warm extraction should reuse the cached file without rewriting it",
        )

        // A truncated file is replaced on the next extraction.
        Files.write(first, byteArrayOf(0, 1, 2, 3))
        val repaired = resolve(loader, baseDir)
        assertEquals(first, repaired)
        assertContentEquals(libraryBytes, Files.readAllBytes(repaired))
      }
    } finally {
      executor.shutdownNow()
      root.toFile().deleteRecursively()
    }
  }

  @Test
  fun unpackedLibraryLoadsInPlace() {
    val root = Files.createTempDirectory("mlc-plugin-cache-test-")
    try {
      val resources = root.resolve("resources")
      val library = resources.resolve(resourcePath)
      Files.createDirectories(library.parent)
      Files.write(library, libraryBytes)
      URLClassLoader(arrayOf(resources.toUri().toURL()), null).use { loader ->
        val baseDir = root.resolve("plugins")
        assertEquals(library.toRealPath(), resolve(loader, baseDir).toRealPath())
        assertTrue(Files.notExists(baseDir), "An unpacked library should not be copied")
      }
    } finally {
      root.toFile().deleteRecursively()
    }
  }

  @Test
  fun missingLibraryNamesTheResourceAndPlatform() {
    val root = Files.createTempDirectory("mlc-plugin-cache-test-")
    try {
      URLClassLoader(arrayOf(root.toUri().toURL()), null).use { loader ->
        val error = assertFailsWith<IllegalStateException> { resolve(loader, root) }
        assertTrue(resourcePath in error.message.orEmpty(), error.message)
      }
    } finally {
      root.toFile().deleteRecursively()
    }
  }
}
