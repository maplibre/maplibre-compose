package org.maplibre.compose.map

import android.os.Build
import kotlinx.io.files.Path
import org.maplibre.compose.map.internal.AndroidEnginePlatform

internal actual fun defaultCacheFile(): Path =
  Path(AndroidEnginePlatform.applicationContext.cacheDir.resolve("maplibre-cache.db").absolutePath)

internal actual fun initializeNativePlatform() {
  AndroidEnginePlatform.initialize()
}

/**
 * `com.example.app/1.2 (12) MapLibreCompose Android/14 (arm64-v8a)`, from the application's
 * package.
 */
internal actual fun defaultUserAgent(): String? {
  val context = AndroidEnginePlatform.applicationContext
  val packageName = context.packageName
  val app = runCatching {
    val info = context.packageManager.getPackageInfo(packageName, 0)
    val code =
      if (Build.VERSION.SDK_INT >= 28) info.longVersionCode
      else @Suppress("DEPRECATION") info.versionCode.toLong()
    listOfNotNull(packageName, info.versionName).joinToString("/") + " ($code)"
  }
    .getOrDefault(packageName)
  return userAgentOf(
    app,
    UserAgentProduct,
    "Android/${Build.VERSION.RELEASE}",
    Build.SUPPORTED_ABIS.firstOrNull()?.let { "($it)" },
  )
}
