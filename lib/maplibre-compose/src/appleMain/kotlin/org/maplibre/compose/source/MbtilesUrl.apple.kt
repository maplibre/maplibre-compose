package org.maplibre.compose.source

import org.maplibre.compose.internal.redactUrl
import platform.Foundation.NSURL

/** Bundle resources are files on disk on iOS, so a `file:` URI needs no copy. */
internal actual suspend fun localMbtilesPath(uri: String): String {
  val url = requireNotNull(NSURL.URLWithString(uri)) { "${redactUrl(uri)} is not a URL" }
  require(url.scheme.equals("file", ignoreCase = true) && url.host.isNullOrEmpty()) {
    "MapLibre reads MBTiles from a local file: URI, not ${redactUrl(uri)}"
  }
  return requireNotNull(url.path) { "${redactUrl(uri)} has no path" }
}
