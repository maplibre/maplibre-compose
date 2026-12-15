package org.maplibre.compose.gradle.internal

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
  fun property_name_is_pascal_case_and_ends_in_plugin() {
    assertEquals("ExampleLayersPlugin", defaultPropertyName("example_layers"))
    assertEquals("ExampleMapPlugin", defaultPropertyName("example_map_plugin"))
  }

  @Test
  fun metadata_at_the_expected_revision_passes() {
    assertNull(mlnRsRevisionProblem(metadataJson(Expected, Expected), Expected, "app/plugin"))
  }

  @Test
  fun metadata_without_mln_rs_git_packages_passes() {
    val metadata =
      """
      {
        "workspace_root": "/repo",
        "packages": [
          {"name": "serde", "source": "registry+https://github.com/rust-lang/crates.io-index"},
          {"name": "mln-rs-plugin", "source": null}
        ]
      }
      """
        .trimIndent()
    assertNull(mlnRsRevisionProblem(metadata, Expected, "app/plugin"))
  }

  @Test
  fun metadata_at_another_revision_names_the_packages_workspace_lockfile_and_fix() {
    val other = "0123456789abcdef0123456789abcdef01234567"
    val problem = mlnRsRevisionProblem(metadataJson(Expected, other), Expected, "app/plugin")
    assertNotNull(problem)
    assertTrue("$other (mln-rs-plugin-c)" in problem, problem)
    assertTrue("rev = \"$Expected\"" in problem, problem)
    assertTrue("/repo/Cargo.lock" in problem, problem)
    assertTrue("`cargo update` in app/plugin" in problem, problem)
  }

  private fun metadataJson(pluginRevision: String, pluginCRevision: String): String =
    """
    {
      "workspace_root": "/repo",
      "packages": [
        {
          "name": "mln-rs-plugin",
          "source": "git+https://github.com/maplibre/mln-rs?rev=$pluginRevision#$pluginRevision"
        },
        {
          "name": "mln-rs-plugin-c",
          "source": "git+https://github.com/maplibre/mln-rs?rev=$pluginCRevision#$pluginCRevision"
        }
      ]
    }
    """
      .trimIndent()

  private companion object {
    const val Expected = "ed7821d6aedd9a5d7c55effb317f0b1966f77991"
  }
}
