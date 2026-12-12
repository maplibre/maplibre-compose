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

private const val PosixGroupWriteBit = 0b000_010_000
private const val PosixOtherWriteBit = 0b000_000_010
private const val PosixStickyBit = 0b001_000_000_000

private val TrustedWindowsCanonicalSids: Set<String> = setOf("S-1-5-18", "S-1-5-32-544", "LA")

private val TrustedWindowsAncestorOwners: Set<String> =
  TrustedWindowsCanonicalSids +
    "S-1-5-80-956008885-3418522649-1831038044-1853292631-2271478464" // NT SERVICE\TrustedInstaller

private val SafeWindowsAncestorRightTokens: Set<String> =
  setOf("FR", "FX", "GR", "GX", "RC", "CC", "LC", "SW", "RP", "WP", "LO")

// Bits that allow replacing, renaming, deleting, or altering permissions on a child/ancestor.
private const val WindowsReplacementRightsMask: Long =
  0x0000_0002L or // FILE_WRITE_DATA / FILE_ADD_FILE
    0x0000_0040L or // FILE_DELETE_CHILD
    0x0001_0000L or // DELETE
    0x0004_0000L or // WRITE_DAC
    0x0008_0000L or // WRITE_OWNER
    0x1000_0000L or // GENERIC_ALL
    0x4000_0000L // GENERIC_WRITE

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
  val posixUid = if (isPosix) PosixSecurity.currentEffectiveUid() else null
  val windowsOwner = if (isPosix) null else WindowsSecurity.currentProcessOwner()
  val rootDir = resolvePrivateBaseDirectory(baseDir, isPosix, posixUid, windowsOwner)
  val platformCacheDir =
    ensurePrivateDirectory(rootDir.resolve(platformDir), posixUid, isPosix, windowsOwner)
  val versionDir =
    ensurePrivateDirectory(
      platformCacheDir.resolve(digestHex),
      posixUid,
      isPosix,
      windowsOwner,
    )

  val destination = versionDir.resolve(fileName)
  if (
    isVerifiedCachedFile(
      path = destination,
      expectedSize = bytes.size.toLong(),
      expectedDigest = expectedDigest,
      posixUid = posixUid,
      isPosix = isPosix,
      windowsOwner = windowsOwner,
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
    // Verify the staged temporary file's security and digest before publishing it atomically so
    // concurrent first-launch workers do not race against each other's post-move verification.
    check(
      isVerifiedCachedFile(
        path = temporary,
        expectedSize = bytes.size.toLong(),
        expectedDigest = expectedDigest,
        posixUid = posixUid,
        isPosix = isPosix,
        windowsOwner = windowsOwner,
      ),
    ) {
      "Staged location puck library failed verification at '${temporary.toAbsolutePath()}'."
    }
    moveIntoCache(
      temporary = temporary,
      destination = destination,
      expectedSize = bytes.size.toLong(),
      expectedDigest = expectedDigest,
      posixUid = posixUid,
      isPosix = isPosix,
      windowsOwner = windowsOwner,
    )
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
  posixUid: Int?,
  isPosix: Boolean,
  windowsOwner: WindowsOwner?,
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
        posixUid = posixUid,
        isPosix = isPosix,
        windowsOwner = windowsOwner,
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
  posixUid: Int?,
  isPosix: Boolean,
  windowsOwner: WindowsOwner?,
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
        val uid = Files.getAttribute(path, "unix:uid", LinkOption.NOFOLLOW_LINKS) as Int
        val perms = Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS)
        uid == requireNotNull(posixUid) &&
          perms.none { it in NonOwnerPosixPermissions } &&
          PosixSecurity.hasNoExtendedAllowAcl(path, isDirectory = false)
      } else {
        val owner = requireNotNull(windowsOwner)
        val sddl = WindowsSecurity.readOwnerAndDaclSddl(path)
        isTrustedSecuritySddl(
          sddl = sddl,
          ownerSid = owner.sid,
          requireProtected = false,
          ownerSddlToken = owner.sddlToken,
        )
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
  val allowStickyRootPosixAnchor: Boolean = false,
)

