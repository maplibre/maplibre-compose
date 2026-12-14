package org.maplibre.compose.location

import java.io.IOException
import java.io.InputStream
import java.net.JarURLConnection
import java.net.URL
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import org.maplibre.nativeffi.PluginLibraryPathModule
import org.maplibre.nativeffi.PluginModule
import org.maplibre.nativeffi.RegistryBuilderHandle

internal actual suspend fun installLocationPuckPlugin(builder: RegistryBuilderHandle) {
  builder.loadPlugin(
    PluginModule.LibraryPath(
      PluginLibraryPathModule(
        path = ExtractedLocationPuckLibraryPath,
        symbol = LocationPuckEntrySymbol,
      ),
    ),
  )
}

private val ExtractedLocationPuckLibraryPath: String by lazy { extractLocationPuckLibrary() }

/**
 * Resolves the bundled `mln_location_puck` native library to a file path on disk. Unpacked `file:`
 * resources load in place; JAR entries extract once into a per-user cache directory keyed by the
 * ZIP entry's byte size and CRC-32 so warm launches never inflate or hash the binary.
 */
internal fun extractLocationPuckLibrary(
  baseDir: Path? = null,
  classLoader: ClassLoader? = LocationPuckPlugin::class.java.classLoader,
): String {
  val (platformDir, fileName) = resolveHostLibraryDescriptor()
  val resourcePath = "org/maplibre/compose/location/native/$platformDir/$fileName"
  val resourceUrl =
    classLoader?.getResource(resourcePath)
      ?: error(
        "Bundled location puck plugin library not found on classpath at '$resourcePath' " +
          "for platform '$platformDir'.",
      )
  return resolveLibraryResource(resourceUrl, platformDir, fileName, baseDir).toString()
}

internal fun resolveLibraryResource(
  resourceUrl: URL,
  platformDir: String,
  fileName: String,
  baseDir: Path? = null,
): Path {
  if (resourceUrl.protocol == "file") {
    return Path.of(resourceUrl.toURI()).toAbsolutePath().normalize()
  }

  val connection = resourceUrl.openConnection().apply { useCaches = false }
  if (connection is JarURLConnection) {
    return connection.jarFile.use { jarFile ->
      val entry =
        connection.jarEntry
          ?: error("Bundled location puck plugin JAR entry missing for '$resourceUrl'.")
      val cacheKey = "%x-%08x".format(entry.size, entry.crc)
      val destination =
        resolveCacheRoot(baseDir).resolve(platformDir).resolve(cacheKey).resolve(fileName)
      if (isCachedFile(destination, entry.size)) {
        return destination.toAbsolutePath().normalize()
      }
      try {
        Files.createDirectories(destination.parent)
        jarFile.getInputStream(entry).use { input ->
          writeAtomically(input, destination, entry.size)
        }
        return destination.toAbsolutePath().normalize()
      } catch (error: IOException) {
        if (baseDir != null) throw error
        // Fall back to a temp directory when an existing user cache directory is read-only.
        val fallbackDir = Files.createTempDirectory("maplibre-compose-location-puck-")
        fallbackDir.toFile().deleteOnExit()
        val fallback = fallbackDir.resolve(fileName)
        jarFile.getInputStream(entry).use { input ->
          Files.copy(input, fallback, StandardCopyOption.REPLACE_EXISTING)
        }
        fallback.toFile().deleteOnExit()
        return fallback.toAbsolutePath().normalize()
      }
    }
  }

  // Fallback for custom classloaders whose resource URLs are not backed by a JarFile.
  val directory = Files.createTempDirectory("maplibre-compose-location-puck-")
  directory.toFile().deleteOnExit()
  val destination = directory.resolve(fileName)
  connection.getInputStream().use { input ->
    Files.copy(input, destination, StandardCopyOption.REPLACE_EXISTING)
  }
  destination.toFile().deleteOnExit()
  return destination.toAbsolutePath().normalize()
}

private fun writeAtomically(input: InputStream, destination: Path, expectedSize: Long) {
  val temporary = Files.createTempFile(destination.parent, ".${destination.fileName}.", ".tmp")
  try {
    Files.copy(input, temporary, StandardCopyOption.REPLACE_EXISTING)
    try {
      try {
        Files.move(
          temporary,
          destination,
          StandardCopyOption.ATOMIC_MOVE,
          StandardCopyOption.REPLACE_EXISTING,
        )
      } catch (_: AtomicMoveNotSupportedException) {
        Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING)
      }
    } catch (error: IOException) {
      // Another process running the same plugin build may already have the DLL mapped on Windows,
      // which prevents replacing it. Reuse it if the complete file is already in place.
      if (!isCachedFile(destination, expectedSize)) {
        throw error
      }
    }
  } finally {
    try {
      Files.deleteIfExists(temporary)
    } catch (_: IOException) {}
  }
}

private fun isCachedFile(path: Path, expectedSize: Long): Boolean =
  try {
    Files.isRegularFile(path) && Files.size(path) == expectedSize
  } catch (_: IOException) {
    false
  }

private fun resolveCacheRoot(explicitBaseDir: Path?): Path {
  if (explicitBaseDir != null) {
    val normalized = explicitBaseDir.toAbsolutePath().normalize()
    Files.createDirectories(normalized)
    return normalized
  }

  val osName = System.getProperty("os.name").lowercase()
  val userHome = System.getProperty("user.home")?.takeIf { it.isNotBlank() }
  val base =
    when {
      osName.startsWith("windows") ->
        System.getenv("LOCALAPPDATA")?.takeIf { it.isNotBlank() }?.let(Path::of)
          ?: userHome?.let { Path.of(it, "AppData", "Local") }
      osName.startsWith("mac") -> userHome?.let { Path.of(it, "Library", "Caches") }
      else ->
        System.getenv("XDG_CACHE_HOME")?.takeIf { it.isNotBlank() }?.let(Path::of)
          ?: userHome?.let { Path.of(it, ".cache") }
    }
  if (base != null) {
    val subDir =
      if (osName.startsWith("windows") || osName.startsWith("mac")) {
        base.resolve("MapLibreCompose").resolve("location-puck")
      } else {
        base.resolve("maplibre-compose").resolve("location-puck")
      }
    try {
      return Files.createDirectories(subDir)
    } catch (_: IOException) {
      // Fall back to a temp directory when the user cache directory isn't writable.
    }
  }
  return Files.createTempDirectory("maplibre-compose-location-puck-")
}

internal fun resolveHostLibraryDescriptor(): Pair<String, String> {
  val osName = System.getProperty("os.name").lowercase()
  val archName = System.getProperty("os.arch").lowercase()
  val (os, fileName) =
    when {
      osName.startsWith("mac") -> "macos" to "libmln_location_puck.dylib"
      osName.startsWith("windows") -> "windows" to "mln_location_puck.dll"
      osName.startsWith("linux") -> "linux" to "libmln_location_puck.so"
      else -> error("Unsupported operating system for LocationPuckPlugin: '$osName'")
    }
  val arch =
    when (archName) {
      "x86_64",
      "amd64" -> "x64"
      "aarch64",
      "arm64" -> "arm64"
      else -> error("Unsupported architecture for LocationPuckPlugin: '$archName'")
    }
  return "$os-$arch" to fileName
}
