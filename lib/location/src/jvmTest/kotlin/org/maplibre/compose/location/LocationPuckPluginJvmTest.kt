package org.maplibre.compose.location

import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LocationPuckPluginJvmTest {
  @Test
  fun extraction_reuses_verified_content_addressed_file_without_deleting_live_extractions() {
    val root = createPrivateTestRoot()
    val baseDir = root.resolve("location-puck")
    try {
      val first = Path.of(extractLocationPuckLibrary(baseDir = baseDir))
      assertTrue(Files.isRegularFile(first))
      val firstBytes = Files.readAllBytes(first)

      if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
        assertEquals(
          "rwx------",
          PosixFilePermissions.toString(Files.getPosixFilePermissions(baseDir)),
        )
        assertEquals(
          "rwx------",
          PosixFilePermissions.toString(Files.getPosixFilePermissions(first.parent)),
        )
      }

      // A second extraction (as from a concurrent JVM) preserves and reuses the live file.
      val second = Path.of(extractLocationPuckLibrary(baseDir = baseDir))
      assertEquals(first, second)
      assertTrue(Files.isRegularFile(first))
      assertContentEquals(firstBytes, Files.readAllBytes(second))

      // If the cached bytes are corrupted, the next extraction detects the digest mismatch and
      // restores the exact bundled library bytes.
      Files.write(first, byteArrayOf(0, 1, 2, 3))
      val repaired = Path.of(extractLocationPuckLibrary(baseDir = baseDir))
      assertEquals(first, repaired)
      assertContentEquals(firstBytes, Files.readAllBytes(repaired))
    } finally {
      root.toFile().deleteRecursively()
    }
  }

  @Test
  fun extraction_rejects_untrusted_existing_directory_and_hardens_new_windows_child() {
    val views = FileSystems.getDefault().supportedFileAttributeViews()
    val root = createPrivateTestRoot()
    val sharedParent = root.resolve("shared")
    try {
      Files.createDirectories(sharedParent)
      if (views.contains("posix")) {
        Files.setPosixFilePermissions(sharedParent, PosixFilePermissions.fromString("rwxrwxrwx"))
        assertFailsWith<IllegalStateException> {
          extractLocationPuckLibrary(baseDir = sharedParent)
        }
      } else if (views.contains("acl")) {
        // Grant inheritable access to BUILTIN\Users via its locale-independent SID (S-1-5-32-545).
        val systemRoot = System.getenv("SystemRoot")?.takeIf { it.isNotBlank() } ?: "C:\\Windows"
        val icacls = Path.of(systemRoot, "System32", "icacls.exe").toString()
        val grant =
          ProcessBuilder(
              icacls,
              sharedParent.toAbsolutePath().toString(),
              "/grant",
              "*S-1-5-32-545:(OI)(CI)M",
            )
            .redirectErrorStream(true)
            .start()
        assertEquals(0, grant.waitFor(), grant.inputStream.bufferedReader().readText())

        // Passing the already-shared parent directly must be rejected.
        assertFailsWith<IllegalStateException> {
          extractLocationPuckLibrary(baseDir = sharedParent)
        }

        // Creating a fresh child beneath that shared parent must strip inheritance into a protected
        // DACL and succeed safely.
        val hardened = Path.of(extractLocationPuckLibrary(baseDir = sharedParent.resolve("child")))
        assertTrue(Files.isRegularFile(hardened))
      }
    } finally {
      root.toFile().deleteRecursively()
    }
  }

  @Test
  fun sddl_validation_enforces_protected_dacl_sids_and_rejects_conditional_or_inherited_aces() {
    val ownerSid = "S-1-5-21-123456-789012-345678-1001"

    assertTrue(isProtectedTrustedSddl("D:P(A;OICI;FA;;;$ownerSid)", ownerSid))
    assertTrue(
      isProtectedTrustedSddl(
        "D:PAI(A;OICI;FA;;;$ownerSid)(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)",
        ownerSid,
      ),
    )
    assertTrue(
      isProtectedTrustedSddl(
        "O:${ownerSid}G:S-1-5-21-513D:PAI(A;OICI;FA;;;$ownerSid)(A;OICI;FA;;;S-1-5-18)(A;OICI;FA;;;S-1-5-32-544)S:AI",
        ownerSid,
      ),
    )

    // Unprotected DACL (no P flag) must be rejected.
    assertFalse(isProtectedTrustedSddl("D:AI(A;OICI;FA;;;$ownerSid)", ownerSid))
    assertFalse(isProtectedTrustedSddl("D:(A;OICI;FA;;;$ownerSid)", ownerSid))

    // Inherited ACE (ID flag) must be rejected.
    assertFalse(isProtectedTrustedSddl("D:P(A;OICIID;FA;;;$ownerSid)", ownerSid))

    // Untrusted principals (BUILTIN\Users = BU / S-1-5-32-545, Everyone = WD) must be rejected.
    assertFalse(
      isProtectedTrustedSddl("D:P(A;OICI;FA;;;$ownerSid)(A;OICI;FW;;;BU)", ownerSid),
    )
    assertFalse(
      isProtectedTrustedSddl("D:P(A;OICI;FA;;;$ownerSid)(A;OICI;FW;;;S-1-5-32-545)", ownerSid),
    )
    assertFalse(
      isProtectedTrustedSddl("D:P(A;OICI;FA;;;$ownerSid)(A;OICI;FR;;;WD)", ownerSid),
    )

    // Conditional allow ACEs (XA) and object allow ACEs (OA) must be rejected.
    assertFalse(
      isProtectedTrustedSddl(
        """D:P(A;OICI;FA;;;$ownerSid)(XA;OICI;FA;;;WD;(WIN://SYSAPPID == "x"))""",
        ownerSid,
      ),
    )
    assertFalse(
      isProtectedTrustedSddl("D:P(A;OICI;FA;;;$ownerSid)(OA;OICI;FA;;;BU;;)", ownerSid),
    )

    // Missing owner entry or missing DACL must be rejected.
    assertFalse(isProtectedTrustedSddl("D:P(A;OICI;FA;;;SY)", ownerSid))
    assertFalse(isProtectedTrustedSddl("O:$ownerSid", ownerSid))
  }

  @Test
  fun parse_whoami_csv_sid_handles_localized_user_names() {
    assertEquals(
      "S-1-5-21-111-222-333-1001",
      parseWhoamiCsvSid("\"RECHNER\\Büro\",\"S-1-5-21-111-222-333-1001\"\r\n"),
    )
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
