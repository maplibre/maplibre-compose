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
        val ownerSid = WindowsSecurity.currentProcessOwnerSid()
        assertTrue(
          isTrustedSecuritySddl(
            WindowsSecurity.readOwnerAndDaclSddl(resecured),
            ownerSid,
            requireProtected = false,
          ),
        )
      }
    } finally {
      executor.shutdownNow()
      root.toFile().deleteRecursively()
    }
  }

  @Test
  fun extraction_rejects_shared_parent_path_on_posix_and_windows() {
    val views = FileSystems.getDefault().supportedFileAttributeViews()
    val root = createPrivateTestRoot()
    val sharedParent = root.resolve("shared")
    try {
      Files.createDirectories(sharedParent)
      if (views.contains("posix")) {
        Files.setPosixFilePermissions(sharedParent, PosixFilePermissions.fromString("rwxrwxrwx"))
      } else if (views.contains("acl")) {
        // Grant inheritable access to BUILTIN\Users via its locale-independent SID (S-1-5-32-545).
        grantWindowsUsersAccess(sharedParent, "(OI)(CI)M")
      } else {
        return
      }
      // Both extracting directly into the shared parent and extracting into a child beneath it
      // must be rejected (a shared parent can hold DELETE_CHILD / rename control over children).
      assertFailsWith<IllegalStateException> {
        extractLocationPuckLibrary(baseDir = sharedParent)
      }
      assertFailsWith<IllegalStateException> {
        extractLocationPuckLibrary(baseDir = sharedParent.resolve("child"))
      }
    } finally {
      root.toFile().deleteRecursively()
    }
  }

  @Test
  fun sddl_validation_canonicalizes_sids_and_rejects_untrusted_conditional_or_inherited_aces() {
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

    // Protected DACL checks reject unprotected DACLs and inherited allow OR deny ACEs.
    assertFalse(isTrustedSecuritySddl("D:AI(A;OICI;FA;;;$ownerSid)", ownerSid, true))
    assertFalse(isTrustedSecuritySddl("D:(A;OICI;FA;;;$ownerSid)", ownerSid, true))
    assertFalse(isTrustedSecuritySddl("D:P(A;OICIID;FA;;;$ownerSid)", ownerSid, true))
    assertFalse(
      isTrustedSecuritySddl("D:P(A;OICI;FA;;;$ownerSid)(D;ID;FW;;;WD)", ownerSid, true),
    )

    // Untrusted owner or principals (BUILTIN\Users = BU / S-1-5-32-545, Everyone = WD) are
    // rejected.
    assertFalse(isTrustedSecuritySddl("O:BUD:P(A;OICI;FA;;;$ownerSid)", ownerSid, true))
    assertFalse(
      isTrustedSecuritySddl("D:P(A;OICI;FA;;;$ownerSid)(A;OICI;FW;;;BU)", ownerSid, true),
    )
    assertFalse(
      isTrustedSecuritySddl("D:P(A;OICI;FA;;;$ownerSid)(A;OICI;FW;;;S-1-5-32-545)", ownerSid, true),
    )
    assertFalse(
      isTrustedSecuritySddl("D:P(A;OICI;FA;;;$ownerSid)(A;OICI;FR;;;WD)", ownerSid, false),
    )

    // Conditional allow ACEs (XA) and object allow ACEs (OA) are rejected.
    assertFalse(
      isTrustedSecuritySddl(
        """D:P(A;OICI;FA;;;$ownerSid)(XA;OICI;FA;;;WD;(WIN://SYSAPPID == "x"))""",
        ownerSid,
        false,
      ),
    )
    assertFalse(
      isTrustedSecuritySddl("D:P(A;OICI;FA;;;$ownerSid)(OA;OICI;FA;;;BU;;)", ownerSid, false),
    )

    // Missing owner entry or missing DACL is rejected.
    assertFalse(isTrustedSecuritySddl("D:P(A;OICI;FA;;;SY)", ownerSid, true))
    assertFalse(isTrustedSecuritySddl("O:$ownerSid", ownerSid, true))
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
        Path.of(localAppData, "MapLibreCompose").also { Files.createDirectories(it) }
      } else {
        Path.of(System.getProperty("java.io.tmpdir"))
      }
    return Files.createTempDirectory(parent, "mlc-puck-jvm-test-")
  }
}
