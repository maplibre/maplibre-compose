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
  val device: AndroidMapDevice,
  override val extent: MapExtent,
  override val generation: Long,
) : PlatformWindowTarget {
  override val backend: MapRenderBackend?
    get() = device.backend

  override fun acquireDevice(): DeviceLease<GpuDeviceHandle> = device.acquire()

  override fun attach(
    map: MapHandle,
    extent: MapExtent,
    device: GpuDeviceHandle?,
    options: RenderAttachOptions,
  ): Completion<Unit> = map.attachAndroidSurface(surface, extent.toLogicalSize(), device, options)

  override fun replaceTarget(map: MapHandle, extent: MapExtent): Completion<*> =
    map.setAndroidSurfaceTarget(surface, extent.toLogicalSize())
}

/** A surface and an exported ring both let the runtime choose when [requested] is null. */
internal class AndroidMapDevice(private val requested: MapRenderBackend?) : ExportedRingDevice {
  @Volatile
  override var backend: MapRenderBackend? = requested
    private set

  override fun acquire(): DeviceLease<GpuDeviceHandle> {
    if (requested == MapRenderBackend.OpenGl) {
      return DeviceLease(GpuDeviceHandle.create(GpuDeviceOptions(backend = requested.ffi)))
    }
    val (actual, lease) = devices.acquire(requested)
    backend = actual
    return lease
  }
}

private val devices = SharedVulkanDevice { requested ->
  val device = GpuDeviceHandle.create(requested?.let { GpuDeviceOptions(backend = it.ffi) })
  try {
    val actual = requested?.ffi ?: device.getCapabilities().backend
    MapRenderBackend.entries.first { it.ffi == actual } to device
  } catch (error: Throwable) {
    device.close()
    throw error
  }
}

/** Share Vulkan across Android maps. Each OpenGL ES map owns its device. */
internal class SharedVulkanDevice<T : AutoCloseable>(
  private val create: (MapRenderBackend?) -> Pair<MapRenderBackend, T>,
) {
  private class Entry<T>(val handle: T, val automatic: Boolean, var users: Int = 0)

  private var current: Entry<T>? = null

  fun acquire(requested: MapRenderBackend?): Pair<MapRenderBackend, DeviceLease<T>> =
    synchronized(this) {
      val automatic = requested == null
      // An explicitly requested Vulkan device says nothing about the GPU's default.
      val existing = current?.takeIf {
        requested == MapRenderBackend.Vulkan || (automatic && it.automatic)
      }
      val entry =
        existing
          ?: run {
            val (actual, device) = create(requested)
            if (actual != MapRenderBackend.Vulkan) return actual to DeviceLease(device)
            Entry(device, automatic).also { current = it }
          }
      entry.users++
      MapRenderBackend.Vulkan to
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
