package org.maplibre.compose.map.internal

import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.foundation.AndroidEmbeddedExternalSurface
import androidx.compose.foundation.AndroidExternalSurface
import androidx.compose.foundation.AndroidExternalSurfaceZOrder
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import org.maplibre.compose.logging.internal.MapLog
import org.maplibre.compose.map.AndroidRenderMode
import org.maplibre.compose.map.RenderBackend
import org.maplibre.nativeffi.supportsAndroidSurfaceBuffer

/** The bridges an Android surface can present, in the order the platform default prefers them. */
internal val AndroidMapBridges: List<RenderBackendPair> =
  listOf(MapRenderBackend.Vulkan, MapRenderBackend.OpenGl).map {
    RenderBackendPair(it, ComposeRenderBackend.OpenGl)
  }

/**
 * Selects the backend an Android map renders with: [requested], or Vulkan before OpenGL ES. Without
 * a request, a device whose Vulkan is older than 1.1, which the runtime's Vulkan backend needs,
 * renders with OpenGL ES.
 */
internal fun selectAndroidRenderBackend(
  runtimeBackends: Set<MapRenderBackend>,
  requested: RenderBackend?,
  hasVulkan11: Boolean = deviceHasVulkan11(),
): RenderBackendSelection =
  selectRenderBackend(
    runtimeBackends =
      if (requested == null && !hasVulkan11) runtimeBackends - MapRenderBackend.Vulkan
      else runtimeBackends,
    hostBridges = AndroidMapBridges,
    requested = requested,
    hostDescription = "the Android surface host",
  )

/** Whether the device has Vulkan 1.1, which Android 9 introduced, or later. */
private fun deviceHasVulkan11(): Boolean =
  Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
    AndroidContextProvider.context.packageManager.hasSystemFeature(
      PackageManager.FEATURE_VULKAN_HARDWARE_VERSION,
      VulkanApiVersion11,
    )

/** `VK_API_VERSION_1_1`. */
private const val VulkanApiVersion11 = 0x401000

/**
 * An Android surface presented through a coordinated [android.view.SurfaceControl] (API 34+) or
 * directly by MapLibre.
 *
 * @param unavailable why [backend] can't render, from [selectAndroidRenderBackend]; the surface
 *   logs it and presents nothing
 */
@Composable
internal fun AndroidMapSurface(
  renderer: MapRenderer,
  backend: MapRenderBackend,
  unavailable: String?,
  renderMode: AndroidRenderMode,
  modifier: Modifier = Modifier,
  maximumFps: Int? = null,
  preferredFps: Float? = null,
  presentWindow: Boolean = true,
  hasActiveOverlays: () -> Boolean = { true },
) {
  var useFallback by remember(renderer, backend) { mutableStateOf(false) }
  if (
    unavailable == null &&
      renderMode == AndroidRenderMode.Surface &&
      Build.VERSION.SDK_INT >= 34 &&
      !useFallback &&
      LocalView.current.isHardwareAccelerated &&
      supportsAndroidSurfaceBuffer()
  ) {
    AndroidSurfaceControlSurface(
      renderer = renderer,
      backend = backend,
      maximumFps = maximumFps,
      preferredFps = preferredFps,
      presentWindow = presentWindow,
      hasActiveOverlays = hasActiveOverlays,
      onFailure = { error ->
        MapLog.w(error) { "Cannot coordinate Android map buffers, using the SurfaceView" }
        useFallback = true
      },
      modifier = modifier,
    )
  } else {
    AndroidDirectSurface(
      renderer = renderer,
      backend = backend,
      unavailable = unavailable,
      renderMode = renderMode,
      maximumFps = maximumFps,
      preferredFps = preferredFps,
      presentWindow = presentWindow,
      modifier = modifier,
    )
  }
}

@Composable
private fun AndroidDirectSurface(
  renderer: MapRenderer,
  backend: MapRenderBackend,
  unavailable: String?,
  renderMode: AndroidRenderMode,
  maximumFps: Int?,
  preferredFps: Float?,
  presentWindow: Boolean,
  modifier: Modifier = Modifier,
) {
  val density = LocalDensity.current.density.toDouble()
  val controller =
    remember(renderer, backend) {
      AndroidSurfaceController(renderer, backend, maximumFps)
    }

  SideEffect {
    controller.setMaximumFps(maximumFps)
    if (renderMode == AndroidRenderMode.Surface) controller.setPreferredFps(preferredFps)
  }

  ObserveLifecycleStarted(controller, controller::setActive)

  DisposableEffect(controller) { onDispose { controller.close() } }

  if (unavailable != null) {
    DisposableEffect(unavailable) {
      MapLog.e { "Android MapLibre Compose cannot present a map\n$unavailable" }
      onDispose {}
    }
    return
  }

  // An empty SurfaceView would punch a black hole; styles load without a surface.
  if (!presentWindow) {
    Box(modifier)
    return
  }

  when (renderMode) {
    AndroidRenderMode.Texture ->
      // Never opaque: before its first swap a TextureView would otherwise fill with black.
      AndroidEmbeddedExternalSurface(modifier = modifier, isOpaque = false) {
        onSurface { surface, width, height ->
          controller.surfaceCreated(surface, width, height, density)
          surface.onChanged { changedWidth, changedHeight ->
            controller.surfaceChanged(changedWidth, changedHeight, density)
          }
          surface.onDestroyed { controller.surfaceDestroyed() }
        }
      }
    AndroidRenderMode.Surface ->
      // Do not reuse a SurfaceView whose callback belongs to a disposed renderer session.
      // https://issuetracker.google.com/issues/554586999
      key(controller) {
        AndroidExternalSurface(
          // Force a traversal for a replacement SurfaceView that would otherwise wait for another
          // window invalidation. https://issuetracker.google.com/issues/554732248
          modifier = modifier.graphicsLayer(),
          // Never opaque: before its first swap the hole would otherwise read as black.
          isOpaque = false,
          // Behind the window, matching MapLibre's MapView: Compose overlays draw on top of the
          // map.
          zOrder = AndroidExternalSurfaceZOrder.Behind,
        ) {
          onSurface { surface, width, height ->
            controller.surfaceCreated(surface, width, height, density)
            surface.onChanged { changedWidth, changedHeight ->
              controller.surfaceChanged(changedWidth, changedHeight, density)
            }
            surface.onDestroyed { controller.surfaceDestroyed() }
          }
        }
      }
  }
}
