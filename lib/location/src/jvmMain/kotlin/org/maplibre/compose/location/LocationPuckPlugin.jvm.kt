package org.maplibre.compose.location

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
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

private fun extractLocationPuckLibrary(): String {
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

  val digest =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { byte ->
      ((byte.toInt() and 0xff) + 0x100).toString(16).substring(1)
    }
  val targetDir =
    Path.of(System.getProperty("java.io.tmpdir"), "maplibre-compose-location-puck", digest)
  val targetFile = targetDir.resolve(fileName)
  if (!Files.isRegularFile(targetFile)) {
    Files.createDirectories(targetDir)
    val tempFile = Files.createTempFile(targetDir, "mln_location_puck-", ".tmp")
    try {
      Files.write(tempFile, bytes)
      try {
        Files.move(
          tempFile,
          targetFile,
          StandardCopyOption.ATOMIC_MOVE,
          StandardCopyOption.REPLACE_EXISTING,
        )
      } catch (_: Exception) {
        Files.move(tempFile, targetFile, StandardCopyOption.REPLACE_EXISTING)
      }
    } finally {
      Files.deleteIfExists(tempFile)
    }
  }
  return targetFile.toAbsolutePath().toString()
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
