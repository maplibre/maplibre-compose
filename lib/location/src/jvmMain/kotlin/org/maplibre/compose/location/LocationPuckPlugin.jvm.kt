package org.maplibre.compose.location

import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.AclEntry
import java.nio.file.attribute.AclEntryPermission
import java.nio.file.attribute.AclEntryType
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileAttribute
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

private val OwnerOnlyPosixPermissions: Set<PosixFilePermission> =
  PosixFilePermissions.fromString("rwx------")

private val OwnerOnlyFilePosixPermissions: Set<PosixFilePermission> =
  PosixFilePermissions.fromString("rw-------")

private val TrustedWindowsSids: Set<String> = setOf("sy", "s-1-5-18", "ba", "s-1-5-32-544")

/**
 * Extracts the bundled `mln_location_puck` native library into a verified private content-addressed
 * cache directory (`<baseDir>/<platform>/<sha256>/<library>`). Reusing the verified
 * content-addressed path avoids leaving unbounded copies behind on Windows (where mapped DLLs stay
 * locked through shutdown) and eliminates cross-process directory sweep races.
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

  val rootDir = resolvePrivateBaseDirectory(baseDir)
  val isPosix = isPosixFilesystem()
  val windowsOwnerSid = if (isPosix) null else currentWindowsOwnerSid()
  val platformCacheDir = ensurePrivateChildDirectory(rootDir, platformDir, isPosix, windowsOwnerSid)
  val versionDir =
    ensurePrivateChildDirectory(platformCacheDir, digestHex, isPosix, windowsOwnerSid)

  val destination = versionDir.resolve(fileName)
  if (isVerifiedCachedFile(destination, bytes.size.toLong(), expectedDigest)) {
    return destination.toAbsolutePath().toString()
  }

  val temporary =
    if (isPosix) {
      Files.createTempFile(
        versionDir,
        ".$fileName.",
        ".tmp",
        PosixFilePermissions.asFileAttribute(OwnerOnlyFilePosixPermissions),
      )
    } else {
      Files.createTempFile(versionDir, ".$fileName.", ".tmp")
    }
  try {
    Files.write(temporary, bytes)
    moveIntoCache(temporary, destination, bytes.size.toLong(), expectedDigest)
  } finally {
    try {
      Files.deleteIfExists(temporary)
    } catch (_: Throwable) {}
  }

  check(isVerifiedCachedFile(destination, bytes.size.toLong(), expectedDigest)) {
    "Extracted location puck library failed verification at '${destination.toAbsolutePath()}'."
  }
  return destination.toAbsolutePath().toString()
}

private fun moveIntoCache(
  temporary: Path,
  destination: Path,
  expectedSize: Long,
  expectedDigest: ByteArray,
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
    // which prevents replacing it. Reuse it only if it is a verified real file with matching hash.
    if (isVerifiedCachedFile(destination, expectedSize, expectedDigest)) {
      return
    }
    throw error
  }
}

private fun isVerifiedCachedFile(
  path: Path,
  expectedSize: Long,
  expectedDigest: ByteArray,
): Boolean {
  val attrs =
    try {
      Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
    } catch (_: Throwable) {
      return false
    }
  if (attrs.isSymbolicLink || attrs.isOther || !attrs.isRegularFile) return false
  if (attrs.size() != expectedSize) return false
  return try {
    MessageDigest.isEqual(sha256File(path), expectedDigest)
  } catch (_: Throwable) {
    false
  }
}

private fun isPosixFilesystem(): Boolean =
  FileSystems.getDefault().supportedFileAttributeViews().contains("posix")

private fun resolvePrivateBaseDirectory(explicitBaseDir: Path?): Path {
  val views = FileSystems.getDefault().supportedFileAttributeViews()
  val isPosix = views.contains("posix")
  val isAcl = views.contains("acl")
  check(isPosix || isAcl) {
    "Cannot create a private extraction directory for LocationPuckPlugin: " +
      "filesystem supports neither POSIX nor ACL permissions ($views)."
  }
  val windowsOwnerSid = if (isPosix) null else currentWindowsOwnerSid()

  val candidates =
    if (explicitBaseDir != null) {
      listOf(explicitBaseDir)
    } else {
      defaultBaseDirectoryCandidates(isPosix = isPosix)
    }

  var lastFailure: Throwable? = null
  for (candidate in candidates) {
    try {
      return ensurePrivateDirectory(candidate, isPosix = isPosix, windowsOwnerSid = windowsOwnerSid)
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
    // $HOME is read-only (e.g. sandboxed CI). Never fall back to a shared temp dir on Windows.
    if (isPosix) {
      val tmpDir = System.getProperty("java.io.tmpdir")?.takeIf { it.isNotBlank() }
      val userName =
        System.getProperty("user.name")?.replace(Regex("[^A-Za-z0-9._-]"), "_")?.ifBlank { null }
          ?: "user"
      if (tmpDir != null) {
        add(Path.of(tmpDir, "maplibre-compose-location-puck-$userName"))
      }
    }
  }
}

private fun ensurePrivateChildDirectory(
  parent: Path,
  childName: String,
  isPosix: Boolean,
  windowsOwnerSid: String?,
): Path = ensurePrivateDirectory(parent.resolve(childName), isPosix, windowsOwnerSid)

private fun ensurePrivateDirectory(
  dir: Path,
  isPosix: Boolean,
  windowsOwnerSid: String?,
): Path {
  var created = false
  if (!Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
    val parent = dir.parent
    if (parent != null && !Files.exists(parent, LinkOption.NOFOLLOW_LINKS)) {
      Files.createDirectories(parent)
    }
    try {
      if (isPosix) {
        Files.createDirectory(dir, PosixFilePermissions.asFileAttribute(OwnerOnlyPosixPermissions))
      } else {
        val owner = currentProcessOwner(parent ?: dir)
        Files.createDirectory(dir, ownerOnlyAclAttribute(owner))
      }
      created = true
    } catch (_: FileAlreadyExistsException) {
      // Another process created the directory concurrently; fall through to full verification.
    }
  }

  try {
    if (!isPosix && created) {
      hardenWindowsDirectory(dir, requireNotNull(windowsOwnerSid))
    }
    val owner = currentProcessOwner(dir)
    verifyPrivateDirectory(dir, owner, isPosix = isPosix, windowsOwnerSid = windowsOwnerSid)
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

private fun verifyPrivateDirectory(
  dir: Path,
  expectedOwner: UserPrincipal,
  isPosix: Boolean,
  windowsOwnerSid: String?,
) {
  val attrs = Files.readAttributes(dir, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
  // Reject symlinks AND non-symlink reparse points (such as Windows NTFS directory junctions).
  check(!attrs.isSymbolicLink && !attrs.isOther && attrs.isDirectory) {
    "Extraction directory is not a regular directory: $dir"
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
    val ownerSid = requireNotNull(windowsOwnerSid)
    val sddl = readWindowsDaclSddl(dir)
    check(isProtectedTrustedSddl(sddl, ownerSid)) {
      "Extraction directory '$dir' does not have a protected owner-only DACL (SDDL: '$sddl')."
    }
  }
}

private fun currentProcessOwner(anchorDir: Path): UserPrincipal {
  val probeDir =
    try {
      val attrs =
        Files.readAttributes(anchorDir, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
      if (!attrs.isSymbolicLink && !attrs.isOther && attrs.isDirectory) anchorDir
      else Path.of(System.getProperty("java.io.tmpdir"))
    } catch (_: Throwable) {
      Path.of(System.getProperty("java.io.tmpdir"))
    }
  val probe = Files.createTempFile(probeDir, ".maplibre-location-puck-owner-", ".tmp")
  return try {
    Files.getOwner(probe, LinkOption.NOFOLLOW_LINKS)
  } finally {
    try {
      Files.deleteIfExists(probe)
    } catch (_: Throwable) {}
  }
}

private fun windowsSystemExecutable(name: String): String {
  val systemRoot = System.getenv("SystemRoot")?.takeIf { it.isNotBlank() } ?: "C:\\Windows"
  return Path.of(systemRoot, "System32", name).toString()
}

private fun currentWindowsOwnerSid(): String {
  val process =
    ProcessBuilder(windowsSystemExecutable("whoami.exe"), "/user", "/fo", "csv", "/nh")
      .redirectErrorStream(true)
      .start()
  val output = process.inputStream.bufferedReader().use { it.readText() }.trim()
  val exit = process.waitFor()
  check(exit == 0) { "Failed to resolve Windows user SID via whoami.exe (exit $exit): $output" }
  return parseWhoamiCsvSid(output)
    ?: error("Could not parse Windows user SID from whoami.exe output: '$output'")
}

internal fun parseWhoamiCsvSid(output: String): String? {
  val line = output.lineSequence().map(String::trim).firstOrNull { it.isNotEmpty() } ?: return null
  val parts = line.split(",").map { it.trim().removeSurrounding("\"") }
  val sid = parts.lastOrNull() ?: return null
  return sid.takeIf { it.startsWith("S-1-", ignoreCase = true) }
}

private fun hardenWindowsDirectory(dir: Path, ownerSid: String) {
  // Replace inherited ACLs with a protected DACL granting full control only to the current user,
  // SYSTEM (S-1-5-18), and Administrators (S-1-5-32-544) via locale-independent SIDs.
  val process =
    ProcessBuilder(
        windowsSystemExecutable("icacls.exe"),
        dir.toAbsolutePath().toString(),
        "/inheritance:r",
        "/grant:r",
        "*$ownerSid:(OI)(CI)F",
        "/grant:r",
        "*S-1-5-18:(OI)(CI)F",
        "/grant:r",
        "*S-1-5-32-544:(OI)(CI)F",
      )
      .redirectErrorStream(true)
      .start()
  val output = process.inputStream.bufferedReader().use { it.readText() }.trim()
  val exit = process.waitFor()
  check(exit == 0) {
    "Failed to set protected DACL on '${dir.toAbsolutePath()}' via icacls.exe (exit $exit): $output"
  }
}

private fun readWindowsDaclSddl(dir: Path): String {
  val sddlTempDir = Files.createTempDirectory("mlc-sddl-")
  val sddlFile = sddlTempDir.resolve("acl.txt")
  try {
    val process =
      ProcessBuilder(
          windowsSystemExecutable("icacls.exe"),
          dir.toAbsolutePath().toString(),
          "/save",
          sddlFile.toAbsolutePath().toString(),
        )
        .redirectErrorStream(true)
        .start()
    val output = process.inputStream.bufferedReader().use { it.readText() }.trim()
    val exit = process.waitFor()
    check(exit == 0) {
      "Failed to read DACL SDDL for '${dir.toAbsolutePath()}' via icacls.exe (exit $exit): $output"
    }
    val text = Files.readString(sddlFile, Charsets.UTF_16LE).removePrefix("\uFEFF")
    val lines = text.lineSequence().map(String::trim).filter { it.isNotEmpty() }.toList()
    check(lines.size >= 2) {
      "Unexpected icacls /save output for '${dir.toAbsolutePath()}': $lines"
    }
    return lines[1]
  } finally {
    try {
      Files.deleteIfExists(sddlFile)
    } catch (_: Throwable) {}
    try {
      Files.deleteIfExists(sddlTempDir)
    } catch (_: Throwable) {}
  }
}

/**
 * Verifies a Windows SDDL string declares a protected DACL (`D:P...`) whose allow entries are all
 * unconditional, non-inherited plain allow ACEs (`A`) restricted to [ownerSid], `SY` (`S-1-5-18`),
 * or `BA` (`S-1-5-32-544`). Unrecognized or conditional ACE types (such as `XA`, `OA`, `ZA`) are
 * rejected.
 */
