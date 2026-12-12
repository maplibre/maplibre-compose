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

private val OwnerOnlyDirPosixPermissions: Set<PosixFilePermission> =
  PosixFilePermissions.fromString("rwx------")

private val OwnerOnlyFilePosixPermissions: Set<PosixFilePermission> =
  PosixFilePermissions.fromString("rw-------")

private val NonOwnerPosixPermissions: Set<PosixFilePermission> =
  setOf(
    PosixFilePermission.GROUP_READ,
    PosixFilePermission.GROUP_WRITE,
    PosixFilePermission.GROUP_EXECUTE,
    PosixFilePermission.OTHERS_READ,
    PosixFilePermission.OTHERS_WRITE,
    PosixFilePermission.OTHERS_EXECUTE,
  )

private val NonOwnerWritePosixPermissions: Set<PosixFilePermission> =
  setOf(PosixFilePermission.GROUP_WRITE, PosixFilePermission.OTHERS_WRITE)

private val TrustedWindowsCanonicalSids: Set<String> = setOf("S-1-5-18", "S-1-5-32-544")

/**
 * Extracts the bundled `mln_location_puck` native library into a verified private content-addressed
 * cache directory (`<baseDir>/<platform>/<sha256>/<library>`). Reusing the verified
 * content-addressed path keeps disk usage bounded on Windows (where mapped DLLs stay locked through
 * shutdown) and avoids cross-process cleanup races.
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

  val isPosix = isPosixFilesystem()
  val windowsOwnerSid = if (isPosix) null else WindowsSecurity.currentProcessOwnerSid()
  val rootDir = resolvePrivateBaseDirectory(baseDir, isPosix, windowsOwnerSid)
  val expectedOwner = if (isPosix) currentProcessOwner(rootDir) else null
  val platformCacheDir =
    ensurePrivateDirectory(rootDir.resolve(platformDir), expectedOwner, isPosix, windowsOwnerSid)
  val versionDir =
    ensurePrivateDirectory(
      platformCacheDir.resolve(digestHex),
      expectedOwner,
      isPosix,
      windowsOwnerSid,
    )

  val destination = versionDir.resolve(fileName)
  if (
    isVerifiedCachedFile(
      path = destination,
      expectedSize = bytes.size.toLong(),
      expectedDigest = expectedDigest,
      expectedOwner = expectedOwner,
      isPosix = isPosix,
      windowsOwnerSid = windowsOwnerSid,
    )
  ) {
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
    moveIntoCache(
      temporary = temporary,
      destination = destination,
      expectedSize = bytes.size.toLong(),
      expectedDigest = expectedDigest,
      expectedOwner = expectedOwner,
      isPosix = isPosix,
      windowsOwnerSid = windowsOwnerSid,
    )
  } finally {
    try {
      Files.deleteIfExists(temporary)
    } catch (_: Throwable) {}
  }

  check(
    isVerifiedCachedFile(
      path = destination,
      expectedSize = bytes.size.toLong(),
      expectedDigest = expectedDigest,
      expectedOwner = expectedOwner,
      isPosix = isPosix,
      windowsOwnerSid = windowsOwnerSid,
    ),
  ) {
    "Extracted location puck library failed verification at '${destination.toAbsolutePath()}'."
  }
  return destination.toAbsolutePath().toString()
}

private fun moveIntoCache(
  temporary: Path,
  destination: Path,
  expectedSize: Long,
  expectedDigest: ByteArray,
  expectedOwner: UserPrincipal?,
  isPosix: Boolean,
  windowsOwnerSid: String?,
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
    // which prevents replacing it. Reuse it only if its file security and digest both verify.
    if (
      isVerifiedCachedFile(
        path = destination,
        expectedSize = expectedSize,
        expectedDigest = expectedDigest,
        expectedOwner = expectedOwner,
        isPosix = isPosix,
        windowsOwnerSid = windowsOwnerSid,
      )
    ) {
      return
    }
    throw error
  }
}

private fun isVerifiedCachedFile(
  path: Path,
  expectedSize: Long,
  expectedDigest: ByteArray,
  expectedOwner: UserPrincipal?,
  isPosix: Boolean,
  windowsOwnerSid: String?,
): Boolean {
  val attrs =
    try {
      Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
    } catch (_: Throwable) {
      return false
    }
  if (attrs.isSymbolicLink || attrs.isOther || !attrs.isRegularFile) return false
  if (attrs.size() != expectedSize) return false
  val securityOk =
    try {
      if (isPosix) {
        val actualOwner = Files.getOwner(path, LinkOption.NOFOLLOW_LINKS)
        val perms = Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS)
        actualOwner == expectedOwner && perms.none { it in NonOwnerPosixPermissions }
      } else {
        val ownerSid = requireNotNull(windowsOwnerSid)
        val sddl = WindowsSecurity.readOwnerAndDaclSddl(path)
        isTrustedSecuritySddl(sddl, ownerSid, requireProtected = false)
      }
    } catch (_: Throwable) {
      false
    }
  if (!securityOk) return false
  return try {
    MessageDigest.isEqual(sha256File(path), expectedDigest)
  } catch (_: Throwable) {
    false
  }
}

private fun isPosixFilesystem(): Boolean =
  FileSystems.getDefault().supportedFileAttributeViews().contains("posix")

private data class BaseDirectoryCandidate(
  val anchor: Path,
  val relativeSegments: List<String>,
  val allowSharedStickyPosixAnchor: Boolean = false,
)

private fun resolvePrivateBaseDirectory(
  explicitBaseDir: Path?,
  isPosix: Boolean,
  windowsOwnerSid: String?,
): Path {
  val views = FileSystems.getDefault().supportedFileAttributeViews()
  check(isPosix || views.contains("acl")) {
    "Cannot create a private extraction directory for LocationPuckPlugin: " +
      "filesystem supports neither POSIX nor ACL permissions ($views)."
  }

  val candidates =
    if (explicitBaseDir != null) {
      val normalized = explicitBaseDir.toAbsolutePath().normalize()
      val parent =
        requireNotNull(normalized.parent) {
          "Explicit extraction base directory must have a parent: $normalized"
        }
      listOf(BaseDirectoryCandidate(parent, listOf(normalized.fileName.toString())))
    } else {
      defaultBaseDirectoryCandidates(isPosix = isPosix)
    }

  var lastFailure: Throwable? = null
  for (candidate in candidates) {
    try {
      return prepareAnchoredBaseDirectory(candidate, isPosix, windowsOwnerSid)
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

private fun defaultBaseDirectoryCandidates(isPosix: Boolean): List<BaseDirectoryCandidate> {
  val osName = System.getProperty("os.name").lowercase()
  val userHome = System.getProperty("user.home")?.takeIf { it.isNotBlank() }
  return buildList {
    when {
      osName.startsWith("windows") -> {
        System.getenv("LOCALAPPDATA")
          ?.takeIf { it.isNotBlank() }
          ?.let {
            add(BaseDirectoryCandidate(Path.of(it), listOf("MapLibreCompose", "location-puck")))
          }
        if (userHome != null) {
          add(
            BaseDirectoryCandidate(
              Path.of(userHome, "AppData", "Local"),
              listOf("MapLibreCompose", "location-puck"),
            ),
          )
        }
      }
      osName.startsWith("mac") -> {
        if (userHome != null) {
          add(
            BaseDirectoryCandidate(
              Path.of(userHome, "Library", "Caches"),
              listOf("MapLibreCompose", "location-puck"),
            ),
          )
        }
      }
      else -> {
        System.getenv("XDG_CACHE_HOME")
          ?.takeIf { it.isNotBlank() }
          ?.let {
            add(BaseDirectoryCandidate(Path.of(it), listOf("maplibre-compose", "location-puck")))
          }
        if (userHome != null) {
          add(
            BaseDirectoryCandidate(
              Path.of(userHome, ".cache"),
              listOf("maplibre-compose", "location-puck"),
            ),
          )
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
        add(
          BaseDirectoryCandidate(
            Path.of(tmpDir),
            listOf("maplibre-compose-location-puck-$userName"),
            allowSharedStickyPosixAnchor = true,
          ),
        )
      }
    }
  }
}

private fun prepareAnchoredBaseDirectory(
  candidate: BaseDirectoryCandidate,
  isPosix: Boolean,
  windowsOwnerSid: String?,
): Path {
  val anchor = candidate.anchor.toAbsolutePath().normalize()
  val expectedOwner = if (isPosix) currentProcessOwner(anchor) else null
  verifyTrustedAnchorDirectory(
    dir = anchor,
    expectedOwner = expectedOwner,
    isPosix = isPosix,
    windowsOwnerSid = windowsOwnerSid,
    allowSharedStickyPosixAnchor = candidate.allowSharedStickyPosixAnchor,
  )
  var current = anchor
  for (segment in candidate.relativeSegments) {
    current =
      ensurePrivateDirectory(current.resolve(segment), expectedOwner, isPosix, windowsOwnerSid)
  }
  return current
}

private fun verifyTrustedAnchorDirectory(
  dir: Path,
  expectedOwner: UserPrincipal?,
  isPosix: Boolean,
  windowsOwnerSid: String?,
  allowSharedStickyPosixAnchor: Boolean,
) {
  if (isPosix && allowSharedStickyPosixAnchor) {
    // Standard OS temp dirs (e.g. /var/folders/... on macOS or /tmp on Linux) may live behind an
    // OS symlink (/var -> /private/var) or have sticky-bit shared permissions (1777). Verify it
    // resolves to a real directory; the child directory created inside it is verified rwx------.
    check(Files.isDirectory(dir)) { "Temporary anchor directory does not exist: $dir" }
    return
  }

  val attrs = Files.readAttributes(dir, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
  check(!attrs.isSymbolicLink && !attrs.isOther && attrs.isDirectory) {
    "Anchor directory is not a regular directory: $dir"
  }
  if (isPosix) {
    val actualOwner = Files.getOwner(dir, LinkOption.NOFOLLOW_LINKS)
    val perms = Files.getPosixFilePermissions(dir, LinkOption.NOFOLLOW_LINKS)
    check(actualOwner == expectedOwner) {
      "Anchor directory '$dir' is owned by '$actualOwner', expected '$expectedOwner'."
    }
    check(perms.none { it in NonOwnerWritePosixPermissions }) {
      "Anchor directory '$dir' is writable by group or others " +
        "('${PosixFilePermissions.toString(perms)}')."
    }
  } else {
    val ownerSid = requireNotNull(windowsOwnerSid)
    // Verify the anchor directory AND every ancestor component up to the volume root are real
    // non-reparse directories and that the anchor itself grants access only to trusted principals
    // (preventing DELETE_CHILD or junction attacks on the parent path).
    var ancestor: Path? = dir
    while (ancestor != null && ancestor.parent != null) {
      val aAttrs =
        Files.readAttributes(ancestor, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
      check(!aAttrs.isSymbolicLink && !aAttrs.isOther && aAttrs.isDirectory) {
        "Ancestor directory '$ancestor' is not a regular directory."
      }
      ancestor = ancestor.parent
    }
    val sddl = WindowsSecurity.readOwnerAndDaclSddl(dir)
    check(isTrustedSecuritySddl(sddl, ownerSid, requireProtected = false)) {
      "Anchor directory '$dir' does not have a trusted owner and DACL (SDDL: '$sddl')."
    }
  }
}

private fun ensurePrivateDirectory(
  dir: Path,
  expectedOwner: UserPrincipal?,
  isPosix: Boolean,
  windowsOwnerSid: String?,
): Path {
  var created = false
  if (!Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
    if (isPosix) {
      try {
        Files.createDirectory(
          dir,
          PosixFilePermissions.asFileAttribute(OwnerOnlyDirPosixPermissions),
        )
        created = true
      } catch (_: FileAlreadyExistsException) {
        // Another process created the directory concurrently; verify it below.
      }
    } else {
      // CreateDirectoryW applies the protected DACL atomically at creation time, eliminating the
      // concurrent first-launch race where a second JVM could observe an unprotected directory.
      created = WindowsSecurity.createProtectedDirectory(dir, requireNotNull(windowsOwnerSid))
    }
  }

  try {
    verifyPrivateDirectory(dir, expectedOwner, isPosix = isPosix, windowsOwnerSid = windowsOwnerSid)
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
  expectedOwner: UserPrincipal?,
  isPosix: Boolean,
  windowsOwnerSid: String?,
) {
  val attrs = Files.readAttributes(dir, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
  // Reject symlinks AND non-symlink reparse points (such as Windows NTFS directory junctions).
  check(!attrs.isSymbolicLink && !attrs.isOther && attrs.isDirectory) {
    "Extraction directory is not a regular directory: $dir"
  }
  if (isPosix) {
    val actualOwner = Files.getOwner(dir, LinkOption.NOFOLLOW_LINKS)
    check(actualOwner == expectedOwner) {
      "Extraction directory '$dir' is owned by '$actualOwner', expected '$expectedOwner'."
    }
    val perms = Files.getPosixFilePermissions(dir, LinkOption.NOFOLLOW_LINKS)
    check(perms == OwnerOnlyDirPosixPermissions) {
      "Extraction directory '$dir' has permissions '${PosixFilePermissions.toString(perms)}', " +
        "expected 'rwx------'."
    }
  } else {
    val ownerSid = requireNotNull(windowsOwnerSid)
    val sddl = WindowsSecurity.readOwnerAndDaclSddl(dir)
    check(isTrustedSecuritySddl(sddl, ownerSid, requireProtected = true)) {
      "Extraction directory '$dir' does not have a protected trusted DACL (SDDL: '$sddl')."
    }
  }
}

private fun currentProcessOwner(anchorDir: Path): UserPrincipal {
  val probeDir =
    try {
      if (Files.isDirectory(anchorDir)) anchorDir else Path.of(System.getProperty("java.io.tmpdir"))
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

internal fun canonicalizeWindowsSid(trustee: String): String =
  when (val upper = trustee.trim().uppercase()) {
    "SY" -> "S-1-5-18"
    "BA" -> "S-1-5-32-544"
    else -> upper
  }

/**
 * Verifies a Windows SDDL string declares a trusted owner (`O:`, when present) and a DACL (`D:`)
 * whose allow entries are all unconditional plain allow ACEs (`A`) restricted to [ownerSid],
 * `SYSTEM` (`S-1-5-18` / `SY`), or `Administrators` (`S-1-5-32-544` / `BA`).
 *
 * When [requireProtected] is true, the DACL must also declare the `P` (`SE_DACL_PROTECTED`) flag
 * and contain no `ID` (inherited) ACE of any type (allow or deny). Unrecognized, conditional
 * (`XA`/`XD`), and object (`OA`/`OD`) ACE types are always rejected.
 */
