package org.maplibre.compose.mlnffi

import kotlinx.io.files.Path
import platform.Foundation.NSFileManager

internal actual fun absoluteMlnFfiPathSegments(path: Path): Pair<String, List<String>> {
  val raw = path.toString()
  val absolute =
    if (raw.startsWith("/")) raw
    else NSFileManager.defaultManager.currentDirectoryPath.trimEnd('/') + "/" + raw
  return "/" to absolute.split('/')
}