internal fun isProtectedTrustedSddl(sddl: String, ownerSid: String): Boolean {
  val daclSection = extractSddlDaclSection(sddl) ?: return false
  val firstParen = daclSection.indexOf('(')
  if (firstParen < 0) return false
  val daclFlags = daclSection.substring(0, firstParen)
  if (!daclFlags.contains('P')) return false

  val aces = parseSddlAces(daclSection.substring(firstParen)) ?: return false
  if (aces.isEmpty()) return false

  val normalizedOwnerSid = ownerSid.lowercase()
  var ownerAllowed = false
  for (ace in aces) {
    val fields = ace.split(';')
    // Standard unconditional ACEs have exactly 6 fields: type;flags;rights;objGuid;inhObjGuid;sid.
    // Conditional ACEs (XA/XD) carry an extra 7th expression field and are rejected here.
    if (fields.size != 6) return false
    val aceType = fields[0].uppercase()
    val aceFlags = fields[1].uppercase()
    val sid = fields[5].lowercase()
    when (aceType) {
      "D" -> continue
      "A" -> {
        if ("ID" in splitAceFlags(aceFlags)) return false
        if (sid == normalizedOwnerSid) {
          ownerAllowed = true
        } else if (sid !in TrustedWindowsSids) {
          return false
        }
      }
      else -> return false
    }
  }
  return ownerAllowed
}

