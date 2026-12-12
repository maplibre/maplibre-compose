package org.maplibre.compose.location

import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import java.nio.file.attribute.UserPrincipal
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

private val OwnerOnlyDirPermissions: Set<PosixFilePermission> =
  PosixFilePermissions.fromString("rwx------")

private val OwnerOnlyFilePermissions: Set<PosixFilePermission> =
  PosixFilePermissions.fromString("rw-------")

private val NonOwnerPermissions: Set<PosixFilePermission> =
  setOf(
    PosixFilePermission.GROUP_READ,
    PosixFilePermission.GROUP_WRITE,
    PosixFilePermission.GROUP_EXECUTE,
    PosixFilePermission.OTHERS_READ,
    PosixFilePermission.OTHERS_WRITE,
    PosixFilePermission.OTHERS_EXECUTE,
  )

/**
 * Extracts the bundled `mln_location_puck` native library into a content-addressed cache directory
 * (`<baseDir>/<platform>/<sha256>/<library>`). Keying by SHA-256 lets repeated launches reuse one
 * copy, keeping disk usage bounded on Windows where mapped DLLs stay locked until process exit.
 */
internal fun extractLocationPuckLibrary(baseDir: Path? = null): String {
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

  val expectedDigest = sha256Bytes(bytes)
  val digestHex = expectedDigest.toHexString()

  val isPosix = FileSystems.getDefault().supportedFileAttributeViews().contains("posix")
  val currentUser = if (isPosix) lookupCurrentUser() else null
  val rootDir = resolveCacheRoot(baseDir, isPosix, currentUser)
  val platformCacheDir = ensureCacheDirectory(rootDir.resolve(platformDir), isPosix, currentUser)
  val versionDir = ensureCacheDirectory(platformCacheDir.resolve(digestHex), isPosix, currentUser)

  val destination = versionDir.resolve(fileName)
  if (isValidCachedFile(destination, bytes.size.toLong(), expectedDigest, isPosix, currentUser)) {
    return destination.toAbsolutePath().toString()
  }

  val temporary =
    if (isPosix) {
      Files.createTempFile(
        versionDir,
        ".$fileName.",
        ".tmp",
        PosixFilePermissions.asFileAttribute(OwnerOnlyFilePermissions),
      )
    } else {
      Files.createTempFile(versionDir, ".$fileName.", ".tmp")
    }
  try {
    Files.write(temporary, bytes)
    moveIntoCache(temporary, destination, bytes.size.toLong(), expectedDigest, isPosix, currentUser)
  } finally {
    try {
      Files.deleteIfExists(temporary)
    } catch (_: Throwable) {}
  }

  return destination.toAbsolutePath().toString()
}

private fun moveIntoCache(
  temporary: Path,
  destination: Path,
  expectedSize: Long,
  expectedDigest: ByteArray,
  isPosix: Boolean,
  currentUser: UserPrincipal?,
) {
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
  } catch (error: Throwable) {
    // Another process running the same plugin hash may already have the DLL mapped on Windows,
    // which prevents replacing it. Reuse the existing file only if its digest verifies.
    if (isValidCachedFile(destination, expectedSize, expectedDigest, isPosix, currentUser)) {
      return
    }
    throw error
  }
}

private fun isValidCachedFile(
  path: Path,
  expectedSize: Long,
  expectedDigest: ByteArray,
  isPosix: Boolean,
  currentUser: UserPrincipal?,
): Boolean {
  val attrs =
    try {
      Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
    } catch (_: Throwable) {
      return false
    }
  if (attrs.isSymbolicLink || attrs.isOther || !attrs.isRegularFile) return false
  if (attrs.size() != expectedSize) return false
  if (isPosix) {
    val ownerOk =
      currentUser == null ||
        try {
          Files.getOwner(path, LinkOption.NOFOLLOW_LINKS) == currentUser
        } catch (_: Throwable) {
          false
        }
    val permsOk =
      try {
        Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS).none {
          it in NonOwnerPermissions
        }
      } catch (_: Throwable) {
        false
      }
    if (!ownerOk || !permsOk) return false
  }
  return try {
    MessageDigest.isEqual(sha256File(path), expectedDigest)
  } catch (_: Throwable) {
    false
  }
}

