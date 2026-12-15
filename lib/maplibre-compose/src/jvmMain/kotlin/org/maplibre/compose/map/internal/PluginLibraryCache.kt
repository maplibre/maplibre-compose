package org.maplibre.compose.map.internal

import java.io.IOException
import java.io.InputStream
import java.net.JarURLConnection
import java.net.URL
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * Resolves a plugin's shared library on the classpath to a file path on disk. The library is the
 * resource `<resourceDirectory>/<platform>/<file>`, where the platform is `<os>-<arch>` (such as
 * `macos-arm64`) and the file is [libraryName] as [System.mapLibraryName] spells it.
 *
 * Unpacked `file:` resources load in place; JAR entries extract once into a per-user cache
 * directory keyed by the ZIP entry's byte size and CRC-32 so warm launches never inflate or hash
 * the binary.
 */
internal fun resolvePluginLibrary(
  libraryName: String,
  resourceDirectory: String,
  classLoader: ClassLoader,
  baseDir: Path? = null,
): String {
  val platformDir = hostPlatformDirectory()
  val fileName = System.mapLibraryName(libraryName)
  val resourcePath = "${resourceDirectory.trim('/')}/$platformDir/$fileName"
  val resourceUrl =
    classLoader.getResource(resourcePath)
      ?: error(
        "Map plugin library '$libraryName' is not on the classpath at '$resourcePath'. " +
          "The plugin was not built for platform '$platformDir'.",
      )
  return resolveLibraryResource(resourceUrl, platformDir, fileName, baseDir).toString()
}

private fun resolveLibraryResource(
  resourceUrl: URL,
  platformDir: String,
  fileName: String,
  baseDir: Path?,
): Path {
  if (resourceUrl.protocol == "file") {
    return Path.of(resourceUrl.toURI()).toAbsolutePath().normalize()
  }

  val connection = resourceUrl.openConnection().apply { useCaches = false }
  if (connection is JarURLConnection) {
    return connection.jarFile.use { jarFile ->
      val entry =
        connection.jarEntry ?: error("Map plugin library JAR entry missing for '$resourceUrl'.")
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
        val fallbackDir = Files.createTempDirectory(TemporaryDirectoryPrefix)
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
  val directory = Files.createTempDirectory(TemporaryDirectoryPrefix)
  directory.toFile().deleteOnExit()
  val destination = directory.resolve(fileName)
  connection.getInputStream().use { input ->
    Files.copy(input, destination, StandardCopyOption.REPLACE_EXISTING)
  }
  destination.toFile().deleteOnExit()
  return destination.toAbsolutePath().normalize()
}

private const val TemporaryDirectoryPrefix = "maplibre-compose-plugins-"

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
        base.resolve("MapLibreCompose").resolve("plugins")
      } else {
        base.resolve("maplibre-compose").resolve("plugins")
      }
    try {
      return Files.createDirectories(subDir)
    } catch (_: IOException) {
      // Fall back to a temp directory when the user cache directory isn't writable.
    }
  }
  return Files.createTempDirectory(TemporaryDirectoryPrefix)
}

/** The directory that holds this platform's library, such as `macos-arm64`. */
internal fun hostPlatformDirectory(): String {
  val osName = System.getProperty("os.name").lowercase()
  val archName = System.getProperty("os.arch").lowercase()
  val os =
    when {
      osName.startsWith("mac") -> "macos"
      osName.startsWith("windows") -> "windows"
      osName.startsWith("linux") -> "linux"
      else -> error("Map plugins are not supported on operating system '$osName'")
    }
  val arch =
    when (archName) {
      "x86_64",
      "amd64" -> "x64"
      "aarch64",
      "arm64" -> "arm64"
      else -> error("Map plugins are not supported on architecture '$archName'")
    }
  return "$os-$arch"
}
