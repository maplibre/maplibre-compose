package org.maplibre.compose.map.internal

import kotlinx.io.files.Path
import kotlinx.io.files.SystemPathSeparator

/**
 * Resolves [path] to one absolute lexical form, so that two spellings of the same location compare
 * equal. A path with no file behind it normalizes like any other.
 *
 * `SystemFileSystem.resolve` answers the same question against the filesystem, and fails when the
 * path names nothing, so it cannot serve a cache database that this call is about to create. For
 * the same reason this collapses `.` and `..` without asking the filesystem, and so does not follow
 * symlinks.
 */
internal fun normalizeCachePath(path: Path): Path {
  val (root, names) = absoluteCachePathSegments(path)
  val normalized = ArrayList<String>(names.size)
  for (name in names) {
    when (name) {
      "",
      "." -> Unit
      ".." -> normalized.removeLastOrNull()
      else -> normalized.add(name)
    }
  }
  return Path(
    buildString {
      append(root)
      for (name in normalized) {
        if (!endsWith(SystemPathSeparator)) append(SystemPathSeparator)
        append(name)
      }
    },
  )
}

/**
 * The filesystem root of [path] and the names below it, in order, after resolving a relative [path]
 * against the process's current directory. The names keep any `.` and `..`.
 */
internal expect fun absoluteCachePathSegments(path: Path): Pair<String, List<String>>