internal fun isTrustedSecuritySddl(
  sddl: String,
  ownerSid: String,
  requireProtected: Boolean,
): Boolean {
  val canonicalOwner = canonicalizeWindowsSid(ownerSid)
  val sections = parseSddlSections(sddl) ?: return false

  val ownerSection = sections['O']
  if (ownerSection != null) {
    val canonicalActualOwner = canonicalizeWindowsSid(ownerSection)
    if (
      canonicalActualOwner != canonicalOwner && canonicalActualOwner !in TrustedWindowsCanonicalSids
    ) {
      return false
    }
  }

  val daclSection = sections['D'] ?: return false
  val firstParen = daclSection.indexOf('(')
  if (firstParen < 0) return false
  val daclFlags = daclSection.substring(0, firstParen)
  if (requireProtected && !daclFlags.contains('P')) return false

  val aces = parseSddlAces(daclSection.substring(firstParen)) ?: return false
  if (aces.isEmpty()) return false

  var ownerAllowed = false
  for (ace in aces) {
    val fields = ace.split(';')
    // Standard unconditional ACEs have exactly 6 fields: type;flags;rights;objGuid;inhObjGuid;sid.
    // Conditional ACEs (XA/XD) carry an extra 7th expression field and are rejected here.
    if (fields.size != 6) return false
    val aceType = fields[0].uppercase()
    val aceFlags = splitAceFlags(fields[1].uppercase())
    if (requireProtected && "ID" in aceFlags) return false
    val sid = canonicalizeWindowsSid(fields[5])
    when (aceType) {
      "D" -> continue
      "A" -> {
        if (sid == canonicalOwner) {
          ownerAllowed = true
        } else if (sid !in TrustedWindowsCanonicalSids) {
          return false
        }
      }
      else -> return false
    }
  }
  return ownerAllowed
}

private fun parseSddlSections(sddl: String): Map<Char, String>? {
  val sections = mutableMapOf<Char, String>()
  var depth = 0
  var currentKey: Char? = null
  var currentStart = -1
  var i = 0
  while (i < sddl.length) {
    when (val ch = sddl[i]) {
      '(' -> depth++
      ')' -> {
        depth--
        if (depth < 0) return null
      }
      else ->
        if (
          depth == 0 &&
            (ch == 'O' || ch == 'G' || ch == 'D' || ch == 'S') &&
            i + 1 < sddl.length &&
            sddl[i + 1] == ':'
        ) {
          if (currentKey != null) {
            if (sections.put(currentKey, sddl.substring(currentStart, i)) != null) return null
          }
          currentKey = ch
          currentStart = i + 2
          i++ // skip ':'
        }
    }
    i++
  }
  if (depth != 0) return null
  if (currentKey != null) {
    if (sections.put(currentKey, sddl.substring(currentStart)) != null) return null
  }
  return sections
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