private fun resolveCacheRoot(
  explicitBaseDir: Path?,
  isPosix: Boolean,
  currentUser: UserPrincipal?,
): Path {
  if (explicitBaseDir != null) {
    val normalized = explicitBaseDir.toAbsolutePath().normalize()
    normalized.parent?.let { Files.createDirectories(it) }
    return ensureCacheDirectory(normalized, isPosix, currentUser)
  }

  for (candidate in defaultCacheRootCandidates()) {
    try {
      candidate.parent?.let { Files.createDirectories(it) }
      return ensureCacheDirectory(candidate, isPosix, currentUser)
    } catch (_: Throwable) {
      // Try the next location (e.g. if $HOME is read-only).
    }
  }

  // Fallback to a fresh per-process temp directory.
  return if (isPosix) {
    Files.createTempDirectory(
      "maplibre-compose-location-puck-",
      PosixFilePermissions.asFileAttribute(OwnerOnlyDirPermissions),
    )
  } else {
    Files.createTempDirectory("maplibre-compose-location-puck-")
  }
}

private fun defaultCacheRootCandidates(): List<Path> {
  val osName = System.getProperty("os.name").lowercase()
  val userHome = System.getProperty("user.home")?.takeIf { it.isNotBlank() }
  return buildList {
    when {
      osName.startsWith("windows") -> {
        System.getenv("LOCALAPPDATA")
          ?.takeIf { it.isNotBlank() }
          ?.let { add(Path.of(it, "MapLibreCompose", "location-puck")) }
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
          ?.let { add(Path.of(it, "maplibre-compose", "location-puck")) }
        if (userHome != null) {
          add(Path.of(userHome, ".cache", "maplibre-compose", "location-puck"))
        }
      }
    }
  }
}

private fun ensureCacheDirectory(
  dir: Path,
  isPosix: Boolean,
  currentUser: UserPrincipal?,
): Path {
  if (!Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
    try {
      if (isPosix) {
        Files.createDirectory(dir, PosixFilePermissions.asFileAttribute(OwnerOnlyDirPermissions))
      } else {
        Files.createDirectory(dir)
      }
    } catch (_: FileAlreadyExistsException) {
      // Another process created it concurrently; validate below.
    }
  }
  val attrs = Files.readAttributes(dir, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
  check(!attrs.isSymbolicLink && !attrs.isOther && attrs.isDirectory) {
    "LocationPuckPlugin cache directory is not a regular directory: $dir"
  }
  if (isPosix) {
    if (currentUser != null) {
      val owner = Files.getOwner(dir, LinkOption.NOFOLLOW_LINKS)
      check(owner == currentUser) {
        "LocationPuckPlugin cache directory '$dir' is owned by '$owner', expected '$currentUser'."
      }
    }
    val perms = Files.getPosixFilePermissions(dir, LinkOption.NOFOLLOW_LINKS)
    check(perms == OwnerOnlyDirPermissions) {
      "LocationPuckPlugin cache directory '$dir' has permissions " +
        "'${PosixFilePermissions.toString(perms)}', expected 'rwx------'."
    }
  }
  return dir
}

private fun lookupCurrentUser(): UserPrincipal? {
  val userName = System.getProperty("user.name")?.takeIf { it.isNotBlank() } ?: return null
  return try {
    FileSystems.getDefault().userPrincipalLookupService.lookupPrincipalByName(userName)
  } catch (_: Throwable) {
    null
  }
}

private fun sha256Bytes(bytes: ByteArray): ByteArray =
  MessageDigest.getInstance("SHA-256").digest(bytes)

private fun sha256File(path: Path): ByteArray {
  val digest = MessageDigest.getInstance("SHA-256")
  Files.newInputStream(path).use { input ->
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    while (true) {
      val read = input.read(buffer)
      if (read < 0) break
      digest.update(buffer, 0, read)
    }
  }
  return digest.digest()
}

private fun ByteArray.toHexString(): String =
  joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }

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
