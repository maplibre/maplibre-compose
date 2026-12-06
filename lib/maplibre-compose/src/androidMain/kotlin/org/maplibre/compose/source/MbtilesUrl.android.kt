package org.maplibre.compose.source

import android.net.Uri
import java.io.File
import org.maplibre.compose.internal.redactUrl
import org.maplibre.compose.map.internal.AndroidEnginePlatform
import org.maplibre.compose.source.internal.copyPackagedFile

private const val AssetPrefix = "/android_asset/"

internal actual suspend fun localMbtilesPath(uri: String): String {
  val parsed = Uri.parse(uri)
  require(parsed.scheme.equals("file", ignoreCase = true) && parsed.authority.isNullOrEmpty()) {
    "MapLibre reads MBTiles from a local file: URI, not ${redactUrl(uri)}"
  }
  val path = requireNotNull(parsed.path) { "${redactUrl(uri)} has no path" }
  if (!path.startsWith(AssetPrefix)) return File(path).absolutePath
  val context = AndroidEnginePlatform.applicationContext
  val assetPath = path.removePrefix(AssetPrefix)
  return copyPackagedFile(
      uri = uri,
      directory = File(context.cacheDir, "maplibre-compose/mbtiles"),
      open = { context.assets.open(assetPath) },
    )
    .absolutePath
}
