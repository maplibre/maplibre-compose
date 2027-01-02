package org.maplibre.compose.gradle.internal

import groovy.json.JsonSlurper
import java.io.File

/**
 * The library name Cargo gives the crate with this `Cargo.toml`: the `name` of its `[lib]` table,
 * or else its package name with `-` replaced by `_`. Null when the manifest names neither.
 */
internal fun crateLibraryName(cargoToml: String): String? =
  tableName(cargoToml, "lib") ?: tableName(cargoToml, "package")?.replace('-', '_')

/** The `name` key of [table] in this `Cargo.toml`. */
private fun tableName(cargoToml: String, table: String): String? {
  var current = ""
  for (rawLine in cargoToml.lineSequence()) {
    val line = rawLine.substringBefore('#').trim()
    if (line.startsWith("[")) {
      current = line.trim('[', ']').trim()
      continue
    }
    if (current != table) continue
    NameAssignment.matchEntire(line)?.let {
      return it.groupValues[1]
    }
  }
  return null
}

private val NameAssignment = Regex("""name\s*=\s*["']([^"']+)["']""")

/** The default name of the generated property: `example_layers` becomes `ExampleLayersPlugin`. */
internal fun defaultPropertyName(libraryName: String): String {
  val pascal =
    libraryName
      .split('_', '-')
      .filter { it.isNotEmpty() }
      .joinToString("") { word ->
        word.replaceFirstChar { it.uppercaseChar() }
      }
  return if (pascal.endsWith("Plugin")) pascal else "${pascal}Plugin"
}

/** A package in `cargo metadata` that comes from the mln-rs Git repository. */
internal data class MlnRsPackage(val name: String, val revision: String)

private val MlnRsSource =
  Regex("""git\+https://github\.com/maplibre/mln-rs(?:\.git)?/?(?:\?[^#]*)?#([0-9a-f]+)""")

/**
 * Describes how the resolved `cargo metadata` packages differ from [expectedRevision], or null when
 * every mln-rs Git package is at that revision. Crates without mln-rs Git packages (such as those
 * using a local path checkout) pass.
 */
internal fun mlnRsRevisionProblem(
  cargoMetadataJson: String,
  expectedRevision: String,
  crateDirectory: String,
): String? {
  val root = JsonSlurper().parseText(cargoMetadataJson) as Map<*, *>
  val workspaceRoot =
    (root["workspace_root"] as? String)?.takeIf { it.isNotBlank() } ?: crateDirectory
  val packages =
    (root["packages"] as? List<*>).orEmpty().mapNotNull { entry ->
      val pkg = entry as? Map<*, *> ?: return@mapNotNull null
      val source = pkg["source"] as? String ?: return@mapNotNull null
      val revision = MlnRsSource.matchEntire(source)?.groupValues?.get(1) ?: return@mapNotNull null
      MlnRsPackage(name = pkg["name"] as? String ?: "?", revision = revision)
    }
  val wrong = packages.filter { it.revision != expectedRevision }
  if (wrong.isEmpty()) return null
  val found =
    wrong.groupBy({ it.revision }, { it.name }).entries.joinToString("; ") { (revision, names) ->
      "$revision (${names.distinct().sorted().joinToString()})"
    }
  return "$workspaceRoot/Cargo.lock builds mln-rs at revision $found, but this version of " +
    "MapLibre Compose runs revision $expectedRevision. A plugin built against another " +
    "revision can fail to load. In Cargo.toml, set rev = \"$expectedRevision\" on each " +
    "mln-rs dependency, then run `cargo update` in $crateDirectory. To build anyway, set " +
    "cargo { checkMlnRsRevision = false } in mapPlugin { }."
}

/** The crate that defines the protocol between a plugin and the map engine. */
internal const val PluginAbiPackage: String = "mln-rs-plugin-abi"

/** The [PluginAbiPackage] source that a plugin crate resolved, and the lockfile that pins it. */
internal class PluginAbiCrate(val directory: String, val lockfile: File)

/** Finds the plugin ABI crate in the output of `cargo metadata`, or null without one. */
internal fun findPluginAbiCrate(cargoMetadataJson: String): PluginAbiCrate? {
  val root = JsonSlurper().parseText(cargoMetadataJson) as Map<*, *>
  val abi =
    (root["packages"] as List<*>).firstOrNull { (it as Map<*, *>)["name"] == PluginAbiPackage }
      as Map<*, *>? ?: return null
  return PluginAbiCrate(
    directory = File(abi["manifest_path"] as String).parent,
    lockfile = File(root["workspace_root"] as String, "Cargo.lock"),
  )
}
