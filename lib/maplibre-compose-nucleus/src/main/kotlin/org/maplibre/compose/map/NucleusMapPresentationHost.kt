package org.maplibre.compose.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import dev.nucleusframework.window.tao.LocalTaoWindow
import dev.nucleusframework.window.tao.TaoGpuRenderContext
import dev.nucleusframework.window.tao.TaoMetalRenderContext
import dev.nucleusframework.window.tao.TaoOpenGlRenderContext
import dev.nucleusframework.window.tao.TaoWindow
import dev.nucleusframework.window.tao.XdgForeignExport
import dev.nucleusframework.window.tao.rememberTaoGpuRenderContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.maplibre.compose.ExperimentalMaplibreComposeApi
import org.maplibre.compose.location.XdgPortalWindow
import org.maplibre.nativeffi.NativePointer

/**
 * Remembers a [DesktopMapPresentationHost] for the enclosing Nucleus window, or `null` while the
 * window has no GPU context.
 *
 * Pass the result to [ProvideDesktopMapPresentationHost]. On Linux, the host also gives XDG portals
 * the window as the parent of system dialogs, such as the location permission prompt.
 *
 * Nucleus replaces its render context when it rebuilds a surface's graphics stack; this function
 * returns a new host when that happens so maps recreate their GPU resources without retaining stale
 * native handles.
 *
 * @throws IllegalStateException if called outside a Nucleus window, or if the window uses an
 *   unsupported GPU render context.
 * @see ProvideDesktopMapPresentationHost
 * @see rememberDesktopAwtMapPresentationHost
 */
@ExperimentalMaplibreComposeApi
@Composable
public fun rememberNucleusMapPresentationHost(): DesktopMapPresentationHost? {
  val window =
    checkNotNull(LocalTaoWindow.current) {
      "rememberNucleusMapPresentationHost must be called inside a Nucleus window."
    }
  val renderContext = rememberTaoGpuRenderContext() ?: return null
  return remember(renderContext, window) {
    nucleusMapPresentationHost(
      renderContext = renderContext,
      xdgPortalWindow = { window.toXdgPortalWindow() },
    )
  }
}

@OptIn(ExperimentalMaplibreComposeApi::class)
internal fun nucleusMapPresentationHost(
  renderContext: TaoGpuRenderContext,
  xdgPortalWindow: () -> XdgPortalWindow? = { null },
  isWindows: Boolean = IsWindows,
): DesktopMapPresentationHost {
  val runOnGpuThread: (Runnable) -> Unit = { action ->
    renderContext.runOnGpuThread { action.run() }
  }
  return when (renderContext) {
    is TaoMetalRenderContext ->
      DesktopMapPresentationHost.macosMetal(
        description = MetalDescription,
        gpuContext = renderContext.metalGpuContext(),
        runOnGpuThread = runOnGpuThread,
      )
    is TaoOpenGlRenderContext if isWindows ->
      DesktopMapPresentationHost.windowsAngle(
        description = OpenGlDescription,
        gpuContext = renderContext.openGlGpuContext(),
        runOnGpuThread = runOnGpuThread,
      )
    is TaoOpenGlRenderContext ->
      DesktopMapPresentationHost.linuxOpenGl(
        description = OpenGlDescription,
        gpuContext = renderContext.openGlGpuContext(),
        runOnGpuThread = runOnGpuThread,
        xdgPortalWindow = xdgPortalWindow,
      )
    // Tao has a private intermediate type; public callers receive the two leaves above.
    else -> error("Unsupported Nucleus GPU context: ${renderContext::class.simpleName}")
  }
}

@OptIn(ExperimentalMaplibreComposeApi::class)
private fun TaoMetalRenderContext.metalGpuContext(): () -> DesktopMetalGpuContext = {
  DesktopMetalGpuContext(skiaContext, NativePointer.ofAddress(metalDevicePtr))
}

@OptIn(ExperimentalMaplibreComposeApi::class)
private fun TaoOpenGlRenderContext.openGlGpuContext(): () -> DesktopOpenGlGpuContext = {
  DesktopOpenGlGpuContext(
    skiaContext = skiaContext,
    // Tao restores the previous context and invalidates Skia's GL cache after the action.
    withContextCurrent = { action -> withContextCurrent { action.run() } },
  )
}

internal interface ForeignHandleExport : AutoCloseable {
  val handle: String
}

private class TaoForeignHandleExport(private val export: XdgForeignExport) : ForeignHandleExport {
  override val handle: String
    get() = export.handle

  override fun close() = export.close()
}

internal class NucleusWaylandPortalWindow(
  private val owner: Any,
  private val exportHandle: () -> ForeignHandleExport?,
) : XdgPortalWindow.Wayland {
  override suspend fun <T> withXdgForeignHandle(action: suspend (String?) -> T): T {
    var export: ForeignHandleExport? = null
    return try {
      withContext(Dispatchers.IO) { export = exportHandle() }
      action(export?.handle)
    } finally {
      export?.let { active -> withContext(NonCancellable + Dispatchers.IO) { active.close() } }
    }
  }

  override fun equals(other: Any?): Boolean =
    other is NucleusWaylandPortalWindow && owner === other.owner

  override fun hashCode(): Int = System.identityHashCode(owner)
}

internal fun resolveXdgPortalWindow(
  owner: Any,
  isWayland: Boolean,
  x11WindowId: () -> Long?,
  exportWaylandHandle: () -> ForeignHandleExport?,
): XdgPortalWindow? =
  if (isWayland) {
    NucleusWaylandPortalWindow(owner, exportWaylandHandle)
  } else {
    x11WindowId()?.takeIf { it > 0L }?.let(XdgPortalWindow::X11)
  }

private fun TaoWindow.toXdgPortalWindow(): XdgPortalWindow? =
  resolveXdgPortalWindow(
    owner = this,
    isWayland = isNativeWaylandSurface,
    x11WindowId = { x11WindowId },
    exportWaylandHandle = { exportXdgForeignHandle()?.let(::TaoForeignHandleExport) },
  )

private const val MetalDescription = "the Nucleus Metal host"
private const val OpenGlDescription = "the Nucleus OpenGL host"

private val IsWindows =
  System.getProperty("os.name").orEmpty().contains("windows", ignoreCase = true)
