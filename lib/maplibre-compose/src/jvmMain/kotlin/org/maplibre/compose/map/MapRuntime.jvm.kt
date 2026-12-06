package org.maplibre.compose.map

import kotlinx.io.files.Path
import org.maplibre.compose.map.internal.desktop.desktopCachePath
import org.maplibre.compose.map.internal.desktop.inferredApplicationId

/** `maplibre-cache.db` in a per-user cache directory named after the process main class package. */
internal actual fun defaultCacheFile(): Path =
  Path(desktopCachePath(inferredApplicationId()).toString())

internal actual fun initializeNativePlatform() {}

/**
 * `com.example.app MapLibreCompose macOS/15.0 (aarch64)`, from the package of the process `main`
 * class, or null when there is none.
 */
internal actual fun defaultUserAgent(): String? {
  val id = runCatching { inferredApplicationId() }.getOrNull() ?: return null
  val osName = System.getProperty("os.name").orEmpty()
  val system =
    when {
      osName.startsWith("Mac", ignoreCase = true) -> "macOS"
      osName.startsWith("Windows", ignoreCase = true) -> "Windows"
      else -> osName.substringBefore(' ')
    }
  return userAgentOf(
    id,
    UserAgentProduct,
    "$system/${System.getProperty("os.version")}",
    "(${System.getProperty("os.arch")})",
  )
}
