package org.maplibre.compose.nucleus

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import dev.nucleusframework.window.tao.TaoGpuRenderContext
import dev.nucleusframework.window.tao.TaoMetalRenderContext
import dev.nucleusframework.window.tao.TaoOpenGlRenderContext
import dev.nucleusframework.window.tao.rememberTaoGpuRenderContext
import org.maplibre.compose.ExperimentalMaplibreComposeApi
import org.maplibre.compose.map.DesktopMapPresentationHost
import org.maplibre.compose.map.DesktopMetalGpuContext
import org.maplibre.compose.map.DesktopOpenGlGpuContext
import org.maplibre.nativeffi.NativePointer

/** Adapts the current Tao context to the corresponding typed window integration. */
@OptIn(ExperimentalMaplibreComposeApi::class)
private fun taoMapPresentationHost(
  renderContext: TaoGpuRenderContext,
): DesktopMapPresentationHost {
  val runOnGpuThread: (Runnable) -> Unit = { action ->
    renderContext.runOnGpuThread { action.run() }
  }
  return when (renderContext) {
    is TaoMetalRenderContext ->
      DesktopMapPresentationHost.macosMetal(
        description = "the Nucleus Tao Metal host",
        gpuContext = renderContext.metalGpuContext(),
        runOnGpuThread = runOnGpuThread,
      )
    is TaoOpenGlRenderContext if isWindows ->
      DesktopMapPresentationHost.windowsAngle(
        description = OPEN_GL_DESCRIPTION,
        gpuContext = renderContext.openGlGpuContext(),
        runOnGpuThread = runOnGpuThread,
      )
    is TaoOpenGlRenderContext ->
      DesktopMapPresentationHost.linuxOpenGl(
        description = OPEN_GL_DESCRIPTION,
        gpuContext = renderContext.openGlGpuContext(),
        runOnGpuThread = runOnGpuThread,
      )
    // Tao has a private intermediate type; public callers receive the two leaves above.
    else -> error("Unsupported Tao GPU context: ${renderContext::class.simpleName}")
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

private const val OPEN_GL_DESCRIPTION = "the Nucleus Tao OpenGL host"

private val isWindows = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)

/**
 * The [DesktopMapPresentationHost] for the current Nucleus Tao surface, or null until it has a GPU
 * context.
 *
 * Tao replaces the render context when it rebuilds a surface's graphics stack. Keying this host on
 * that context recreates the map bridge without retaining stale native handles.
 */
@Composable
public fun rememberTaoMapPresentationHost(): DesktopMapPresentationHost? {
  val renderContext = rememberTaoGpuRenderContext() ?: return null
  return remember(renderContext) { taoMapPresentationHost(renderContext) }
}
