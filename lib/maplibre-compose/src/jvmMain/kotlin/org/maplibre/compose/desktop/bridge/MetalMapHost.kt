@file:OptIn(org.maplibre.compose.util.ExperimentalMaplibreComposeApi::class)

package org.maplibre.compose.desktop.bridge

import androidx.compose.ui.graphics.drawscope.DrawScope
import java.util.concurrent.ConcurrentLinkedQueue
import org.maplibre.compose.desktop.MetalComposeGpuContext
import org.maplibre.compose.desktop.MetalPresentationHost
import org.maplibre.compose.map.MapExtent
import org.maplibre.compose.mlnffi.ComposeRenderBackend
import org.maplibre.compose.mlnffi.MapRenderBackend
import org.maplibre.compose.mlnffi.MetalTextureTarget
import org.maplibre.compose.mlnffi.MlnFfiHostException
import org.maplibre.compose.mlnffi.MlnFfiMapDestination
import org.maplibre.compose.mlnffi.MlnFfiMapFrame
import org.maplibre.compose.mlnffi.MlnFfiMapFrameAcquisition
import org.maplibre.compose.mlnffi.NativeHandle
import org.maplibre.compose.mlnffi.RenderBackendPair
import org.maplibre.compose.mlnffi.TextureOrigin
import org.maplibre.compose.mlnffi.TextureRingTarget

/** MapLibre renders with Metal into a ring of textures that Compose draws with Metal. */
internal class MetalMapHost(presentationHost: MetalPresentationHost) :
  SharedTextureMapHost<MetalComposeGpuContext, TextureRingTarget>(
    presentationHost,
    RenderBackendPair(MapRenderBackend.Metal, ComposeRenderBackend.Metal),
    "maplibre-metal-host-renderer",
  ) {
  private val presenter = SkiaTexturePresenter(MetalTextureWrapper)

  /** `MTLTexture`s from [release], waiting for the GPU thread to drop their Skia wrappers. */
  private val pendingMetalDisposals = ConcurrentLinkedQueue<Long>()
  private val deviceChange =
    DeviceChangeRecovery<NativeHandle>("Compose changed Metal devices; recreating the map renderer")
  private var device = NativeHandle(0)

  override fun acquireFrame(extent: MapExtent): MlnFfiMapFrameAcquisition =
    withPreparedContext { context ->
      if (deviceChange.changed(device.takeUnless { it.isNull }, context.device)) {
        // Recovery closes the FFI session before we release its borrowed device and images.
        textures.releaseAll()
      }
      device = context.device
      val previous = textures.current
      if (previous == null || previous.extent != extent) {
        val nextGeneration = textures.generation + 1
        textures.replaceCurrent(rendererThread.run { allocate(extent, nextGeneration) })
      }
      MlnFfiMapFrameAcquisition.Acquired(MlnFfiMapFrame(checkNotNull(textures.current)))
    } ?: MlnFfiMapFrameAcquisition.NotReady

  private fun allocate(extent: MapExtent, generation: Long): TextureRingTarget {
    val textures = ArrayList<NativeHandle>(SharedTextureRingSize)
    try {
      repeat(SharedTextureRingSize) {
        textures +=
          NativeHandle(
            MetalTexture.create(device.address, 0, extent.physicalWidth, extent.physicalHeight),
          )
      }
    } catch (error: Throwable) {
      textures.forEach { MetalTexture.dispose(it.address) }
      throw error
    }
    return TextureRingTarget(
      textures.map { texture ->
        MetalTextureTarget(
          device,
          texture,
          MetalTexture.pixelFormat(texture.address),
          TextureOrigin.TopLeft,
          extent,
          generation,
        )
      },
    )
  }

  override fun <R> onRendererThread(action: () -> R): R = ObjectiveC.runInAutoreleasePool(action)

  override fun present(
    scope: DrawScope,
    context: MetalComposeGpuContext,
    texture: TextureRingTarget,
    slot: Int,
    generation: Long,
    destination: MlnFfiMapDestination,
  ): Boolean {
    disposePendingMetalTextures(keepAlive = texture.metalTextures().mapTo(HashSet()) { it.address })
    return presenter.draw(
      scope,
      context.skiaContext,
      texture.slots[slot] as MetalTextureTarget,
      destination,
      frameCompletion,
    )
  }

  /** Hands a ring back once nothing will render into it again. Safe from any thread. */
  override fun release(texture: TextureRingTarget) {
    for (metalTexture in texture.metalTextures()) {
      if (!metalTexture.isNull) pendingMetalDisposals.add(metalTexture.address)
    }
  }

  private fun TextureRingTarget.metalTextures() = slots.map { (it as MetalTextureTarget).texture }

  /**
   * Frees pending textures, except those of the ring the caller is about to draw: a ring handed
   * back inside `acquireFrame` can be presented again in the same frame, and freeing it early makes
   * `BackendRenderTarget.makeMetal` `CFRetain` a released `MTLTexture` and trap. Runs with the
   * host's exclusive GPU access.
   */
  private fun disposePendingMetalTextures(keepAlive: Set<Long>) {
    if (pendingMetalDisposals.isEmpty()) return
    val deferred = mutableListOf<Long>()
    while (true) {
      val address = pendingMetalDisposals.poll() ?: break
      if (address in keepAlive) {
        deferred += address
        continue
      }
      // Order matters: Skia holds a surface wrapping this texture, so that has to go first.
      presenter.forget(address)
      MetalTexture.dispose(address)
    }
    pendingMetalDisposals.addAll(deferred)
  }

  override fun contextReplaced() {
    presenter.closeAll()
    textures.retireCurrent()
  }

  override fun closeTextures() {
    textures.releaseAll()
    presentationHost.runOnGpuThread {
      disposePendingMetalTextures(keepAlive = emptySet())
      presenter.closeAll()
    }
  }

  override fun closeProducers() = Unit
}

