package org.maplibre.compose.gradle.internal

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CrateTest {
  @Test
  fun library_name_prefers_the_lib_table_over_the_package_name() {
    val manifest =
      """
      [package]
      name = "example-map-plugin" # the package
      version = "0.1.0"

      [lib]
      name = "example_layers"

      [dependencies]
      name = "not-a-crate-name"
      """
        .trimIndent()
    assertEquals("example_layers", crateLibraryName(manifest))
  }

  @Test
  fun library_name_falls_back_to_the_package_name_with_underscores() {
    assertEquals("example_map_plugin", crateLibraryName("[package]\nname = 'example-map-plugin'\n"))
    assertNull(crateLibraryName("[workspace]\nmembers = []\n"))
  }

  @Test
  fun crate_type_for_schema_requires_rlib_when_set_explicitly() {
    assertNull(crateTypeForSchemaProblem("[lib]\nname = \"example\"\n", "plugin"))
    assertNull(
      crateTypeForSchemaProblem(
        "[lib]\nname = \"example\"\ncrate-type = [\"cdylib\", \"rlib\"]\n",
        "plugin",
      ),
    )
    val problem =
      crateTypeForSchemaProblem(
        "[lib]\nname = \"example\"\ncrate-type = [\"cdylib\", \"staticlib\"]\n",
        "plugin",
      )
    assertNotNull(problem)
    assertTrue("rlib" in problem, problem)
  }

  @Test
  fun property_name_is_pascal_case_and_ends_in_plugin() {
    assertEquals("ExampleLayersPlugin", defaultPropertyName("example_layers"))
    assertEquals("ExampleMapPlugin", defaultPropertyName("example_map_plugin"))
  }

  @Test
  fun cargo_lock_lookup_prefers_enclosing_workspace_root_over_stale_member_lockfile() {
    val root = Files.createTempDirectory("cargo-workspace-test").toFile()
    try {
      val member = root.resolve("crates/plugin").apply { mkdirs() }
      member.resolve("Cargo.toml").writeText("[package]\nname = \"plugin\"\n")
      root.resolve("Cargo.toml").writeText("[workspace]\nmembers = [\"crates/plugin\"]\n")
      val workspaceLock = root.resolve("Cargo.lock").apply { writeText("version = 4\n") }

      assertEquals(workspaceLock.canonicalFile, findCargoLockFile(member)?.canonicalFile)

      // Even if a stale Cargo.lock exists in the member directory, Cargo uses the workspace root's.
      member.resolve("Cargo.lock").writeText("version = 4\n")
      assertEquals(workspaceLock.canonicalFile, findCargoLockFile(member)?.canonicalFile)

      // A crate declaring its own [workspace] uses its own lockfile.
      member.resolve("Cargo.toml").writeText("[package]\nname = \"plugin\"\n\n[workspace]\n")
      assertEquals(
        member.resolve("Cargo.lock").canonicalFile,
        findCargoLockFile(member)?.canonicalFile,
      )
    } finally {
      root.deleteRecursively()
    }
  }

  @Test
  fun lock_file_at_the_expected_revision_passes() {
    assertNull(mlnRsRevisionProblem(lockFile(Expected, Expected), Expected, "plugin"))
  }

  @Test
  fun lock_file_without_mln_rs_git_packages_passes() {
    val lock =
      """
      [[package]]
      name = "serde"
      version = "1.0.0"
      source = "registry+https://github.com/rust-lang/crates.io-index"

      [[package]]
      name = "mln-rs-plugin"
      version = "0.0.26"
      """
        .trimIndent()
    assertNull(mlnRsRevisionProblem(lock, Expected, "plugin"))
  }

  @Test
  fun lock_file_at_another_revision_names_the_packages_and_the_fix() {
    val other = "0123456789abcdef0123456789abcdef01234567"
    val problem = mlnRsRevisionProblem(lockFile(Expected, other), Expected, "app/plugin")
    assertNotNull(problem)
    assertTrue("$other (mln-rs-plugin-c)" in problem, problem)
    assertTrue("rev = \"$Expected\"" in problem, problem)
    assertTrue("app/plugin/Cargo.lock" in problem, problem)
  }

  private fun lockFile(pluginRevision: String, pluginCRevision: String): String =
    """
    version = 4

    [[package]]
    name = "mln-rs-plugin"
    version = "0.0.26"
    source = "git+https://github.com/maplibre/mln-rs?rev=$pluginRevision#$pluginRevision"

    [[package]]
    name = "mln-rs-plugin-c"
    version = "0.0.26"
    source = "git+https://github.com/maplibre/mln-rs?rev=$pluginCRevision#$pluginCRevision"
    dependencies = [
     "mln-rs-plugin",
    ]
    """
      .trimIndent()

  private companion object {
    const val Expected = "ed7821d6aedd9a5d7c55effb317f0b1966f77991"
  }
}