private fun resolvePrivateBaseDirectory(
  explicitBaseDir: Path?,
  isPosix: Boolean,
  posixUid: Int?,
  windowsOwner: WindowsOwner?,
): Path {
  val views = FileSystems.getDefault().supportedFileAttributeViews()
  check(isPosix || views.contains("acl")) {
    "Cannot create a private extraction directory for LocationPuckPlugin: " +
      "filesystem supports neither POSIX nor ACL permissions ($views)."
  }

  val candidates =
    if (explicitBaseDir != null) {
      val normalized = explicitBaseDir.toAbsolutePath().normalize()
      if (!isPosix) {
        // Validate path components before either Java NIO or Win32 sees them.
        val _ = WindowsSecurity.toWindowsExtendedPath(normalized)
      }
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
      return prepareAnchoredBaseDirectory(candidate, isPosix, posixUid, windowsOwner)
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
    // On POSIX, creating an rwx------ directory under a verified sticky root-owned or owner-only
    // java.io.tmpdir is safe as a fallback when $HOME is read-only. Never fall back to a shared
    // temp directory on Windows.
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
            allowStickyRootPosixAnchor = true,
          ),
        )
      }
    }
  }
}

private fun prepareAnchoredBaseDirectory(
  candidate: BaseDirectoryCandidate,
  isPosix: Boolean,
  posixUid: Int?,
  windowsOwner: WindowsOwner?,
): Path {
  val rawAnchor = candidate.anchor.toAbsolutePath().normalize()
  val verifiedAnchor =
    verifyTrustedAnchorChain(
      dir = rawAnchor,
      posixUid = posixUid,
      isPosix = isPosix,
      windowsOwner = windowsOwner,
      allowStickyRootPosixAnchor = candidate.allowStickyRootPosixAnchor,
    )
  var current = verifiedAnchor
  for ((index, segment) in candidate.relativeSegments.withIndex()) {
    val isLeaf = index == candidate.relativeSegments.lastIndex
    current =
      ensurePrivateDirectory(
        dir = current.resolve(segment),
        posixUid = posixUid,
        isPosix = isPosix,
        windowsOwner = windowsOwner,
        requireProtectedWindowsDacl = isLeaf,
      )
  }
  return current
}

