@file:OptIn(org.maplibre.compose.ExperimentalMaplibreComposeApi::class)

package org.maplibre.compose.map.internal.desktop.bridge

import androidx.compose.ui.graphics.drawscope.DrawScope
import org.jetbrains.skia.SurfaceOrigin
import org.maplibre.compose.map.DesktopMetalGpuContext
import org.maplibre.compose.map.MetalPresentationHost
import org.maplibre.compose.map.internal.ComposeRenderBackend
import org.maplibre.compose.map.internal.ExportedRingDevice
import org.maplibre.compose.map.internal.MapDestination
import org.maplibre.compose.map.internal.MapExtent
import org.maplibre.compose.map.internal.MapRenderBackend
import org.maplibre.compose.map.internal.MetalTextureTarget
import org.maplibre.compose.map.internal.RenderBackendPair
import org.maplibre.nativeffi.AcquiredFrameTexture
import org.maplibre.nativeffi.AcquiredFrameTextureKind
import org.maplibre.nativeffi.GpuDeviceDescriptor
import org.maplibre.nativeffi.GpuExportKindFlag
import org.maplibre.nativeffi.GpuSync
import org.maplibre.nativeffi.GpuSyncKind
import org.maplibre.nativeffi.GpuSyncKindFlag
import org.maplibre.nativeffi.MetalDeviceDescriptor
import org.maplibre.nativeffi.NativePointer

/** MapLibre renders with Metal into an FFI-managed IOSurface ring that Compose draws with Metal. */
internal class MetalMapHost(presentationHost: MetalPresentationHost) :
  ExportedRingMapHost<DesktopMetalGpuContext, MetalTextureTarget>(
    presentationHost = presentationHost,
    backends = RenderBackendPair(MapRenderBackend.Metal, ComposeRenderBackend.Metal),
    exportKinds = GpuExportKindFlag.IO_SURFACE,
    textureKind = AcquiredFrameTextureKind.METAL,
    rendererThreadName = "maplibre-metal-host-renderer",
  ) {
  private val presenter = SkiaTexturePresenter(MetalTextureWrapper, SurfaceOrigin.TOP_LEFT)
  private val deviceChange =
    DeviceChangeRecovery<NativePointer>(
      "Compose changed Metal devices; recreating the map renderer",
    )
  private var device = NativePointer.NULL_POINTER

  override val producerSyncKinds: GpuSyncKindFlag
    get() = GpuSyncKindFlag.METAL_SHARED_EVENT or GpuSyncKindFlag.CPU_COMPLETE

  override fun awaitProducerSync(sync: GpuSync) {
    when (sync.kind) {
      GpuSyncKind.CPU_COMPLETE -> Unit
      GpuSyncKind.METAL_SHARED_EVENT ->
        ObjectiveC.waitForSharedEvent(sync.handle.toLong(), sync.value.toLong())
      else -> super.awaitProducerSync(sync)
    }
  }

  override fun resolveDevice(context: DesktopMetalGpuContext): ExportedRingDevice {
    if (deviceChange.changed(device.takeUnless { it.isNull }, context.device)) {
      clearSlots()
    }
    device = context.device
    return ExportedRingDevice.Wrapped(
      GpuDeviceDescriptor.Metal(
        MetalDeviceDescriptor(
          device = context.device,
          commandQueue = NativePointer.NULL_POINTER,
        ),
      ),
      backend = producer,
    )
  }

  override fun frameNativeKey(texture: AcquiredFrameTexture): Long =
    (texture as AcquiredFrameTexture.Metal).value.texture.address

  override fun importFrame(
    context: DesktopMetalGpuContext,
    texture: AcquiredFrameTexture,
    extent: MapExtent,
  ): MetalTextureTarget {
    val frame = (texture as AcquiredFrameTexture.Metal).value
    return MetalTextureTarget(
      device = context.device,
      texture = ObjectiveC.retain(frame.texture),
      extent = extent,
      generation = 0L,
    )
  }

  override fun present(
    scope: DrawScope,
    context: DesktopMetalGpuContext,
    texture: MetalTextureTarget,
    destination: MapDestination,
  ): Boolean = presenter.draw(scope, context.skiaContext, texture, destination, frameCompletion)

  override fun releaseSlot(texture: MetalTextureTarget) {
    presenter.forget(texture.texture.address)
    ObjectiveC.release(texture.texture)
  }

  override fun onContextReplaced(textures: List<MetalTextureTarget>) {
    presenter.closeAll()
    textures.forEach { ObjectiveC.release(it.texture) }
  }

  override fun onCloseSlots(textures: List<MetalTextureTarget>) {
    presentationHost.runOnGpuThread {
      presenter.closeAll()
      textures.forEach { ObjectiveC.release(it.texture) }
    }
  }
}
