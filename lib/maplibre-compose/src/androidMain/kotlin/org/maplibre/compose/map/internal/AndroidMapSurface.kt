package org.maplibre.compose.map.internal

import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.foundation.AndroidEmbeddedExternalSurface
import androidx.compose.foundation.AndroidExternalSurface
import androidx.compose.foundation.AndroidExternalSurfaceZOrder
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.maplibre.compose.logging.internal.MapLog
import org.maplibre.compose.map.AndroidRenderMode
import org.maplibre.compose.map.RenderBackend
import org.maplibre.nativeffi.GpuDeviceHandle
import org.maplibre.nativeffi.MaplibreException
import org.maplibre.nativeffi.RenderBackend as FfiRenderBackend
import org.maplibre.nativeffi.Status
import org.maplibre.nativeffi.supportsAndroidSurfaceBuffer

/** The bridges an Android surface can present. */
private val AndroidMapBridges: List<RenderBackendPair> =
  listOf(MapRenderBackend.Vulkan, MapRenderBackend.OpenGl).map {
    RenderBackendPair(it, ComposeRenderBackend.OpenGl)
  }

// A presentation needs its backend before it can attach a surface. Ask the runtime once per
// process, keeping only the choice so Vulkan sharing and per-map EGL contexts stay independent.
private val nativeDefault = lazy {
  try {
    GpuDeviceHandle.create().use { it.getCapabilities().backend }
  } catch (error: MaplibreException) {
    MapLog.w(error) { "Could not create the default Android GPU device, trying OpenGL ES" }
    FfiRenderBackend.OPEN_GL
  }
}

internal fun selectAndroidRenderBackend(
  runtimeBackends: Set<MapRenderBackend>,
  requested: RenderBackend?,
  hasVulkan11: Boolean = deviceHasVulkan11(),
  defaultBackend: () -> FfiRenderBackend = { nativeDefault.value },
): AndroidBackendSelection {
  if (
    requested == null &&
      hasVulkan11 &&
      MapRenderBackend.Vulkan in runtimeBackends &&
      MapRenderBackend.OpenGl in runtimeBackends
  ) {
    return if (defaultBackend() == FfiRenderBackend.OPEN_GL) {
      AndroidBackendSelection(MapRenderBackend.OpenGl)
    } else {
      AndroidBackendSelection(MapRenderBackend.Vulkan, canFallBack = true)
    }
  }
  val selection =
    selectRenderBackend(
      runtimeBackends =
        if (requested == null && !hasVulkan11) runtimeBackends - MapRenderBackend.Vulkan
        else runtimeBackends,
      hostBridges = AndroidMapBridges,
      requested = requested,
      hostDescription = "the Android surface host",
    )
  return AndroidBackendSelection(selection.bridge.producer, selection.diagnostic)
}

/** All Android maps using the default backend observe this for the life of the process. */
internal var androidVulkanFailed by mutableStateOf(false)

internal data class AndroidBackendSelection(
  val backend: MapRenderBackend,
  val diagnostic: String? = null,
  private val canFallBack: Boolean = false,
) {
  /** Called on main after the controller exhausted recovery and released its surface. */
  fun fallBackAfterLoss(error: Throwable): Boolean {
    if (!canFallBack || error !is RecoverableFrameException || error.status != Status.TARGET_LOST) {
      return false
    }
    // Another map on the same device may already have triggered the switch.
    if (!androidVulkanFailed) {
      androidVulkanFailed = true
      MapLog.w(error) {
        "Vulkan recovery failed. Switching Android maps using the default backend to OpenGL ES"
      }
    }
    return true
  }
}

@Composable
internal fun rememberAndroidRenderBackend(
  runtimeBackends: Set<MapRenderBackend>,
  requested: RenderBackend?,
): AndroidBackendSelection? {
  val choice = if (requested == null && androidVulkanFailed) RenderBackend.OpenGl else requested
  val hasVulkan11 = remember { deviceHasVulkan11() }
  if (choice == null && hasVulkan11 && !nativeDefault.isInitialized()) {
    var selection by remember(runtimeBackends) { mutableStateOf<AndroidBackendSelection?>(null) }
    LaunchedEffect(runtimeBackends) {
      selection =
        withContext(Dispatchers.Default) {
          selectAndroidRenderBackend(runtimeBackends, null, hasVulkan11)
        }
    }
    return selection
  }
  return remember(runtimeBackends, choice) {
    selectAndroidRenderBackend(runtimeBackends, choice, hasVulkan11)
  }
}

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
 */
@Composable
internal fun AndroidMapSurface(
  renderer: MapRenderer,
  selection: AndroidBackendSelection,
  renderMode: AndroidRenderMode,
  modifier: Modifier = Modifier,
  maximumFps: Int? = null,
  preferredFps: Float? = null,
  presentWindow: Boolean = true,
  hasActiveOverlays: () -> Boolean = { true },
) {
  var useFallback by remember(renderer, selection) { mutableStateOf(false) }
  if (
    selection.diagnostic == null &&
      renderMode == AndroidRenderMode.Surface &&
      Build.VERSION.SDK_INT >= 34 &&
      !useFallback &&
      LocalView.current.isHardwareAccelerated &&
      supportsAndroidSurfaceBuffer()
  ) {
    AndroidSurfaceControlSurface(
      renderer = renderer,
      selection = selection,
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
      selection = selection,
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
  selection: AndroidBackendSelection,
  renderMode: AndroidRenderMode,
  maximumFps: Int?,
  preferredFps: Float?,
  presentWindow: Boolean,
  modifier: Modifier = Modifier,
) {
  val density = LocalDensity.current.density.toDouble()
  val controller =
    remember(renderer, selection) {
      AndroidSurfaceController(renderer, selection, maximumFps)
    }

  SideEffect {
    controller.setMaximumFps(maximumFps)
    if (renderMode == AndroidRenderMode.Surface) controller.setPreferredFps(preferredFps)
  }

  ObserveLifecycleStarted(controller, controller::setActive)

  DisposableEffect(controller) { onDispose { controller.close() } }

  val unavailable = selection.diagnostic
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
