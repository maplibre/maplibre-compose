package org.maplibre.compose.location

import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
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

internal fun extractLocationPuckLibrary(): String {
  val (platformDir, fileName) = resolveHostLibraryDescriptor()
  val resourcePath = "org/maplibre/compose/location/native/$platformDir/$fileName"
  val bytes =
    LocationPuckPlugin::class.java.classLoader?.getResourceAsStream(resourcePath)?.use {
      it.readBytes()
    }
      ?: error(
        "Bundled location puck plugin library not found on classpath at '$resourcePath' " +
          "for platform '$platformDir'.",
      )

  val tempDir = createPrivateTempDirectory("maplibre-location-puck-")
  val targetFile = tempDir.resolve(fileName)
  try {
    Files.write(targetFile, bytes)
  } catch (error: Throwable) {
    try {
      Files.deleteIfExists(targetFile)
    } catch (_: Throwable) {}
    try {
      Files.deleteIfExists(tempDir)
    } catch (_: Throwable) {}
    throw error
  }
  targetFile.toFile().deleteOnExit()
  tempDir.toFile().deleteOnExit()
  return targetFile.toAbsolutePath().toString()
}

private fun createPrivateTempDirectory(prefix: String): Path {
  val supportsPosix = FileSystems.getDefault().supportedFileAttributeViews().contains("posix")
  return if (supportsPosix) {
    val ownerOnly =
      PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
    Files.createTempDirectory(prefix, ownerOnly)
  } else {
    Files.createTempDirectory(prefix)
  }
}

private fun resolveHostLibraryDescriptor(): Pair<String, String> {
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
