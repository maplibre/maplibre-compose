package org.maplibre.compose.location

import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.AclEntry
import java.nio.file.attribute.AclEntryPermission
import java.nio.file.attribute.AclEntryType
import java.nio.file.attribute.AclFileAttributeView
import java.nio.file.attribute.FileAttribute
import java.nio.file.attribute.PosixFilePermission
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

private const val RunDirPrefix = "run-"

private val OwnerOnlyPosixPermissions: Set<PosixFilePermission> =
  PosixFilePermissions.fromString("rwx------")

private val TrustedWindowsPrincipals: Set<String> =
  setOf("nt authority\\system", "builtin\\administrators")

internal fun extractLocationPuckLibrary(
  baseDir: Path? = null,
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

  val parentDir = resolvePrivateBaseDirectory(baseDir)
  cleanStaleExtractions(parentDir)
  val runDir = createVerifiedPrivateRunDirectory(parentDir)
  val targetFile = runDir.resolve(fileName)
  try {
    Files.write(targetFile, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
  } catch (error: Throwable) {
    try {
      Files.deleteIfExists(targetFile)
    } catch (_: Throwable) {}
    try {
      Files.deleteIfExists(runDir)
    } catch (_: Throwable) {}
    throw error
  }
  // JVM deleteOnExit runs in reverse registration order, so register the directory first so the
  // extracted library file is deleted before the directory itself. On Windows, a mapped DLL stays
  // locked through shutdown and is swept on a later launch by cleanStaleExtractions.
  registerDeleteOnExit(runDir)
  registerDeleteOnExit(targetFile)
  return targetFile.toAbsolutePath().toString()
}

private fun resolvePrivateBaseDirectory(explicitBaseDir: Path?): Path {
  val views = FileSystems.getDefault().supportedFileAttributeViews()
  val isPosix = views.contains("posix")
  val isAcl = views.contains("acl")
  check(isPosix || isAcl) {
    "Cannot create a private extraction directory for LocationPuckPlugin: " +
      "filesystem supports neither POSIX nor ACL permissions ($views)."
  }

  val candidates =
    if (explicitBaseDir != null) {
      listOf(explicitBaseDir)
    } else {
      defaultBaseDirectoryCandidates(isPosix = isPosix)
    }

  var lastFailure: Throwable? = null
  for (candidate in candidates) {
    try {
      return ensurePrivateBaseDirectory(candidate, isPosix = isPosix)
    } catch (error: Throwable) {
      lastFailure = error
      if (explicitBaseDir != null) throw error
    }
  }
  throw IllegalStateException(
    "Could not prepare a private extraction directory for LocationPuckPlugin.",
    lastFailure,
  )
}

private fun defaultBaseDirectoryCandidates(isPosix: Boolean): List<Path> {
  val osName = System.getProperty("os.name").lowercase()
  val userHome = System.getProperty("user.home")?.takeIf { it.isNotBlank() }
  return buildList {
    when {
      osName.startsWith("windows") -> {
        System.getenv("LOCALAPPDATA")
          ?.takeIf { it.isNotBlank() }
          ?.let {
            add(Path.of(it, "MapLibreCompose", "location-puck"))
          }
        if (userHome != null) {
          add(Path.of(userHome, "AppData", "Local", "MapLibreCompose", "location-puck"))
        }
      }
      osName.startsWith("mac") -> {
        if (userHome != null) {
          add(Path.of(userHome, "Library", "Caches", "MapLibreCompose", "location-puck"))
        }
      }
      else -> {
        System.getenv("XDG_CACHE_HOME")
          ?.takeIf { it.isNotBlank() }
          ?.let {
            add(Path.of(it, "maplibre-compose", "location-puck"))
          }
        if (userHome != null) {
          add(Path.of(userHome, ".cache", "maplibre-compose", "location-puck"))
        }
      }
    }
    // On POSIX, creating an rwx------ directory under java.io.tmpdir is safe as a fallback when
    // $HOME is read-only (e.g. sandboxed CI). Never fall back to a shared temp dir on Windows,
    // where inherited ACLs from java.io.tmpdir could grant other users access.
    if (isPosix) {
      val tmpDir = System.getProperty("java.io.tmpdir")?.takeIf { it.isNotBlank() }
      val userName = System.getProperty("user.name")?.takeIf { it.isNotBlank() } ?: "user"
      if (tmpDir != null) {
        add(Path.of(tmpDir, "maplibre-compose-location-puck-$userName"))
      }
    }
  }
}

private fun ensurePrivateBaseDirectory(dir: Path, isPosix: Boolean): Path {
  val created = !Files.exists(dir, LinkOption.NOFOLLOW_LINKS)
  if (created) {
    val parent = dir.parent
    if (parent != null && !Files.exists(parent, LinkOption.NOFOLLOW_LINKS)) {
      Files.createDirectories(parent)
    }
    if (isPosix) {
      Files.createDirectories(dir, PosixFilePermissions.asFileAttribute(OwnerOnlyPosixPermissions))
    } else {
      val owner = currentProcessOwner(parent ?: dir)
      Files.createDirectories(dir, ownerOnlyAclAttribute(owner))
    }
  }
  val owner = currentProcessOwner(dir)
  try {
    verifyPrivateDirectory(dir, owner, isPosix = isPosix)
  } catch (error: Throwable) {
    if (created) {
      try {
        Files.deleteIfExists(dir)
      } catch (_: Throwable) {}
    }
    throw error
  }
  return dir
}

private fun createVerifiedPrivateRunDirectory(parentDir: Path): Path {
  val isPosix = FileSystems.getDefault().supportedFileAttributeViews().contains("posix")
  val owner = currentProcessOwner(parentDir)
  val runDir =
    if (isPosix) {
      Files.createTempDirectory(
        parentDir,
        RunDirPrefix,
        PosixFilePermissions.asFileAttribute(OwnerOnlyPosixPermissions),
      )
    } else {
      Files.createTempDirectory(parentDir, RunDirPrefix, ownerOnlyAclAttribute(owner))
    }
  try {
    verifyPrivateDirectory(runDir, owner, isPosix = isPosix)
  } catch (error: Throwable) {
    try {
      Files.deleteIfExists(runDir)
    } catch (_: Throwable) {}
    throw error
  }
  return runDir
}

private fun verifyPrivateDirectory(dir: Path, expectedOwner: UserPrincipal, isPosix: Boolean) {
  check(!Files.isSymbolicLink(dir) && Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
    "Extraction directory is not a real directory: $dir"
  }
  val actualOwner = Files.getOwner(dir, LinkOption.NOFOLLOW_LINKS)
  check(actualOwner == expectedOwner) {
    "Extraction directory '$dir' is owned by '$actualOwner', expected '$expectedOwner'."
  }
  if (isPosix) {
    val perms = Files.getPosixFilePermissions(dir, LinkOption.NOFOLLOW_LINKS)
    check(perms == OwnerOnlyPosixPermissions) {
      "Extraction directory '$dir' has permissions '${PosixFilePermissions.toString(perms)}', " +
        "expected 'rwx------'."
    }
  } else {
    val aclView =
      Files.getFileAttributeView(dir, AclFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS)
        ?: error("Extraction directory '$dir' does not expose an ACL view.")
    check(hasOnlyTrustedAclEntries(aclView.acl, expectedOwner)) {
      "Extraction directory '$dir' grants ACL access to an untrusted principal: ${aclView.acl}"
    }
  }
}

internal fun cleanStaleExtractions(baseDir: Path) {
  val entries =
    try {
      Files.list(baseDir).use { stream -> stream.toList() }
    } catch (_: Throwable) {
      return
    }
  for (entry in entries) {
    val name = entry.fileName?.toString() ?: continue
    if (!name.startsWith(RunDirPrefix)) continue
    if (Files.isSymbolicLink(entry) || !Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) {
      continue
    }
    try {
      val children = Files.list(entry).use { stream -> stream.toList() }
      var allDeleted = true
      for (child in children) {
        if (Files.isSymbolicLink(child) || !Files.isRegularFile(child, LinkOption.NOFOLLOW_LINKS)) {
          allDeleted = false
          continue
        }
        try {
          Files.deleteIfExists(child)
        } catch (_: Throwable) {
          // On Windows, a DLL mapped by another live JVM process stays locked; skip it.
          allDeleted = false
        }
      }
      if (allDeleted) {
        Files.deleteIfExists(entry)
      }
    } catch (_: Throwable) {
      // Best-effort cleanup of stale directories from exited processes.
    }
  }
}

private fun currentProcessOwner(anchorDir: Path): UserPrincipal {
  // Probe a freshly created file in the target directory to obtain the exact UserPrincipal of the
  // current process token (works for local, domain, and cloud-joined Windows accounts).
  val probeDir =
    if (Files.isDirectory(anchorDir, LinkOption.NOFOLLOW_LINKS)) anchorDir
    else Path.of(System.getProperty("java.io.tmpdir"))
  val probe = Files.createTempFile(probeDir, "maplibre-location-puck-owner-", ".tmp")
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

internal fun hasOnlyTrustedAclEntries(acl: List<AclEntry>, owner: UserPrincipal): Boolean {
  var ownerAllowed = false
  for (entry in acl) {
    if (entry.type() != AclEntryType.ALLOW) continue
    val principal = entry.principal()
    if (principal == owner) {
      ownerAllowed = true
      continue
    }
    if (principal.name.lowercase() !in TrustedWindowsPrincipals) {
      return false
    }
  }
  return ownerAllowed
}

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