internal fun verifyTrustedPosixAnchorChain(
  dir: Path,
  allowStickyRootAnchor: Boolean,
  currentUid: Int = PosixSecurity.currentEffectiveUid(),
): Path {
  if (!allowStickyRootAnchor) {
    val rawAttrs =
      Files.readAttributes(dir, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
    check(!rawAttrs.isSymbolicLink && !rawAttrs.isOther && rawAttrs.isDirectory) {
      "Anchor directory is not a regular directory: $dir"
    }
  }
  val resolvedAnchor = dir.toRealPath()
  var current: Path? = resolvedAnchor
  while (current != null) {
    val attrs =
      Files.readAttributes(current, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
    check(!attrs.isSymbolicLink && !attrs.isOther && attrs.isDirectory) {
      "Ancestor directory is not a regular directory: $current"
    }
    val uid = Files.getAttribute(current, "unix:uid", LinkOption.NOFOLLOW_LINKS) as Int
    val mode = Files.getAttribute(current, "unix:mode", LinkOption.NOFOLLOW_LINKS) as Int
    val isStickyCandidate = current == resolvedAnchor && allowStickyRootAnchor
    check(
      isTrustedPosixAncestorMode(
        uid = uid,
        mode = mode,
        currentUid = currentUid,
        allowStickyRootSharedWrite = isStickyCandidate || current.parent == null || uid == 0,
      ),
    ) {
      "Ancestor directory '$current' is replaceable by another user " +
        "(uid=$uid, mode=0${(mode and 0xFFF).toString(8)})."
    }
    check(PosixSecurity.hasNoExtendedAllowAcl(current, isDirectory = true)) {
      "Ancestor directory '$current' has an extended allow ACL that can override mode/sticky checks."
    }
    current = current.parent
  }
  return resolvedAnchor
}

internal fun isTrustedPosixAncestorMode(
  uid: Int,
  mode: Int,
  currentUid: Int,
  allowStickyRootSharedWrite: Boolean,
): Boolean {
  if (uid != currentUid && uid != 0) return false
  val groupOrOtherWritable = (mode and (PosixGroupWriteBit or PosixOtherWriteBit)) != 0
  if (!groupOrOtherWritable) return true
  val isSticky = (mode and PosixStickyBit) != 0
  return allowStickyRootSharedWrite && uid == 0 && isSticky
}

private fun verifyTrustedAnchorChain(
  dir: Path,
  posixUid: Int?,
  isPosix: Boolean,
  windowsOwner: WindowsOwner?,
  allowStickyRootPosixAnchor: Boolean,
): Path {
  if (isPosix) {
    val expectedUid = requireNotNull(posixUid)
    val resolved =
      verifyTrustedPosixAnchorChain(
        dir = dir,
        allowStickyRootAnchor = allowStickyRootPosixAnchor,
        currentUid = expectedUid,
      )
    if (!allowStickyRootPosixAnchor) {
      val actualUid = Files.getAttribute(resolved, "unix:uid", LinkOption.NOFOLLOW_LINKS) as Int
      check(actualUid == expectedUid) {
        "Anchor directory '$resolved' is owned by uid $actualUid, expected $expectedUid."
      }
    }
    return resolved
  }

  val owner = requireNotNull(windowsOwner)
  val _ = WindowsSecurity.toWindowsExtendedPath(dir)
  val attrs = Files.readAttributes(dir, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
  check(!attrs.isSymbolicLink && !attrs.isOther && attrs.isDirectory) {
    "Anchor directory is not a regular directory: $dir"
  }
  val anchorSddl = WindowsSecurity.readOwnerAndDaclSddl(dir)
  check(
    isTrustedSecuritySddl(
      sddl = anchorSddl,
      ownerSid = owner.sid,
      requireProtected = false,
      ownerSddlToken = owner.sddlToken,
    ),
  ) {
    "Anchor directory '$dir' does not have a trusted owner and DACL (SDDL: '$anchorSddl')."
  }

  // Verify every ancestor above the anchor up to the volume root cannot be replaced by an untrusted
  // principal and contains no symlinks or NTFS junctions.
  var ancestor = dir.parent
  while (ancestor != null) {
    if (ancestor.parent != null) {
      val aAttrs =
        Files.readAttributes(ancestor, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
      check(!aAttrs.isSymbolicLink && !aAttrs.isOther && aAttrs.isDirectory) {
        "Ancestor directory '$ancestor' is not a regular directory."
      }
    }
    val ancestorSddl = WindowsSecurity.readOwnerAndDaclSddl(ancestor)
    check(isTrustedWindowsAncestorSddl(ancestorSddl, owner.sid, owner.sddlToken)) {
      "Ancestor directory '$ancestor' allows untrusted replacement rights (SDDL: '$ancestorSddl')."
    }
    ancestor = ancestor.parent
  }
  return dir
}

private fun ensurePrivateDirectory(
  dir: Path,
  posixUid: Int?,
  isPosix: Boolean,
  windowsOwner: WindowsOwner?,
  requireProtectedWindowsDacl: Boolean = true,
): Path {
  if (!isPosix) {
    val _ = WindowsSecurity.toWindowsExtendedPath(dir)
  }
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
      created = WindowsSecurity.createProtectedDirectory(dir, requireNotNull(windowsOwner).sid)
    }
  }

  try {
    verifyPrivateDirectory(
      dir = dir,
      posixUid = posixUid,
      isPosix = isPosix,
      windowsOwner = windowsOwner,
      requireProtectedWindowsDacl = requireProtectedWindowsDacl,
    )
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
  posixUid: Int?,
  isPosix: Boolean,
  windowsOwner: WindowsOwner?,
  requireProtectedWindowsDacl: Boolean = true,
) {
  val attrs = Files.readAttributes(dir, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
  // Reject symlinks AND non-symlink reparse points (such as Windows NTFS directory junctions).
  check(!attrs.isSymbolicLink && !attrs.isOther && attrs.isDirectory) {
    "Extraction directory is not a regular directory: $dir"
  }
  if (isPosix) {
    val actualUid = Files.getAttribute(dir, "unix:uid", LinkOption.NOFOLLOW_LINKS) as Int
    val expectedUid = requireNotNull(posixUid)
    check(actualUid == expectedUid) {
      "Extraction directory '$dir' is owned by uid $actualUid, expected $expectedUid."
    }
    val perms = Files.getPosixFilePermissions(dir, LinkOption.NOFOLLOW_LINKS)
    check(perms == OwnerOnlyDirPosixPermissions) {
      "Extraction directory '$dir' has permissions '${PosixFilePermissions.toString(perms)}', " +
        "expected 'rwx------'."
    }
    check(PosixSecurity.hasNoExtendedAllowAcl(dir, isDirectory = true)) {
      "Extraction directory '$dir' has an extended allow ACL."
    }
  } else {
    val owner = requireNotNull(windowsOwner)
    val sddl = WindowsSecurity.readOwnerAndDaclSddl(dir)
    check(
      isTrustedSecuritySddl(
        sddl = sddl,
        ownerSid = owner.sid,
        requireProtected = requireProtectedWindowsDacl,
        ownerSddlToken = owner.sddlToken,
      ),
    ) {
      "Extraction directory '$dir' does not have a protected trusted DACL (SDDL: '$sddl')."
    }
  }
}

internal fun canonicalizeWindowsSid(trustee: String): String =
  when (val upper = trustee.trim().uppercase()) {
    "SY" -> "S-1-5-18"
    "BA" -> "S-1-5-32-544"
    "LS" -> "S-1-5-19"
    "NS" -> "S-1-5-20"
    else -> upper
  }

private fun canonicalOwnerTokens(ownerSid: String, ownerSddlToken: String?): Set<String> =
  buildSet {
    add(canonicalizeWindowsSid(ownerSid))
    if (ownerSddlToken != null) add(canonicalizeWindowsSid(ownerSddlToken))
  }

/**
 * Verifies a Windows SDDL string declares a trusted owner (`O:`, required) and a DACL (`D:`) whose
 * allow entries are all unconditional plain allow ACEs (`A`) restricted to [ownerSid] (or its SDDL
 * alias [ownerSddlToken], such as `LA` for the built-in local Administrator), `SYSTEM` (`S-1-5-18`
 * / `SY`), or `Administrators` (`S-1-5-32-544` / `BA` / `LA`).
 *
 * When [requireProtected] is true, the DACL must also declare the `P` (`SE_DACL_PROTECTED`) flag
 * and contain no `ID` (inherited) ACE of any type (allow or deny). Unrecognized, conditional
 * (`XA`/`XD`), and object (`OA`/`OD`) ACE types are always rejected.
 */
internal fun isTrustedSecuritySddl(
  sddl: String,
  ownerSid: String,
  requireProtected: Boolean,
  ownerSddlToken: String? = null,
): Boolean {
  val ownerTokens = canonicalOwnerTokens(ownerSid, ownerSddlToken)
  val sections = parseSddlSections(sddl) ?: return false

  val ownerSection = sections['O'] ?: return false
  val canonicalActualOwner = canonicalizeWindowsSid(ownerSection)
  if (
    canonicalActualOwner !in ownerTokens && canonicalActualOwner !in TrustedWindowsCanonicalSids
  ) {
    return false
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
        if (sid in ownerTokens) {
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

/**
 * Verifies a Windows ancestor directory above the private anchor (e.g. `C:\Users`, `C:\`) is owned
 * by a trusted principal and grants no replacement/write/delete/DACL-modification rights to any
 * untrusted principal.
 */
internal fun isTrustedWindowsAncestorSddl(
  sddl: String,
  ownerSid: String,
  ownerSddlToken: String? = null,
): Boolean {
  val ownerTokens = canonicalOwnerTokens(ownerSid, ownerSddlToken)
  val sections = parseSddlSections(sddl) ?: return false

  val ownerSection = sections['O'] ?: return false
  val canonicalActualOwner = canonicalizeWindowsSid(ownerSection)
  if (
    canonicalActualOwner !in ownerTokens && canonicalActualOwner !in TrustedWindowsAncestorOwners
  ) {
    return false
  }

  val daclSection = sections['D'] ?: return false
  val firstParen = daclSection.indexOf('(')
  if (firstParen < 0) return false
  val aces = parseSddlAces(daclSection.substring(firstParen)) ?: return false
  if (aces.isEmpty()) return false

  for (ace in aces) {
    val fields = ace.split(';')
    if (fields.size != 6) return false
    val aceType = fields[0].uppercase()
    val aceFlags = splitAceFlags(fields[1].uppercase())
    val rights = fields[2].uppercase()
    val sid = canonicalizeWindowsSid(fields[5])
    when (aceType) {
      "D" -> continue
      "A" -> {
        if (sid in ownerTokens || sid in TrustedWindowsCanonicalSids) continue
        // Inherit-only ACEs do not grant effective access on this ancestor directory itself.
        if ("IO" in aceFlags) continue
        if (!isReadOnlyWindowsAncestorRights(rights)) return false
      }
      else -> return false
    }
  }
  return true
}

private fun isReadOnlyWindowsAncestorRights(rights: String): Boolean {
  if (rights.isEmpty()) return false
  if (rights.startsWith("0X")) {
    val mask = rights.substring(2).toLongOrNull(16) ?: return false
    return (mask and WindowsReplacementRightsMask) == 0L
  }
  if (rights.length % 2 != 0) return false
  var i = 0
  while (i + 1 < rights.length) {
    val token = rights.substring(i, i + 2)
    if (token !in SafeWindowsAncestorRightTokens) return false
    i += 2
  }
  return true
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
