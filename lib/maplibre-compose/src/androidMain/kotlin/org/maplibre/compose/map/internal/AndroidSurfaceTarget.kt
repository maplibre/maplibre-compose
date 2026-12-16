package org.maplibre.compose.map.internal

import android.view.Surface
import org.maplibre.nativeffi.Completion
import org.maplibre.nativeffi.GpuDeviceHandle
import org.maplibre.nativeffi.GpuDeviceOptions
import org.maplibre.nativeffi.MapHandle
import org.maplibre.nativeffi.RenderAttachOptions
import org.maplibre.nativeffi.attachAndroidSurface
import org.maplibre.nativeffi.setAndroidSurfaceTarget

/**
 * An Android [Surface] that MapLibre presents to. Each map holds its own window reference and uses
 * either its own EGL context or the Vulkan device shared by Android maps.
 */
internal data class AndroidSurfaceTarget(
  val surface: Surface,
  override val backend: MapRenderBackend,
  override val extent: MapExtent,
  override val generation: Long,
) : PlatformWindowTarget {
  // One runtime carries both backends, so the device picks the one the map renders with.
  override fun acquireDevice(): DeviceLease<GpuDeviceHandle> = AndroidMapDevice(backend).acquire()

  override fun attach(
    map: MapHandle,
    extent: MapExtent,
    device: GpuDeviceHandle?,
    options: RenderAttachOptions,
  ): Completion<Unit> = map.attachAndroidSurface(surface, extent.toLogicalSize(), device, options)

  override fun replaceTarget(map: MapHandle, extent: MapExtent): Completion<*> =
    map.setAndroidSurfaceTarget(surface, extent.toLogicalSize())
}

/** Acquires either the shared Android Vulkan device or a dedicated OpenGL ES device. */
internal data class AndroidMapDevice(private val backend: MapRenderBackend) : ExportedRingDevice {
  override fun acquire(): DeviceLease<GpuDeviceHandle> =
    if (backend == MapRenderBackend.Vulkan) VulkanDevice.acquire()
    else DeviceLease(GpuDeviceHandle.create(GpuDeviceOptions(backend = backend.ffi)))
}

private val VulkanDevice = SharedVulkanDevice {
  GpuDeviceHandle.create(GpuDeviceOptions(backend = MapRenderBackend.Vulkan.ffi))
}

/** Thread-safe shared Vulkan device lease across Android map sessions. */
internal class SharedVulkanDevice<T : AutoCloseable>(private val create: () -> T) {
  private class Entry<T>(val handle: T, var users: Int = 0)

  private var current: Entry<T>? = null

  fun acquire(): DeviceLease<T> =
    synchronized(this) {
      val entry = current ?: Entry(create()).also { current = it }
      entry.users++
      DeviceLease(entry.handle) { lost ->
        val shouldClose =
          synchronized(this) {
            entry.users--
            // Another session may report the same loss after a replacement is already in use.
            if (current === entry && (lost || entry.users == 0)) current = null
            entry.users == 0
          }
        if (shouldClose) entry.handle.close()
      }
    }
}