private fun extractSddlDaclSection(sddl: String): String? {
  var depth = 0
  var daclStart = -1
  var i = 0
  while (i < sddl.length) {
    when (val ch = sddl[i]) {
      '(' -> depth++
      ')' -> {
        depth--
        if (depth < 0) return null
      }
      else ->
        if (depth == 0 && i + 1 < sddl.length && sddl[i + 1] == ':') {
          if (ch == 'D') {
            if (daclStart >= 0) return null
            daclStart = i + 2
          } else if (daclStart >= 0 && (ch == 'S' || ch == 'O' || ch == 'G')) {
            return sddl.substring(daclStart, i)
          }
        }
    }
    i++
  }
  if (depth != 0 || daclStart < 0) return null
  return sddl.substring(daclStart)
}

private fun parseSddlAces(acesText: String): List<String>? {
  val result = mutableListOf<String>()
  var i = 0
  while (i < acesText.length) {
    if (acesText[i] != '(') return null
    val start = i + 1
    var depth = 1
    i++
    while (i < acesText.length && depth > 0) {
      when (acesText[i]) {
        '(' -> depth++
        ')' -> depth--
      }
      i++
    }
    if (depth != 0) return null
    result += acesText.substring(start, i - 1)
  }
  return result
}

private fun splitAceFlags(flags: String): Set<String> {
  if (flags.length % 2 != 0) return setOf(flags)
  return buildSet {
    var i = 0
    while (i + 1 < flags.length) {
      add(flags.substring(i, i + 2))
      i += 2
    }
  }
}

private fun ownerOnlyAclAttribute(owner: UserPrincipal): FileAttribute<List<AclEntry>> {
  val entries =
    listOf(
      AclEntry.newBuilder()
        .setType(AclEntryType.ALLOW)
        .setPrincipal(owner)
        .setPermissions(AclEntryPermission.entries.toSet())
        .build(),
    )
  return object : FileAttribute<List<AclEntry>> {
    override fun name(): String = "acl:acl"

    override fun value(): List<AclEntry> = entries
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
