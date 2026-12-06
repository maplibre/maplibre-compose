package org.maplibre.compose.network.internal

import java.net.URI
import org.maplibre.compose.map.internal.AndroidEnginePlatform

private const val AssetPrefix = "/android_asset/"

internal actual suspend fun readPlatformResourceBytes(url: String): ByteArray =
  readResourceOrClassify {
    val uri = URI(url)
    val path = uri.path
    if (uri.scheme == "file" && path?.startsWith(AssetPrefix) == true) {
      val assetPath = path.removePrefix(AssetPrefix)
      AndroidEnginePlatform.applicationContext.assets.open(assetPath).use { it.readBytes() }
    } else {
      uri.readUrlBytes()
    }
  }
