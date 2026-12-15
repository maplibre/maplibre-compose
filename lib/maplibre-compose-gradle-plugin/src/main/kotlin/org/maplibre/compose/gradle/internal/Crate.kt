package org.maplibre.compose.gradle.internal

/**
 * The library name Cargo gives the crate with this `Cargo.toml`: the `name` of its `[lib]` table,
 * or else its package name with `-` replaced by `_`. Null when the manifest names neither.
 */
internal fun crateLibraryName(cargoToml: String): String? =
  tableName(cargoToml, "lib") ?: cratePackageName(cargoToml)?.replace('-', '_')

/** The package name in this `Cargo.toml`, or null when it has no `[package]` table. */
internal fun cratePackageName(cargoToml: String): String? = tableName(cargoToml, "package")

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

/** A package in `Cargo.lock` that comes from the mln-rs Git repository. */
internal data class MlnRsPackage(val name: String, val revision: String)

/** The packages that this `Cargo.lock` takes from the mln-rs Git repository. */
internal fun mlnRsPackages(cargoLock: String): List<MlnRsPackage> {
  val packages = mutableListOf<MlnRsPackage>()
  var name: String? = null
  for (rawLine in cargoLock.lineSequence()) {
    val line = rawLine.trim()
    if (line == "[[package]]") {
      name = null
      continue
    }
    NameAssignment.matchEntire(line)?.let { name = it.groupValues[1] }
    val revision = MlnRsSource.matchEntire(line)?.groupValues?.get(1) ?: continue
    packages += MlnRsPackage(name ?: "?", revision)
  }
  return packages
}

private val MlnRsSource =
  Regex(
    """source\s*=\s*"git\+https://github\.com/maplibre/mln-rs(?:\.git)?/?(?:\?[^#"]*)?#([0-9a-f]+)"""",
  )

/**
 * Describes how this `Cargo.lock` differs from [expectedRevision], or null when every mln-rs
 * package it takes from Git is at that revision. A lock file with no mln-rs Git packages, such as
 * one that uses a local checkout, passes.
 */
internal fun mlnRsRevisionProblem(
  cargoLock: String,
  expectedRevision: String,
  crateDirectory: String,
): String? {
  val wrong = mlnRsPackages(cargoLock).filter { it.revision != expectedRevision }
  if (wrong.isEmpty()) return null
  val found =
    wrong.groupBy({ it.revision }, { it.name }).entries.joinToString("; ") { (revision, names) ->
      "$revision (${names.sorted().joinToString()})"
    }
  return "$crateDirectory/Cargo.lock builds mln-rs at revision $found, but this version of " +
    "MapLibre Compose runs revision $expectedRevision. A plugin built against another " +
    "revision can fail to load. In Cargo.toml, set rev = \"$expectedRevision\" on each " +
    "mln-rs dependency, then run `cargo update` in $crateDirectory. To build anyway, set " +
    "checkMlnRsRevision = false in mapPlugin { }."
}
