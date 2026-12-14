package org.maplibre.compose.map.internal

import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSSelectorFromString
import platform.Foundation.valueForKey
import platform.QuartzCore.CAMetalLayer
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationState
import platform.UIKit.UIApplicationWillResignActiveNotification
import platform.UIKit.UIScene
import platform.UIKit.UISceneActivationState
import platform.UIKit.UISceneActivationStateForegroundActive
import platform.UIKit.UISceneActivationStateForegroundInactive
import platform.UIKit.UISceneDidActivateNotification
import platform.UIKit.UISceneDidEnterBackgroundNotification
import platform.UIKit.UISceneWillDeactivateNotification
import platform.UIKit.UIView
import platform.UIKit.UIWindow

internal actual fun observeSceneActivity(
  layer: CAMetalLayer,
  onChange: (active: Boolean) -> Unit,
): AutoCloseable? {
  val window = (layer.delegate as? UIView)?.window
  val scene = window?.let { it.windowScene ?: carPlayScene(it) }
  val center = NSNotificationCenter.defaultCenter
  // A null queue releases the render target before UIKit finishes deactivating the scene.
  fun observe(sceneName: String?, appName: String?, active: Boolean) =
    center.addObserverForName(if (scene != null) sceneName else appName, scene, null) {
      onChange(active)
    }
  val observers =
    listOf(
      observe(UISceneWillDeactivateNotification, UIApplicationWillResignActiveNotification, false),
      // A map that attached after deactivation began still stops before the background.
      observe(
        UISceneDidEnterBackgroundNotification,
        UIApplicationDidEnterBackgroundNotification,
        false,
      ),
      observe(UISceneDidActivateNotification, UIApplicationDidBecomeActiveNotification, true),
    )

  onChange(
    if (scene != null) rendersOnAttach(scene.activationState)
    else rendersOnAttach(UIApplication.sharedApplication.applicationState),
  )
  return AutoCloseable { observers.forEach(center::removeObserver) }
}

/**
 * Whether a map may render as it attaches to a scene in [state]. A scene is still inactive while it
 * launches, and waiting for it to activate would hold back the map's first frame. As in MapLibre
 * iOS, only the background stops a map that is just attaching.
 */
internal fun rendersOnAttach(state: UISceneActivationState): Boolean =
  state == UISceneActivationStateForegroundActive ||
    state == UISceneActivationStateForegroundInactive

/** Whether a map without a scene may render as it attaches while the app is in [state]. */
internal fun rendersOnAttach(state: UIApplicationState): Boolean =
  state != UIApplicationState.UIApplicationStateBackground

private val TemplateApplicationScene = NSSelectorFromString("templateApplicationScene")

/**
 * A `CPWindow` has no window scene, but names its CarPlay scene. Looking it up by name keeps the
 * CarPlay framework out of apps that don't use it.
 */
private fun carPlayScene(window: UIWindow): UIScene? =
  if (window.respondsToSelector(TemplateApplicationScene)) {
    window.valueForKey("templateApplicationScene") as? UIScene
  } else {
    null
  }
