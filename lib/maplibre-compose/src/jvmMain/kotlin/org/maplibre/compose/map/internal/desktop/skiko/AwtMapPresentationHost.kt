@file:OptIn(org.maplibre.compose.ExperimentalMaplibreComposeApi::class)

package org.maplibre.compose.map.internal.desktop.skiko

import java.awt.Window
import org.jetbrains.skia.DirectContext
import org.maplibre.compose.location.XdgPortalWindow
import org.maplibre.compose.map.DesktopDirect3d12GpuContext
import org.maplibre.compose.map.DesktopMapPresentationHost
import org.maplibre.compose.map.DesktopMetalGpuContext
import org.maplibre.compose.map.DesktopOpenGlGpuContext
import org.maplibre.compose.map.internal.desktop.skiko.SkikoReflection.getField
import org.maplibre.compose.map.internal.desktop.skiko.SkikoReflection.staticInvoke
import org.maplibre.nativeffi.NativePointer

/** Operating systems the desktop hosts distinguish between. */
internal enum class HostOperatingSystem(val displayName: String) {
  Linux("Linux"),
  Macos("macOS"),
  Windows("Windows"),
  Unsupported("an unsupported operating system");

  companion object {
    fun current(): HostOperatingSystem = of(System.getProperty("os.name").orEmpty())

    fun of(osName: String): HostOperatingSystem {
      val os = osName.lowercase()
      return when {
        os.contains("linux") -> Linux
        os.contains("mac") -> Macos
        os.contains("windows") -> Windows
        else -> Unsupported
      }
    }
  }
}

/**
 * A [DesktopMapPresentationHost] for one AWT-backed Compose Desktop [window].
 *
 * Compose Desktop exposes no supported hook for any of this, so it is read reflectively; all of
 * that is confined to [SkikoReflection] and to the supplied window. An application running its own
 * Compose windowing supplies a different host and needs no reflection at all.
 */
internal class AwtMapPresentationHost(private val window: Window) {

  private val operatingSystem = HostOperatingSystem.current()

  private val description: String
    get() = "an AWT Compose window on ${operatingSystem.name.lowercase()}"

  private fun xdgPortalWindow(): XdgPortalWindow? =
    SkikoReflection.findNativeWindowHandle(window)?.let(XdgPortalWindow::X11)

  val presentationHost: DesktopMapPresentationHost =
    when (operatingSystem) {
      HostOperatingSystem.Macos ->
        DesktopMapPresentationHost.macosMetal(
          "$description using Metal",
          { SkikoReflection.findSkiaLayer(window)?.let(::metalContext) },
          ::runOnGpuThread,
        )
      HostOperatingSystem.Windows ->
        DesktopMapPresentationHost.windowsDirect3d12(
          "$description using Direct3D 12",
          { SkikoReflection.findSkiaLayer(window)?.let(::direct3D12Context) },
          ::runOnGpuThread,
        )
      HostOperatingSystem.Linux ->
        DesktopMapPresentationHost.linuxOpenGl(
          "$description using OpenGL",
          { SkikoReflection.findSkiaLayer(window)?.let(::openGlContext) },
          ::runOnGpuThread,
          ::xdgPortalWindow,
        )
      HostOperatingSystem.Unsupported ->
        error("MapLibre Compose has no desktop GPU bridge for ${System.getProperty("os.name")}.")
    }

  /**
   * Skiko updates pictures on the AWT event thread, then Metal and Direct3D replay them on a render
   * worker. Their render lock keeps shared textures and the Skia context out of both threads at
   * once. Linux replays on the event thread itself.
   */
  private fun runOnGpuThread(action: Runnable) {
    SkikoReflection.onEdt {
      val layer = SkikoReflection.findSkiaLayer(window)
      val renderLock =
        when (operatingSystem) {
          HostOperatingSystem.Macos ->
            layer?.let {
              SkikoReflection.requireRenderLock(it, SkikoReflection.MetalRendererClass)
            }
          HostOperatingSystem.Windows ->
            layer?.let {
              SkikoReflection.requireRenderLock(it, SkikoReflection.Direct3dRendererClass)
            }
          HostOperatingSystem.Linux,
          HostOperatingSystem.Unsupported -> null
        }
      if (renderLock == null) action.run() else synchronized(renderLock) { action.run() }
    }
  }

  private fun metalContext(layer: Any): DesktopMetalGpuContext? {
    val renderer = SkikoReflection.requireRenderer(layer, SkikoReflection.MetalRendererClass)
    val skiaContext = renderer.getField("context") as? DirectContext ?: return null
    val device = SkikoReflection.findMetalDevice(renderer) ?: return null
    return DesktopMetalGpuContext(
      skiaContext = skiaContext,
      device = NativePointer.ofAddress(device),
    )
  }

  private fun direct3D12Context(layer: Any): DesktopDirect3d12GpuContext? {
    val renderer = SkikoReflection.requireRenderer(layer, SkikoReflection.Direct3dRendererClass)
    val skiaContext = renderer.getField("context") as? DirectContext ?: return null
    val device = SkikoReflection.findDirect3DDevice(renderer) ?: return null
    return DesktopDirect3d12GpuContext(
      skiaContext = skiaContext,
      device = NativePointer.ofAddress(device),
    )
  }

  private fun openGlContext(layer: Any): DesktopOpenGlGpuContext? {
    val renderer = SkikoReflection.requireRenderer(layer, SkikoReflection.LinuxOpenGlRendererClass)
    val skiaContext = renderer.getField("glContext") as? DirectContext ?: return null
    return DesktopOpenGlGpuContext(
      skiaContext = skiaContext,
      withContextCurrent = { action -> withOpenGlContextCurrent(layer, renderer, action) },
    )
  }

  /**
   * Makes Compose's GL context current for [action]. Skiko's context lives on the renderer and is
   * made current against a drawing surface that has to stay locked for as long as it is.
   */
  private fun withOpenGlContextCurrent(layer: Any, renderer: Any, action: Runnable) {
    val backedLayer =
      layer.getField("backedLayer")
        ?: error("${SkikoReflection.SkiaLayerClass}.backedLayer was null")
    val context =
      renderer.getField("context") as? Long
        ?: error("${SkikoReflection.LinuxOpenGlRendererClass}.context was null")
    check(context != 0L) { "${SkikoReflection.LinuxOpenGlRendererClass}.context was zero" }

    val surfaceHelpers = Class.forName(SkikoReflection.AwtLinuxDrawingSurfaceHelpersClass)
    val drawingSurface = surfaceHelpers.staticInvoke("lockLinuxDrawingSurface", backedLayer)
    try {
      Class.forName(SkikoReflection.LinuxOpenGlRendererHelpersClass)
        .staticInvoke("access\$makeCurrent", drawingSurface, context)
      action.run()
    } finally {
      surfaceHelpers.staticInvoke("unlockLinuxDrawingSurface", drawingSurface)
    }
  }
}
