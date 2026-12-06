package org.maplibre.compose.map.internal

import java.io.File
import kotlinx.io.files.Path

/** Walks [File.getParentFile] up to the root, which keeps platform roots such as `C:\` intact. */
internal actual fun absoluteCachePathSegments(path: Path): Pair<String, List<String>> {
  val names = ArrayList<String>()
  var current = File(path.toString()).absoluteFile
  var parent = current.parentFile
  while (parent != null) {
    names.add(current.name)
    current = parent
    parent = current.parentFile
  }
  names.reverse()
  return current.path to names
}
