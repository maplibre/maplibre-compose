package org.maplibre.compose.location

import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.AclEntryPermission
import java.nio.file.attribute.AclEntryType
import java.nio.file.attribute.AclFileAttributeView
import java.nio.file.attribute.PosixFilePermissions
import java.nio.file.attribute.UserPrincipal
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class LocationPuckPluginJvmTest {
  @Test
  fun extraction_uses_fresh_private_temp_directory_and_registers_cleanup_in_lifo_order() {
    val firstCleanup = mutableListOf<Path>()
    val secondCleanup = mutableListOf<Path>()
    val first = Path.of(extractLocationPuckLibrary(registerDeleteOnExit = firstCleanup::add))
    val second = Path.of(extractLocationPuckLibrary(registerDeleteOnExit = secondCleanup::add))
    try {
      assertTrue(Files.isRegularFile(first))
      assertTrue(Files.isRegularFile(second))
      assertNotEquals(first.parent, second.parent)
      assertContentEquals(Files.readAllBytes(first), Files.readAllBytes(second))
      // Java's DeleteOnExitHook deletes in reverse registration order, so the directory must be
      // registered before the file inside it.
      assertEquals(listOf(first.parent, first), firstCleanup)
      assertEquals(listOf(second.parent, second), secondCleanup)

      val views = FileSystems.getDefault().supportedFileAttributeViews()
      if (views.contains("posix")) {
        val perms = PosixFilePermissions.toString(Files.getPosixFilePermissions(first.parent))
        assertEquals("rwx------", perms)
      } else if (views.contains("acl")) {
        val aclView = Files.getFileAttributeView(first.parent, AclFileAttributeView::class.java)
        val owner = Files.getOwner(first.parent)
        val acl = aclView.acl
        assertEquals(1, acl.size)
        assertEquals(owner, acl.single().principal())
        assertEquals(AclEntryType.ALLOW, acl.single().type())
      }
    } finally {
      Files.deleteIfExists(first)
      Files.deleteIfExists(first.parent)
      Files.deleteIfExists(second)
      Files.deleteIfExists(second.parent)
    }
  }

  @Test
  fun owner_only_acl_entries_grant_access_only_to_owner() {
    val owner = UserPrincipal { "test-owner" }
    val entries = ownerOnlyAclEntries(owner)
    assertEquals(1, entries.size)
    val entry = entries.single()
    assertEquals(AclEntryType.ALLOW, entry.type())
    assertEquals(owner, entry.principal())
    assertEquals(AclEntryPermission.entries.toSet(), entry.permissions())
  }
}
