package org.maplibre.compose.map.internal

import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSSelectorFromString
import platform.Foundation.valueForKey
import platform.QuartzCore.CAMetalLayer
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplicationState.UIApplicationStateActive
import platform.UIKit.UIApplicationWillResignActiveNotification
import platform.UIKit.UIScene
import platform.UIKit.UISceneActivationStateForegroundActive
import platform.UIKit.UISceneDidActivateNotification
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
  val pause =
    center.addObserverForName(
      if (scene != null) UISceneWillDeactivateNotification
      else UIApplicationWillResignActiveNotification,
      scene,
      null,
    ) {
      onChange(false)
    }
  val resume =
    center.addObserverForName(
      if (scene != null) UISceneDidActivateNotification
      else UIApplicationDidBecomeActiveNotification,
      scene,
      null,
    ) {
      onChange(true)
    }

  // The layer may first attach after the scene has already resigned active.
  onChange(
    if (scene != null) scene.activationState == UISceneActivationStateForegroundActive
    else UIApplication.sharedApplication.applicationState == UIApplicationStateActive,
  )
  return AutoCloseable {
    center.removeObserver(pause)
    center.removeObserver(resume)
  }
}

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
