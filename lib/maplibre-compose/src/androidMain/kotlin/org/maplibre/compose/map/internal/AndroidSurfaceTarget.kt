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
 * An Android [Surface] that MapLibre presents to. The map creates the EGL or Vulkan context and
 * keeps its own reference to the surface's window.
 */
internal data class AndroidSurfaceTarget(
  val surface: Surface,
  override val backend: MapRenderBackend,
  override val extent: MapExtent,
  override val generation: Long,
) : PlatformWindowTarget {
  // One runtime carries both backends, so the device picks the one the map renders with.
  override fun createDevice(): GpuDeviceHandle =
    GpuDeviceHandle.create(GpuDeviceOptions(backend = backend.ffi))

  override fun attach(
    map: MapHandle,
    extent: MapExtent,
    device: GpuDeviceHandle?,
    options: RenderAttachOptions,
  ): Completion<Unit> = map.attachAndroidSurface(surface, extent.toLogicalSize(), device, options)

  override fun replaceTarget(map: MapHandle, extent: MapExtent): Completion<*> =
    map.setAndroidSurfaceTarget(surface, extent.toLogicalSize())
}
