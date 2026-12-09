package org.maplibre.compose.map.internal

import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSSelectorFromString
import platform.Foundation.valueForKey
import platform.QuartzCore.CALayer
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplicationWillResignActiveNotification
import platform.UIKit.UIScene
import platform.UIKit.UISceneActivationStateForegroundActive
import platform.UIKit.UISceneDidActivateNotification
import platform.UIKit.UISceneWillDeactivateNotification
import platform.UIKit.UIView
import platform.UIKit.UIWindow

/**
 * iOS rejects GPU work from an app in the background, so a map stops when its scene is about to
 * become inactive, which comes before the background, and starts again once the scene is active. A
 * map in a window without a scene, or whose layer has no view, follows the app's activation.
 */
internal actual fun observeSceneActivity(
  target: () -> Any?,
  onChange: (active: Boolean) -> Unit,
): SceneActivity? = UiKitSceneActivity(target, onChange)

private class UiKitSceneActivity(
  private val target: () -> Any?,
  private val onChange: (active: Boolean) -> Unit,
) : SceneActivity {
  private val center = NSNotificationCenter.defaultCenter
  /** The app's activation, as its notifications report it, for a target without a scene. */
  private var appActive = true
  private val observers =
    listOf(
      observe(UISceneWillDeactivateNotification) { sceneChanged(it, active = false) },
      observe(UISceneDidActivateNotification) { sceneChanged(it, active = true) },
      observe(UIApplicationWillResignActiveNotification) { appChanged(active = false) },
      observe(UIApplicationDidBecomeActiveNotification) { appChanged(active = true) },
    )

  override fun isActive(target: Any): Boolean {
    val scene = sceneOf(target) ?: return appActive
    return scene.activationState == UISceneActivationStateForegroundActive
  }

  override fun close() = observers.forEach(center::removeObserver)

  private fun sceneChanged(scene: Any?, active: Boolean) {
    val current = target() ?: return
    if (scene != null && sceneOf(current) == scene) onChange(active)
  }

  private fun appChanged(active: Boolean) {
    appActive = active
    val current = target() ?: return
    if (sceneOf(current) == null) onChange(active)
  }

  // A null queue runs the block before the notification's poster continues.
  private fun observe(name: String?, block: (scene: Any?) -> Unit) =
    center.addObserverForName(name, null, null) { notification -> block(notification?.`object`) }
}

private val TemplateApplicationScene = NSSelectorFromString("templateApplicationScene")

/** The scene that shows [target], a `UIView` or a layer whose delegate is one. */
private fun sceneOf(target: Any): UIScene? {
  val view = target as? UIView ?: (target as? CALayer)?.delegate as? UIView ?: return null
  val window = view.window ?: return null
  return window.windowScene ?: carPlayScene(window)
}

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
