@file:OptIn(org.maplibre.compose.ExperimentalMaplibreComposeApi::class)

package org.maplibre.compose.map

import org.maplibre.compose.internal.rethrowIfFatal
import org.maplibre.compose.logging.internal.MapLog
import org.maplibre.compose.map.internal.ComposeRenderBackend
import org.maplibre.compose.map.internal.MapHost
import org.maplibre.compose.map.internal.MapHostFactory
import org.maplibre.compose.map.internal.MapHostResult
import org.maplibre.compose.map.internal.MapRenderBackend
import org.maplibre.compose.map.internal.RenderBackendPair
import org.maplibre.compose.map.internal.desktop.bridge.AngleGl
import org.maplibre.compose.map.internal.desktop.bridge.Direct3D12MapHost
import org.maplibre.compose.map.internal.desktop.bridge.LinuxOpenGlMapHost
import org.maplibre.compose.map.internal.desktop.bridge.MetalMapHost
import org.maplibre.compose.map.internal.desktop.bridge.ReadbackMapHost
import org.maplibre.compose.map.internal.desktop.bridge.WindowsAngleMapHost
import org.maplibre.compose.map.internal.desktop.bridge.ensureCapabilities
import org.maplibre.compose.map.internal.desktop.skiko.HostOperatingSystem

/** Window-scoped access; each [create] allocates a separate map-scoped bridge. */
internal abstract class DesktopMapPresentationHostImpl<C : DesktopGpuContext>(
  final override val description: String,
  private val gpuContext: () -> C?,
  private val gpuAccess: (Runnable) -> Unit,
  final override val bridges: List<RenderBackendPair>,
) : DesktopMapPresentationHost, MapHostFactory {
  /** The window that XDG portals use as the parent of system dialogs, read at each use. */
  open val xdgPortalWindow: XdgPortalWindow?
    get() = null

  fun runOnGpuThread(action: Runnable) = gpuAccess(action)

  fun <T> onGpuThread(action: () -> T): T {
    var result: Result<T>? = null
    runOnGpuThread { result = runCatching(action) }
    return checkNotNull(result) { "$description did not run the action it was given" }.getOrThrow()
  }

  /** Reads at each use, under GPU access, so first-frame initialization and replacement work. */
  fun currentContext(): C? = onGpuThread { gpuContext() }

  open fun <T> withContext(action: (C) -> T): T? = onGpuThread {
    val context = gpuContext() ?: return@onGpuThread null
    action(context)
  }

  protected open val supportsReadbackFallback: Boolean
    get() = false

  final override fun create(backends: RenderBackendPair): MapHostResult =
    try {
      if (backends !in bridges) {
        return MapHostResult.Failed("$description cannot bridge $backends")
      }
      val fallback: ((Throwable) -> MapHost)? =
        if (supportsReadbackFallback) {
          { cause ->
            ReadbackMapHost(backends) {
              MapLog.w(cause) {
                "$description cannot share GPU memory with MapLibre (${backends.producer}); " +
                  "copying map frames through system memory instead, which reduces frame rate"
              }
            }
          }
        } else {
          null
        }
      MapHostResult.Created(createMapHost(backends.producer), fallback)
    } catch (error: Throwable) {
      rethrowIfFatal(error)
      MapHostResult.Failed(
        "$description failed to bridge ${backends.producer} into Compose",
        error,
      )
    }

  protected abstract fun createMapHost(producer: MapRenderBackend): MapHost
}

internal class MetalPresentationHost(
  description: String,
  gpuContext: () -> DesktopMetalGpuContext?,
  runOnGpuThread: (Runnable) -> Unit,
) :
  DesktopMapPresentationHostImpl<DesktopMetalGpuContext>(
    description,
    gpuContext,
    runOnGpuThread,
    listOf(RenderBackendPair(MapRenderBackend.Metal, ComposeRenderBackend.Metal)),
  ) {
  override fun createMapHost(producer: MapRenderBackend): MapHost = MetalMapHost(this)
}

internal class Direct3D12PresentationHost(
  description: String,
  gpuContext: () -> DesktopDirect3d12GpuContext?,
  runOnGpuThread: (Runnable) -> Unit,
) :
  DesktopMapPresentationHostImpl<DesktopDirect3d12GpuContext>(
    description,
    gpuContext,
    runOnGpuThread,
    listOf(MapRenderBackend.Vulkan, MapRenderBackend.OpenGl).map {
      RenderBackendPair(it, ComposeRenderBackend.Direct3D12)
    },
  ) {
  override val supportsReadbackFallback: Boolean
    get() = true

  override fun createMapHost(producer: MapRenderBackend): MapHost =
    Direct3D12MapHost(this, producer)
}

internal class OpenGlPresentationHost(
  description: String,
  gpuContext: () -> DesktopOpenGlGpuContext?,
  runOnGpuThread: (Runnable) -> Unit,
  private val portalWindow: () -> XdgPortalWindow? = { null },
) :
  DesktopMapPresentationHostImpl<DesktopOpenGlGpuContext>(
    description,
    gpuContext,
    runOnGpuThread,
    listOf(MapRenderBackend.Vulkan, MapRenderBackend.OpenGl).map {
      RenderBackendPair(it, ComposeRenderBackend.OpenGl)
    },
  ) {
  override val supportsReadbackFallback: Boolean
    get() = true

  override val xdgPortalWindow: XdgPortalWindow?
    get() = portalWindow()

  override fun createMapHost(producer: MapRenderBackend): MapHost =
    LinuxOpenGlMapHost(this, producer)

  override fun <T> withContext(action: (DesktopOpenGlGpuContext) -> T): T? =
    super.withContext { context ->
      context.withCurrent {
        ensureCapabilities()
        action(context)
      }
    }
}

internal class AngleD3D11PresentationHost(
  description: String,
  gpuContext: () -> DesktopOpenGlGpuContext?,
  runOnGpuThread: (Runnable) -> Unit,
) :
  DesktopMapPresentationHostImpl<DesktopOpenGlGpuContext>(
    description,
    gpuContext,
    runOnGpuThread,
    listOf(MapRenderBackend.Vulkan, MapRenderBackend.OpenGl).map {
      RenderBackendPair(it, ComposeRenderBackend.OpenGl)
    },
  ) {
  override val supportsReadbackFallback: Boolean
    get() = true

  override fun createMapHost(producer: MapRenderBackend): MapHost =
    WindowsAngleMapHost(this, producer)

  override fun <T> withContext(action: (DesktopOpenGlGpuContext) -> T): T? =
    super.withContext { context ->
      context.withCurrent {
        check(AngleGl.isUsable()) { "Compose's ANGLE context has no usable GLES entry points" }
        action(context)
      }
    }
}

private fun <T> DesktopOpenGlGpuContext.withCurrent(action: () -> T): T? {
  var result: Result<T>? = null
  withContextCurrent { result = runCatching(action) }
  return result?.getOrThrow()
}

/** Rejects a call to [factory] on an operating system other than [required]. */
internal fun checkOperatingSystem(
  factory: String,
  required: HostOperatingSystem,
  osName: String = System.getProperty("os.name").orEmpty(),
) {
  check(HostOperatingSystem.of(osName) == required) {
    "DesktopMapPresentationHost.$factory requires ${required.displayName}, but this is '$osName'"
  }
}