/**
 * The `MTLTexture` MapLibre renders into. Every entry point opens an autorelease pool, since these
 * run on threads that have none of their own.
 */
internal object MetalTexture {
  private const val MTLTextureType2D = 2L
  private const val MTLPixelFormatBGRA8Unorm = 80L
  private const val MTLTextureUsageShaderRead = 1L
  private const val MTLTextureUsageRenderTarget = 4L
  private const val MTLStorageModePrivate = 2L

  /**
   * Allocates a texture of [width] by [height] physical pixels, reusing [oldTexture] if it already
   * has that size. The returned address is owned by the caller unless it is [oldTexture].
   */
  fun create(device: Long, oldTexture: Long, width: Int, height: Int): Long =
    ObjectiveC.autoreleasePool().use {
      if (oldTexture != 0L) {
        val oldWidth = ObjectiveC.sendLong(oldTexture, "width")
        val oldHeight = ObjectiveC.sendLong(oldTexture, "height")
        if (oldWidth == width.toLong() && oldHeight == height.toLong()) {
          return oldTexture
        }
      }

      val descriptor = ObjectiveC.allocInit("MTLTextureDescriptor")
      try {
        ObjectiveC.sendVoid(descriptor, "setTextureType:", MTLTextureType2D)
        ObjectiveC.sendVoid(descriptor, "setPixelFormat:", MTLPixelFormatBGRA8Unorm)
        ObjectiveC.sendVoid(descriptor, "setWidth:", width.toLong())
        ObjectiveC.sendVoid(descriptor, "setHeight:", height.toLong())
        ObjectiveC.sendVoid(
          descriptor,
          "setUsage:",
          MTLTextureUsageShaderRead or MTLTextureUsageRenderTarget,
        )
        ObjectiveC.sendVoid(descriptor, "setStorageMode:", MTLStorageModePrivate)
        val texture = ObjectiveC.sendPointer(device, "newTextureWithDescriptor:", descriptor)
        if (texture == 0L) {
          throw MlnFfiHostException("Metal texture allocation returned null")
        }
        texture
      } finally {
        ObjectiveC.release(descriptor)
      }
    }

  fun dispose(texture: Long) {
    ObjectiveC.autoreleasePool().use { ObjectiveC.release(texture) }
  }

  fun pixelFormat(texture: Long): Long =
    ObjectiveC.autoreleasePool().use {
      if (texture == 0L) 0L else ObjectiveC.sendLong(texture, "pixelFormat")
    }
}
