package org.maplibre.compose.location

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
import kotlin.test.assertTrue

class LocationPuckPluginJvmTest {
  @Test
  fun concurrentJarLaunchesExtractOnceAndReuseCachedLibrary() {
    val root = Files.createTempDirectory("mlc-puck-jvm-test-")
    val baseDir = root.resolve("location-puck")
    val workers = 8
    val executor = Executors.newFixedThreadPool(workers)
    val startGate = CountDownLatch(1)
    try {
      val hostLibrary = Path.of(extractLocationPuckLibrary())
      assertTrue(Files.isRegularFile(hostLibrary))
      val expectedBytes = Files.readAllBytes(hostLibrary)
      val (platformDir, fileName) = resolveHostLibraryDescriptor()
      val resourcePath = "org/maplibre/compose/location/native/$platformDir/$fileName"

      val jarPath = root.resolve("location-puck.jar")
      ZipOutputStream(Files.newOutputStream(jarPath)).use { zip ->
        zip.putNextEntry(ZipEntry(resourcePath))
        zip.write(expectedBytes)
        zip.closeEntry()
      }

      URLClassLoader(arrayOf(jarPath.toUri().toURL()), null).use { loader ->
        val futures =
          List(workers) {
            executor.submit<Path> {
              startGate.await()
              Path.of(extractLocationPuckLibrary(baseDir = baseDir, classLoader = loader))
            }
          }
        startGate.countDown()
        val paths = futures.map { it.get(30, TimeUnit.SECONDS) }
        val first = paths.first()
        assertTrue(
          paths.all { it == first },
          "All concurrent launches should resolve the same path",
        )
        assertContentEquals(expectedBytes, Files.readAllBytes(first))

        val sentinelTime = FileTime.from(Instant.now().minus(1, ChronoUnit.HOURS))
        Files.setLastModifiedTime(first, sentinelTime)
        val warm = Path.of(extractLocationPuckLibrary(baseDir = baseDir, classLoader = loader))
        assertEquals(first, warm)
        assertEquals(
          sentinelTime,
          Files.getLastModifiedTime(warm),
          "Warm extraction should reuse the cached file without rewriting it",
        )

        // A truncated file is replaced on the next extraction.
        Files.write(first, byteArrayOf(0, 1, 2, 3))
        val repaired = Path.of(extractLocationPuckLibrary(baseDir = baseDir, classLoader = loader))
        assertEquals(first, repaired)
        assertContentEquals(expectedBytes, Files.readAllBytes(repaired))
      }
    } finally {
      executor.shutdownNow()
      root.toFile().deleteRecursively()
    }
  }
}
