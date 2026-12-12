package org.maplibre.compose.map.internal

/**
 * Follows whether the scene that shows a map can use the GPU, on a platform that takes the GPU from
 * an app in the background. Use it on the main thread, and close it to stop observing.
 */
internal interface SceneActivity : AutoCloseable {
  /** Whether the scene that shows [target], a view or a layer, is active now. */
  fun isActive(target: Any): Boolean
}

/**
 * Calls [onChange] with false when the scene that shows [target]'s current view or layer is about
 * to become inactive, and with true once it is active again, until the returned handle closes.
 * [target] returns null while there is nothing to follow. Returns null on a platform that lets an
 * app in the background use the GPU. [onChange] runs on the thread that posted the change, which is
 * the main thread for the platform's own notifications.
 */
internal expect fun observeSceneActivity(
  target: () -> Any?,
  onChange: (active: Boolean) -> Unit,
): SceneActivity?
