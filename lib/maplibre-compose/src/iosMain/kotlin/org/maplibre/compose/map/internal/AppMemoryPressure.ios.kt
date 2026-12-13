package org.maplibre.compose.map.internal

import org.maplibre.compose.map.postAppleMain
import platform.Foundation.NSNotificationCenter
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationDidReceiveMemoryWarningNotification
import platform.UIKit.UIApplicationWillResignActiveNotification

/**
 * A memory warning, and the app leaving the foreground: iOS reclaims memory from background apps
 * first, so an app that frees its caches before then is less likely to be terminated.
 */
internal actual fun observeAppMemoryPressure(onPressure: () -> Unit): AutoCloseable? {
  val center = NSNotificationCenter.defaultCenter
  val observers =
    listOf(
        UIApplicationDidReceiveMemoryWarningNotification,
        UIApplicationWillResignActiveNotification,
        UIApplicationDidEnterBackgroundNotification,
      )
      .map { name ->
        // A layer without a scene releases its target synchronously on resign-active. Let that
        // finish before queuing cleanup on the same renderer, where it waits for the GPU.
        center.addObserverForName(name, null, null) { postAppleMain(onPressure) }
      }
  return AutoCloseable { observers.forEach(center::removeObserver) }
}
