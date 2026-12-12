package org.maplibre.compose.location

import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LocationPuckPluginJvmTest {
  @Test
  fun concurrent_first_launches_and_reuse_preserve_and_verify_cached_library() {
    val root = createPrivateTestRoot()
    val baseDir = root.resolve("location-puck")
    val workers = 8
    val executor = Executors.newFixedThreadPool(workers)
    val startGate = CountDownLatch(1)
    try {
      val futures =
        List(workers) {
          executor.submit<Path> {
            startGate.await()
            Path.of(extractLocationPuckLibrary(baseDir = baseDir))
          }
        }
      startGate.countDown()
      val paths = futures.map { it.get(30, TimeUnit.SECONDS) }
      val first = paths.first()
      assertTrue(paths.all { it == first }, "All concurrent launches should resolve the same path")
      assertTrue(Files.isRegularFile(first))
      val expectedBytes = Files.readAllBytes(first)

      if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
        assertEquals(
          "rwx------",
          PosixFilePermissions.toString(Files.getPosixFilePermissions(baseDir)),
        )
        assertEquals(
          "rwx------",
          PosixFilePermissions.toString(Files.getPosixFilePermissions(first.parent)),
        )
        assertEquals(
          "rw-------",
          PosixFilePermissions.toString(Files.getPosixFilePermissions(first)),
        )
      }

      // Tampering with the cached bytes is detected and replaced.
      Files.write(first, byteArrayOf(0, 1, 2, 3))
      val repaired = Path.of(extractLocationPuckLibrary(baseDir = baseDir))
      assertEquals(first, repaired)
      assertContentEquals(expectedBytes, Files.readAllBytes(repaired))

      // Loosening permissions on the cached library file is detected and replaced with an
      // owner-only copy.
      if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
        Files.setPosixFilePermissions(first, PosixFilePermissions.fromString("rw-rw-rw-"))
        val resecured = Path.of(extractLocationPuckLibrary(baseDir = baseDir))
        assertEquals(first, resecured)
        assertEquals(
          "rw-------",
          PosixFilePermissions.toString(Files.getPosixFilePermissions(resecured)),
        )
      } else if (FileSystems.getDefault().supportedFileAttributeViews().contains("acl")) {
        grantWindowsUsersAccess(first, "W")
        val resecured = Path.of(extractLocationPuckLibrary(baseDir = baseDir))
        assertEquals(first, resecured)
        val owner = WindowsSecurity.currentProcessOwner()
        assertTrue(
          isTrustedSecuritySddl(
            sddl = WindowsSecurity.readOwnerAndDaclSddl(resecured),
            ownerSid = owner.sid,
            requireProtected = false,
            ownerSddlToken = owner.sddlToken,
          ),
        )
      }
    } finally {
      executor.shutdownNow()
      root.toFile().deleteRecursively()
    }
  }

  @Test
  fun extraction_rejects_shared_parent_and_private_anchor_below_shared_ancestor() {
    val views = FileSystems.getDefault().supportedFileAttributeViews()
    val root = createPrivateTestRoot()
    val sharedAncestor = root.resolve("shared")
    val privateAnchor = sharedAncestor.resolve("private-anchor")
    try {
      Files.createDirectories(sharedAncestor)
      if (views.contains("posix")) {
        Files.setPosixFilePermissions(sharedAncestor, PosixFilePermissions.fromString("rwxrwxrwx"))
        Files.createDirectory(
          privateAnchor,
          PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")),
        )
        // Non-sticky shared directory must also be rejected as a POSIX sticky temp fallback.
        assertFailsWith<IllegalStateException> {
          verifyTrustedPosixAnchorChain(sharedAncestor, allowStickyRootAnchor = true)
        }
      } else if (views.contains("acl")) {
        // Grant inheritable modify access to BUILTIN\Users via its locale-independent SID.
        grantWindowsUsersAccess(sharedAncestor, "(OI)(CI)M")
        val ownerSid = WindowsSecurity.currentProcessOwnerSid()
        assertTrue(WindowsSecurity.createProtectedDirectory(privateAnchor, ownerSid))
      } else {
        return
      }

      // Extracting directly into the shared ancestor or its child is rejected.
      assertFailsWith<IllegalStateException> {
        extractLocationPuckLibrary(baseDir = sharedAncestor)
      }
      assertFailsWith<IllegalStateException> {
        extractLocationPuckLibrary(baseDir = sharedAncestor.resolve("child"))
      }
      // Extracting into a private anchor beneath a replaceable shared ancestor is ALSO rejected.
      assertFailsWith<IllegalStateException> {
        extractLocationPuckLibrary(baseDir = privateAnchor.resolve("cache"))
      }
    } finally {
      root.toFile().deleteRecursively()
    }
  }

  @Test
  fun posix_ancestor_mode_check_requires_sticky_root_for_shared_writes() {
    val currentUid = 501
    assertTrue(isTrustedPosixAncestorMode(currentUid, 0b111_000_000, currentUid, false))
    assertTrue(isTrustedPosixAncestorMode(currentUid, 0b111_101_101, currentUid, false))
    assertTrue(isTrustedPosixAncestorMode(0, 0b111_101_101, currentUid, false))
    // Root-owned sticky /tmp (01777) is allowed only when sticky shared writes are permitted.
    assertTrue(isTrustedPosixAncestorMode(0, 0b001_111_111_111, currentUid, true))
    assertFalse(isTrustedPosixAncestorMode(0, 0b001_111_111_111, currentUid, false))
    // Non-sticky world/group-writable directories are always rejected.
    assertFalse(isTrustedPosixAncestorMode(0, 0b111_111_111, currentUid, true))
    assertFalse(isTrustedPosixAncestorMode(currentUid, 0b111_111_111, currentUid, true))
    assertFalse(isTrustedPosixAncestorMode(currentUid, 0b001_111_111_111, currentUid, true))
    // Foreign non-root owner is always rejected.
    assertFalse(isTrustedPosixAncestorMode(999, 0b111_000_000, currentUid, true))
  }

  @Test
  fun macos_extended_allow_acl_is_rejected_even_with_0700_mode_bits() {
    if (!System.getProperty("os.name").lowercase().startsWith("mac")) return
    val root = createPrivateTestRoot()
    val aclDir = root.resolve("acl-parent")
    val privateChild = aclDir.resolve("private-child")
    try {
      Files.createDirectory(
        aclDir,
        PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")),
      )
      Files.createDirectory(
        privateChild,
        PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")),
      )
      // Attach a macOS extended ACL granting everyone delete_child while keeping mode bits 0700.
      val chmod =
        ProcessBuilder(
            "chmod",
            "+a",
            "everyone allow delete_child",
            aclDir.toAbsolutePath().toString(),
          )
          .redirectErrorStream(true)
          .start()
      assertEquals(0, chmod.waitFor(), chmod.inputStream.bufferedReader().readText())
      assertEquals(
        "rwx------",
        PosixFilePermissions.toString(Files.getPosixFilePermissions(aclDir)),
      )

      assertFailsWith<IllegalStateException> {
        extractLocationPuckLibrary(baseDir = privateChild.resolve("cache"))
      }
    } finally {
      root.toFile().deleteRecursively()
    }
  }

  @Test
  fun macos_traversable_unreadable_ancestor_passes_acl_check_via_o_search() {
    if (!System.getProperty("os.name").lowercase().startsWith("mac")) return
    val root = createPrivateTestRoot()
    val execOnlyAncestor = root.resolve("exec-only-ancestor")
    val privateAnchor = execOnlyAncestor.resolve("private-anchor")
    try {
      Files.createDirectories(privateAnchor)
      Files.setPosixFilePermissions(privateAnchor, PosixFilePermissions.fromString("rwx------"))
      // Execute-only (`--x------`) ancestor is traversable without directory read permission.
      Files.setPosixFilePermissions(execOnlyAncestor, PosixFilePermissions.fromString("--x------"))

      val extracted = Path.of(extractLocationPuckLibrary(baseDir = privateAnchor.resolve("cache")))
      assertTrue(Files.isRegularFile(extracted))
    } finally {
      try {
        Files.setPosixFilePermissions(
          execOnlyAncestor,
          PosixFilePermissions.fromString("rwx------"),
        )
      } catch (_: Throwable) {}
      root.toFile().deleteRecursively()
    }
  }

  @Test
  fun macos_inherited_deny_acl_is_accepted_while_allow_acl_is_rejected() {
    if (!System.getProperty("os.name").lowercase().startsWith("mac")) return
    val root = createPrivateTestRoot()
    val denyParent = root.resolve("deny-parent")
    val denyChild = denyParent.resolve("inherited-deny-child")
    try {
      Files.createDirectory(
        denyParent,
        PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")),
      )
      // Attach an inheritable deny ACL on directories (producing `deny,inherited` on child
      // directories without blocking atomic rename of temporary files inside the cache).
      val chmod =
        ProcessBuilder(
            "chmod",
            "+a",
            "everyone deny delete,directory_inherit",
            denyParent.toAbsolutePath().toString(),
          )
          .redirectErrorStream(true)
          .start()
      assertEquals(0, chmod.waitFor(), chmod.inputStream.bufferedReader().readText())
      Files.createDirectory(
        denyChild,
        PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")),
      )

      val extracted = Path.of(extractLocationPuckLibrary(baseDir = denyChild.resolve("cache")))
      assertTrue(Files.isRegularFile(extracted))
    } finally {
      // Remove deny-delete ACLs before cleaning up the temp tree.
      ProcessBuilder("chmod", "-RN", root.toAbsolutePath().toString()).start().waitFor()
      root.toFile().deleteRecursively()
    }
  }

  @Test
  fun windows_extended_path_prefixes_drive_and_unc_paths_and_rejects_ambiguous_components() {
    assertEquals(
      "\\\\?\\C:\\Users\\alice\\AppData\\Local\\MapLibreCompose",
      WindowsSecurity.toWindowsExtendedPathString(
        "C:\\Users\\alice\\AppData\\Local\\MapLibreCompose",
      ),
    )
    assertEquals(
      "\\\\?\\UNC\\server\\share\\profiles\\alice",
      WindowsSecurity.toWindowsExtendedPathString("\\\\server\\share\\profiles\\alice"),
    )
    assertEquals(
      "\\\\?\\C:\\already\\extended",
      WindowsSecurity.toWindowsExtendedPathString("\\\\?\\C:\\already\\extended"),
    )
    assertFailsWith<IllegalArgumentException> {
      WindowsSecurity.toWindowsExtendedPathString("C:\\Users\\alice\\cache.")
    }
    assertFailsWith<IllegalArgumentException> {
      WindowsSecurity.toWindowsExtendedPathString("C:\\Users\\alice\\cache ")
    }
  }

  @Test
  fun sddl_validation_enforces_owner_sids_protected_flags_and_ancestor_rights() {
    val ownerSid = "S-1-5-21-123456-789012-345678-1001"

    assertTrue(
      isTrustedSecuritySddl("O:${ownerSid}D:P(A;OICI;FA;;;$ownerSid)", ownerSid, true),
    )
    assertTrue(
      isTrustedSecuritySddl(
        "O:${ownerSid}D:PAI(A;OICI;FA;;;$ownerSid)(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)",
        ownerSid,
        true,
      ),
    )
    assertTrue(
      isTrustedSecuritySddl(
        "O:${ownerSid}G:S-1-5-21-513D:PAI(A;OICI;FA;;;$ownerSid)(A;OICI;FA;;;S-1-5-18)(A;OICI;FA;;;S-1-5-32-544)S:AI",
        ownerSid,
        true,
      ),
    )

    // LocalSystem process (ownerSid = S-1-5-18) matches SDDL alias SY.
    assertTrue(
      isTrustedSecuritySddl("O:SYD:P(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)", "S-1-5-18", true),
    )

    // Ancestor check (requireProtected = false) accepts inherited trusted entries.
    assertTrue(
      isTrustedSecuritySddl(
        "O:${ownerSid}D:AI(A;OICIID;FA;;;$ownerSid)(A;OICIID;FA;;;SY)(A;OICIID;FA;;;BA)",
        ownerSid,
        false,
      ),
    )

    // Missing O: section must be rejected even with an otherwise valid DACL.
    assertFalse(isTrustedSecuritySddl("D:P(A;OICI;FA;;;$ownerSid)", ownerSid, true))
    assertFalse(isTrustedSecuritySddl("D:P(A;OICI;FA;;;$ownerSid)", ownerSid, false))

    // Protected DACL checks reject unprotected DACLs and inherited allow OR deny ACEs.
    assertFalse(isTrustedSecuritySddl("O:${ownerSid}D:AI(A;OICI;FA;;;$ownerSid)", ownerSid, true))
    assertFalse(isTrustedSecuritySddl("O:${ownerSid}D:(A;OICI;FA;;;$ownerSid)", ownerSid, true))
    assertFalse(
      isTrustedSecuritySddl("O:${ownerSid}D:P(A;OICIID;FA;;;$ownerSid)", ownerSid, true),
    )
    assertFalse(
      isTrustedSecuritySddl(
        "O:${ownerSid}D:P(A;OICI;FA;;;$ownerSid)(D;ID;FW;;;WD)",
        ownerSid,
        true,
      ),
    )

    // Untrusted owner or principals (BUILTIN\Users = BU / S-1-5-32-545, Everyone = WD) are
    // rejected.
    assertFalse(isTrustedSecuritySddl("O:BUD:P(A;OICI;FA;;;$ownerSid)", ownerSid, true))
    assertFalse(
      isTrustedSecuritySddl(
        "O:${ownerSid}D:P(A;OICI;FA;;;$ownerSid)(A;OICI;FW;;;BU)",
        ownerSid,
        true,
      ),
    )
    assertFalse(
      isTrustedSecuritySddl(
        "O:${ownerSid}D:P(A;OICI;FA;;;$ownerSid)(A;OICI;FW;;;S-1-5-32-545)",
        ownerSid,
        true,
      ),
    )
    assertFalse(
      isTrustedSecuritySddl(
        "O:${ownerSid}D:P(A;OICI;FA;;;$ownerSid)(A;OICI;FR;;;WD)",
        ownerSid,
        false,
      ),
    )

    // Conditional allow ACEs (XA) and object allow ACEs (OA) are rejected.
    assertFalse(
      isTrustedSecuritySddl(
        """O:${ownerSid}D:P(A;OICI;FA;;;$ownerSid)(XA;OICI;FA;;;WD;(WIN://SYSAPPID == "x"))""",
        ownerSid,
        false,
      ),
    )
    assertFalse(
      isTrustedSecuritySddl(
        "O:${ownerSid}D:P(A;OICI;FA;;;$ownerSid)(OA;OICI;FA;;;BU;;)",
        ownerSid,
        false,
      ),
    )

    // Built-in local Administrator (RID 500) is formatted as the SDDL alias "LA" by Windows.
    val localAdminSid = "S-1-5-21-1-2-3-500"
    assertTrue(
      isTrustedSecuritySddl(
        sddl = "O:LAD:(A;OICIID;FA;;;SY)(A;OICIID;FA;;;BA)(A;OICIID;FA;;;LA)",
        ownerSid = localAdminSid,
        requireProtected = false,
        ownerSddlToken = "LA",
      ),
    )
    assertTrue(
      isTrustedSecuritySddl(
        sddl = "O:BAD:(A;OICIID;FA;;;SY)(A;OICIID;FA;;;BA)(A;OICIID;FA;;;LA)",
        ownerSid = localAdminSid,
        requireProtected = false,
        ownerSddlToken = "LA",
      ),
    )
    assertTrue(
      isTrustedSecuritySddl(
        sddl = "O:LAD:P(A;OICI;FA;;;LA)(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)",
        ownerSid = localAdminSid,
        requireProtected = true,
        ownerSddlToken = "LA",
      ),
    )
    // A standard user without the LA alias does not satisfy ownerAllowed from an LA-only DACL.
    assertFalse(
      isTrustedSecuritySddl(
        sddl = "O:LAD:P(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)(A;OICI;FA;;;LA)",
        ownerSid = ownerSid,
        requireProtected = true,
      ),
    )
    // LocalService / NetworkService SDDL aliases canonicalize to their numeric SIDs.
    assertTrue(
      isTrustedSecuritySddl("O:LSD:P(A;OICI;FA;;;LS)(A;OICI;FA;;;SY)", "S-1-5-19", true),
    )
    assertTrue(
      isTrustedSecuritySddl("O:NSD:P(A;OICI;FA;;;NS)(A;OICI;FA;;;SY)", "S-1-5-20", true),
    )

    // Missing owner allow entry or missing DACL is rejected.
    assertFalse(isTrustedSecuritySddl("O:${ownerSid}D:P(A;OICI;FA;;;SY)", ownerSid, true))
    assertFalse(isTrustedSecuritySddl("O:$ownerSid", ownerSid, true))

    // Windows ancestor SDDL check accepts read-only Users (e.g. C:\Users, C:\ with CI;LC and
    // CIIO;DC) and rejects write/delete/modify grants to untrusted principals.
    assertTrue(
      isTrustedWindowsAncestorSddl(
        "O:SYD:PAI(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)(A;OICI;0x1200a9;;;BU)",
        ownerSid,
      ),
    )
    assertTrue(
      isTrustedWindowsAncestorSddl(
        "O:S-1-5-80-956008885-3418522649-1831038044-1853292631-2271478464" +
          "D:PAI(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)(A;OICI;0x1200a9;;;BU)" +
          "(A;CI;LC;;;BU)(A;CIIO;DC;;;BU)(A;OICIIO;GA;;;CO)",
        localAdminSid,
        ownerSddlToken = "LA",
      ),
    )
    assertFalse(
      isTrustedWindowsAncestorSddl(
        "O:SYD:PAI(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)(A;OICI;0x1301bf;;;BU)",
        ownerSid,
      ),
    )
    assertFalse(
      isTrustedWindowsAncestorSddl(
        "O:SYD:PAI(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)(A;OICI;FW;;;BU)",
        ownerSid,
      ),
    )
    assertFalse(
      isTrustedWindowsAncestorSddl(
        "D:PAI(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)",
        ownerSid,
      ),
    )
  }

  private fun grantWindowsUsersAccess(path: Path, permission: String) {
    val systemRoot = System.getenv("SystemRoot")?.takeIf { it.isNotBlank() } ?: "C:\\Windows"
    val icacls = Path.of(systemRoot, "System32", "icacls.exe").toString()
    val grant =
      ProcessBuilder(
          icacls,
          path.toAbsolutePath().toString(),
          "/grant",
          "*S-1-5-32-545:$permission",
        )
        .redirectErrorStream(true)
        .start()
    assertEquals(0, grant.waitFor(), grant.inputStream.bufferedReader().readText())
  }

  private fun createPrivateTestRoot(): Path {
    val views = FileSystems.getDefault().supportedFileAttributeViews()
    if (views.contains("posix")) {
      return Files.createTempDirectory(
        "mlc-puck-jvm-test-",
        PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")),
      )
    }
    val localAppData = System.getenv("LOCALAPPDATA")?.takeIf { it.isNotBlank() }
    val parent =
      if (localAppData != null) {
        Path.of(localAppData)
      } else {
        Path.of(System.getProperty("java.io.tmpdir"))
      }
    return Files.createTempDirectory(parent, "mlc-puck-jvm-test-")
  }
}
