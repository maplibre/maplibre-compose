@file:OptIn(org.maplibre.compose.ExperimentalMaplibreComposeApi::class)

package org.maplibre.compose.map.internal.desktop.bridge

import androidx.compose.ui.graphics.drawscope.DrawScope
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout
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
        MacosObjcInterop.waitForSharedEvent(sync.handle.toLong(), sync.value.toLong())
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
      texture = MacosObjcInterop.retain(frame.texture),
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
    MacosObjcInterop.release(texture.texture)
  }

  override fun onContextReplaced(textures: List<MetalTextureTarget>) {
    presenter.closeAll()
    textures.forEach { MacosObjcInterop.release(it.texture) }
  }

  override fun onCloseSlots(textures: List<MetalTextureTarget>) {
    presentationHost.runOnGpuThread {
      presenter.closeAll()
      textures.forEach { MacosObjcInterop.release(it.texture) }
    }
  }
}

private object MacosObjcInterop {
  private const val SharedEventWaitTimeoutMs = 10_000L

  private val linker = Linker.nativeLinker()
  private val libobjc = SymbolLookup.libraryLookup("/usr/lib/libobjc.A.dylib", Arena.global())
  private val retainHandle =
    linker.downcallHandle(
      libobjc.find("objc_retain").orElseThrow(),
      FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS),
    )
  private val releaseHandle =
    linker.downcallHandle(
      libobjc.find("objc_release").orElseThrow(),
      FunctionDescriptor.ofVoid(ValueLayout.ADDRESS),
    )
  private val selRegisterNameHandle =
    linker.downcallHandle(
      libobjc.find("sel_registerName").orElseThrow(),
      FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS),
    )
  private val waitUntilSignaledValueSelector: MemorySegment =
    Arena.ofConfined().use { arena ->
      selRegisterNameHandle.invokeExact(
        arena.allocateFrom("waitUntilSignaledValue:timeoutMS:"),
      ) as MemorySegment
    }
  private val waitUntilSignaledHandle =
    linker.downcallHandle(
      libobjc.find("objc_msgSend").orElseThrow(),
      FunctionDescriptor.of(
        ValueLayout.JAVA_BYTE,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_LONG,
        ValueLayout.JAVA_LONG,
      ),
    )

  fun retain(pointer: NativePointer): NativePointer {
    if (pointer.isNull) return NativePointer.NULL_POINTER
    val retained =
      retainHandle.invokeExact(MemorySegment.ofAddress(pointer.address)) as MemorySegment
    return NativePointer.ofAddress(retained.address())
  }

  fun release(pointer: NativePointer) {
    if (pointer.isNull) return
    releaseHandle.invokeExact(MemorySegment.ofAddress(pointer.address))
  }

  fun waitForSharedEvent(eventAddress: Long, value: Long) {
    require(eventAddress != 0L) { "Metal shared event pointer must not be null" }
    val signaled =
      waitUntilSignaledHandle.invokeExact(
        MemorySegment.ofAddress(eventAddress),
        waitUntilSignaledValueSelector,
        value,
        SharedEventWaitTimeoutMs,
      ) as Byte
    check(signaled != 0.toByte()) {
      "Timed out waiting for Metal shared event value $value after ${SharedEventWaitTimeoutMs}ms"
    }
  }
}
