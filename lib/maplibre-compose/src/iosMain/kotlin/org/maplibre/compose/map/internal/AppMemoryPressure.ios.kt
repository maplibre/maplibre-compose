package org.maplibre.compose.map.internal

import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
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
        center.addObserverForName(name, null, NSOperationQueue.mainQueue) { _ -> onPressure() }
      }
  return AutoCloseable { observers.forEach(center::removeObserver) }
}
