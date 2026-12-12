package org.maplibre.compose.location

import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.AclEntry
import java.nio.file.attribute.AclEntryFlag
import java.nio.file.attribute.AclEntryPermission
import java.nio.file.attribute.AclEntryType
import java.nio.file.attribute.AclFileAttributeView
import java.nio.file.attribute.PosixFilePermissions
import java.nio.file.attribute.UserPrincipal
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class LocationPuckPluginJvmTest {
  @Test
  fun extraction_uses_fresh_private_directory_sweeps_stale_runs_and_registers_lifo_cleanup() {
    val root = createPrivateTestRoot()
    val baseDir = root.resolve("location-puck")
    val staleRun = baseDir.resolve("run-stale-previous")
    val staleDll = staleRun.resolve("stale.bin")
    val unrelatedDir = baseDir.resolve("keep-me")
    try {
      Files.createDirectories(staleRun)
      Files.write(staleDll, byteArrayOf(1, 2, 3))
      Files.createDirectories(unrelatedDir)
      if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
        Files.setPosixFilePermissions(baseDir, PosixFilePermissions.fromString("rwx------"))
      }

      val firstCleanup = mutableListOf<Path>()
      val first =
        Path.of(
          extractLocationPuckLibrary(baseDir = baseDir, registerDeleteOnExit = firstCleanup::add),
        )
      assertTrue(Files.isRegularFile(first))
      val firstBytes = Files.readAllBytes(first)
      assertFalse(Files.exists(staleDll), "Stale extracted library should be swept on launch")
      assertFalse(Files.exists(staleRun), "Stale run directory should be swept on launch")
      assertTrue(Files.isDirectory(unrelatedDir), "Unrelated directory should not be removed")

      // Java's DeleteOnExitHook deletes in reverse registration order, so the directory must be
      // registered before the file inside it.
      assertEquals(listOf(first.parent, first), firstCleanup)

      val views = FileSystems.getDefault().supportedFileAttributeViews()
      if (views.contains("posix")) {
        val perms = PosixFilePermissions.toString(Files.getPosixFilePermissions(first.parent))
        assertEquals("rwx------", perms)
      } else if (views.contains("acl")) {
        val aclView = Files.getFileAttributeView(first.parent, AclFileAttributeView::class.java)
        val owner = Files.getOwner(first.parent)
        assertTrue(hasOnlyTrustedAclEntries(aclView.acl, owner))
      }

      // A subsequent extraction creates a distinct private directory and sweeps the unlocked prior
      // run directory so stale extractions remain bounded.
      val secondCleanup = mutableListOf<Path>()
      val second =
        Path.of(
          extractLocationPuckLibrary(baseDir = baseDir, registerDeleteOnExit = secondCleanup::add),
        )
      assertNotEquals(first.parent, second.parent)
      assertFalse(Files.exists(first.parent), "Unlocked prior run directory should be swept")
      assertTrue(Files.isRegularFile(second))
      assertContentEquals(firstBytes, Files.readAllBytes(second))
      assertEquals(listOf(second.parent, second), secondCleanup)
    } finally {
      root.toFile().deleteRecursively()
    }
  }

  @Test
  fun extraction_rejects_parent_granting_access_to_other_principals() {
    val views = FileSystems.getDefault().supportedFileAttributeViews()
    val root = createPrivateTestRoot()
    val sharedParent = root.resolve("shared")
    try {
      Files.createDirectories(sharedParent)
      if (views.contains("posix")) {
        Files.setPosixFilePermissions(sharedParent, PosixFilePermissions.fromString("rwxrwxrwx"))
      } else if (views.contains("acl")) {
        val aclView = Files.getFileAttributeView(sharedParent, AclFileAttributeView::class.java)
        val users =
          FileSystems.getDefault()
            .userPrincipalLookupService
            .lookupPrincipalByName("BUILTIN\\Users")
        val inheritedUsersEntry =
          AclEntry.newBuilder()
            .setType(AclEntryType.ALLOW)
            .setPrincipal(users)
            .setPermissions(AclEntryPermission.READ_DATA, AclEntryPermission.WRITE_DATA)
            .setFlags(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT)
            .build()
        aclView.acl = aclView.acl + inheritedUsersEntry
      } else {
        return
      }
      val targetBaseDir =
        if (views.contains("posix")) sharedParent else sharedParent.resolve("child")
      assertFailsWith<IllegalStateException> {
        extractLocationPuckLibrary(baseDir = targetBaseDir)
      }
    } finally {
      root.toFile().deleteRecursively()
    }
  }

  @Test
  fun acl_trust_check_accepts_owner_and_windows_system_but_rejects_inherited_other_principals() {
    val owner = UserPrincipal { "DOMAIN\\alice" }
    val system = UserPrincipal { "NT AUTHORITY\\SYSTEM" }
    val admins = UserPrincipal { "BUILTIN\\Administrators" }
    val users = UserPrincipal { "BUILTIN\\Users" }
    val everyone = UserPrincipal { "Everyone" }

    val ownerEntry = ownerOnlyAclEntries(owner).single()
    val systemEntry =
      AclEntry.newBuilder()
        .setType(AclEntryType.ALLOW)
        .setPrincipal(system)
        .setPermissions(AclEntryPermission.entries.toSet())
        .build()
    val adminsEntry =
      AclEntry.newBuilder()
        .setType(AclEntryType.ALLOW)
        .setPrincipal(admins)
        .setPermissions(AclEntryPermission.entries.toSet())
        .build()
    val inheritedUsersEntry =
      AclEntry.newBuilder()
        .setType(AclEntryType.ALLOW)
        .setPrincipal(users)
        .setPermissions(AclEntryPermission.WRITE_DATA, AclEntryPermission.READ_DATA)
        .build()
    val inheritedEveryoneEntry =
      AclEntry.newBuilder()
        .setType(AclEntryType.ALLOW)
        .setPrincipal(everyone)
        .setPermissions(AclEntryPermission.READ_DATA)
        .build()

    assertTrue(hasOnlyTrustedAclEntries(listOf(ownerEntry), owner))
    assertTrue(hasOnlyTrustedAclEntries(listOf(ownerEntry, systemEntry, adminsEntry), owner))
    assertFalse(
      hasOnlyTrustedAclEntries(listOf(ownerEntry, inheritedUsersEntry), owner),
      "Inherited access for BUILTIN\\Users must be rejected",
    )
    assertFalse(
      hasOnlyTrustedAclEntries(listOf(ownerEntry, inheritedEveryoneEntry), owner),
      "Inherited access for Everyone must be rejected",
    )
    assertFalse(
      hasOnlyTrustedAclEntries(listOf(systemEntry), owner),
      "ACL without owner allow entry must be rejected",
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
