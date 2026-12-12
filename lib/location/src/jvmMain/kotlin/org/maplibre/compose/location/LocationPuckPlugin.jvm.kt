package org.maplibre.compose.location

import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.AclEntry
import java.nio.file.attribute.AclEntryPermission
import java.nio.file.attribute.AclEntryType
import java.nio.file.attribute.FileAttribute
import java.nio.file.attribute.PosixFilePermissions
import java.nio.file.attribute.UserPrincipal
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

internal fun extractLocationPuckLibrary(
  registerDeleteOnExit: (Path) -> Unit = { it.toFile().deleteOnExit() },
): String {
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
    check(Files.isDirectory(tempDir, LinkOption.NOFOLLOW_LINKS)) {
      "Extracted location puck directory is not a real directory: $tempDir"
    }
    Files.write(targetFile, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
  } catch (error: Throwable) {
    try {
      Files.deleteIfExists(targetFile)
    } catch (_: Throwable) {}
    try {
      Files.deleteIfExists(tempDir)
    } catch (_: Throwable) {}
    throw error
  }
  // JVM deleteOnExit runs in reverse registration order, so register the directory first so the
  // extracted library file is deleted before the directory itself.
  registerDeleteOnExit(tempDir)
  registerDeleteOnExit(targetFile)
  return targetFile.toAbsolutePath().toString()
}

private fun createPrivateTempDirectory(prefix: String): Path {
  val views = FileSystems.getDefault().supportedFileAttributeViews()
  return when {
    views.contains("posix") -> {
      val ownerOnly =
        PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
      Files.createTempDirectory(prefix, ownerOnly)
    }
    views.contains("acl") -> {
      val owner = currentProcessOwner()
      Files.createTempDirectory(prefix, ownerOnlyAclAttribute(owner))
    }
    else ->
      error(
        "Cannot create a private temporary directory for LocationPuckPlugin: " +
          "filesystem supports neither POSIX nor ACL permissions ($views).",
      )
  }
}

private fun currentProcessOwner(): UserPrincipal {
  // Probe a freshly created file to obtain the exact UserPrincipal of the current process token
  // (works reliably for local, domain, and cloud-joined Windows accounts).
  val probe = Files.createTempFile("maplibre-location-puck-owner-", ".tmp")
  return try {
    Files.getOwner(probe, LinkOption.NOFOLLOW_LINKS)
  } finally {
    try {
      Files.deleteIfExists(probe)
    } catch (_: Throwable) {}
  }
}

internal fun ownerOnlyAclEntries(owner: UserPrincipal): List<AclEntry> =
  listOf(
    AclEntry.newBuilder()
      .setType(AclEntryType.ALLOW)
      .setPrincipal(owner)
      .setPermissions(AclEntryPermission.entries.toSet())
      .build(),
  )

private fun ownerOnlyAclAttribute(owner: UserPrincipal): FileAttribute<List<AclEntry>> {
  val entries = ownerOnlyAclEntries(owner)
  return object : FileAttribute<List<AclEntry>> {
    override fun name(): String = "acl:acl"

    override fun value(): List<AclEntry> = entries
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
