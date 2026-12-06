package org.maplibre.compose.map.internal

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import org.maplibre.compose.map.UserAgentProduct
import org.maplibre.compose.map.userAgentOf
import platform.Foundation.NSBundle
import platform.Foundation.NSProcessInfo

/**
 * `com.example.app/1.2 MapLibreCompose iOS/18.6.0`, from the main bundle's identifier and version,
 * on the [system] that the running OS calls itself.
 */
@OptIn(ExperimentalForeignApi::class)
internal fun appleUserAgent(system: String): String {
  val bundle = NSBundle.mainBundle
  val id = bundle.bundleIdentifier ?: NSProcessInfo.processInfo.processName
  val version = bundle.objectForInfoDictionaryKey("CFBundleShortVersionString") as? String
  val os =
    NSProcessInfo.processInfo.operatingSystemVersion.useContents {
      "$majorVersion.$minorVersion.$patchVersion"
    }
  return userAgentOf(listOfNotNull(id, version).joinToString("/"), UserAgentProduct, "$system/$os")
}
