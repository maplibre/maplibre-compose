@file:OptIn(org.maplibre.compose.ExperimentalMaplibreComposeApi::class)

package org.maplibre.compose.map.internal.desktop.bridge

import androidx.compose.ui.graphics.drawscope.DrawScope
import org.lwjgl.opengl.GL11.GL_TEXTURE_2D
import org.maplibre.compose.map.AngleD3D11PresentationHost
import org.maplibre.compose.map.DesktopOpenGlGpuContext
import org.maplibre.compose.map.internal.ComposeRenderBackend
import org.maplibre.compose.map.internal.MapDestination
import org.maplibre.compose.map.internal.MapExtent
import org.maplibre.compose.map.internal.MapFrame
import org.maplibre.compose.map.internal.MapFrameAcquisition
import org.maplibre.compose.map.internal.MapRenderBackend
import org.maplibre.compose.map.internal.MapRenderTarget
import org.maplibre.compose.map.internal.OpenGlTextureTarget
import org.maplibre.compose.map.internal.RenderBackendPair
import org.maplibre.compose.map.internal.TextureRingTarget

/**
 * Bridges MapLibre's Vulkan or OpenGL rendering into Compose's ANGLE/GLES context on Windows.
 *
 * MapLibre draws into a D3D11 texture created on ANGLE's device. The producer imports the NT
 * handle; Compose samples the same texture via `EGL_ANGLE_d3d_texture_client_buffer`.
 */
internal class WindowsAngleMapHost(
  presentationHost: AngleD3D11PresentationHost,
  producer: MapRenderBackend = MapRenderBackend.Vulkan,
) :
  SharedTextureMapHost<DesktopOpenGlGpuContext, WindowsAngleMapHost.WindowsOpenGlSharedRing>(
    presentationHost,
    RenderBackendPair(producer, ComposeRenderBackend.OpenGl),
    "maplibre-windows-vulkan-gl-renderer",
  ) {
  private val presenter = SkiaTexturePresenter(OpenGlTextureWrapper.Angle, producer.surfaceOrigin)
  private val adapterChange =
    DeviceChangeRecovery<Long>("ANGLE moved to another graphics adapter; rebuilding the map bridge")
  private var vulkan: VulkanDevice? = null
  private var wgl: WindowsWglContext? = null
  private var producerAdapterLuid = 0L

  override fun acquireFrame(extent: MapExtent): MapFrameAcquisition =
    withPreparedContext {
      if (textures.current?.extent != extent) recreateTexture(extent)
      MapFrameAcquisition.Acquired(
        MapFrame(
          target =
            requireNotNull(textures.current) { "Windows OpenGL texture is not initialized" }
              .target(textures.generation),
        ),
      )
    } ?: MapFrameAcquisition.NotReady

  override fun present(
    scope: DrawScope,
    context: DesktopOpenGlGpuContext,
    texture: WindowsOpenGlSharedRing,
    slot: Int,
    generation: Long,
    destination: MapDestination,
  ): Boolean {
    val imported = texture.slots[slot].imported
    // Context replacement abandons GL names. Presenting texture 0 builds an
    // incomplete FBO; the next acquireFrame reallocates in the new context.
    if (imported.textureName == 0) return false
    return presenter.draw(
      scope,
      context.skiaContext,
      imported.target(generation),
      destination,
      frameCompletion,
    )
  }

  override fun release(texture: WindowsOpenGlSharedRing) {
    texture.close()
  }

  override fun contextReplaced() {
    presenter.abandonAll()
    textures.retireCurrent()
    textures.all.forEach(WindowsOpenGlSharedRing::abandonImported)
  }

  override fun closeTextures() {
    val closing = textures.removeAll()
    val closedWithContext = runCatching {
      checkNotNull(
        presentationHost.withContext {
          closing.forEach(WindowsOpenGlSharedRing::closeImported)
          presenter.closeAll()
        },
      )
    }
      .isSuccess
    if (!closedWithContext) {
      presenter.abandonAll()
      closing.forEach(WindowsOpenGlSharedRing::abandonImported)
    }
    closing.forEach {
      val _ = runCatching(it::closeInterop)
    }
  }

  override fun closeProducers() {
    val closing = vulkan
    vulkan = null
    producerAdapterLuid = 0L
    closing?.close()
    wgl?.close()
    wgl = null
  }

  private fun recreateTexture(extent: MapExtent) {
    if (extent.isEmpty) {
      textures.releaseAll()
      textures.replaceCurrent(null)
      return
    }

    val angleDevice = AngleEgl.angleD3d11Device()
    val adapterLuid = WindowsD3D11Interop.adapterLuidOf(angleDevice)
    check(adapterLuid != 0L) {
      "ANGLE's ID3D11Device has no DXGI adapter LUID; cannot pick a matching producer device"
    }
    val producerLuid = producerAdapterLuid.takeIf { vulkan != null || wgl != null }
    if (adapterChange.changed(producerLuid, adapterLuid)) {
      textures.releaseAll()
      rendererThread.run(::closeProducers)
    }
    val slots = ArrayList<WindowsOpenGlSharedTexture>(SharedTextureRingSize)
    try {
      repeat(SharedTextureRingSize) { slots += createSlot(angleDevice, adapterLuid, extent) }
    } catch (error: RuntimeException) {
      runCatching { slots.closeEach(WindowsOpenGlSharedTexture::close) }
        .exceptionOrNull()
        ?.let(error::addSuppressed)
      throw error
    }
    textures.replaceCurrent(WindowsOpenGlSharedRing(extent, slots))
  }

  /** Allocates one texture of a ring on ANGLE's device and imports it for the producer. */
  private fun createSlot(
    angleDevice: Long,
    adapterLuid: Long,
    extent: MapExtent,
  ): WindowsOpenGlSharedTexture {
    val d3d11 = WindowsD3D11Interop.createSharedTextureOnDevice(angleDevice, extent)
    try {
      val exported = rendererThread.run {
        val imported =
          if (producer == MapRenderBackend.OpenGl) {
            val context = wgl ?: WindowsWglContext.create().also { wgl = it }
            context.importTexture(d3d11.sharedHandle, extent, "ANGLE", adapterLuid, d3d11 = true)
          } else {
            val context = vulkan ?: VulkanDevice.forAdapter(adapterLuid).also { vulkan = it }
            context.importD3D11Texture(d3d11.sharedHandle, extent)
          }
        producerAdapterLuid = adapterLuid
        imported
      }
      try {
        val imported = WindowsOpenGlImportedTexture.bindAngle(d3d11.texture, extent)
        return WindowsOpenGlSharedTexture(extent, d3d11, exported, imported)
      } catch (error: RuntimeException) {
        rendererThread.run { exported.close() }
        throw error
      }
    } catch (error: RuntimeException) {
      d3d11.close()
      throw error
    }
  }

  /** The textures of one ring, of one [extent]. */
  internal inner class WindowsOpenGlSharedRing(
    val extent: MapExtent,
    val slots: List<WindowsOpenGlSharedTexture>,
  ) : AutoCloseable {
    fun target(generation: Long): MapRenderTarget =
      TextureRingTarget(slots.map { it.exported.target(generation) })

    override fun close() = slots.closeEach(WindowsOpenGlSharedTexture::close)

    fun closeImported() = slots.closeEach(WindowsOpenGlSharedTexture::closeImported)

    fun abandonImported() = slots.forEach(WindowsOpenGlSharedTexture::abandonImported)

    fun closeInterop() = slots.closeEach(WindowsOpenGlSharedTexture::closeInterop)
  }

  internal inner class WindowsOpenGlSharedTexture(
    val extent: MapExtent,
    val d3d11: WindowsD3D11SharedTexture,
    val exported: ImportedMapTexture,
    val imported: WindowsOpenGlImportedTexture,
  ) : AutoCloseable {
    private var interopClosed = false

    override fun close() {
      try {
        closeImported()
      } finally {
        closeInterop()
      }
    }

    fun closeImported() {
      presenter.forget(imported.textureName.toLong())
      imported.close()
    }

    fun abandonImported() {
      imported.abandon()
    }

    fun closeInterop() {
      if (interopClosed) return
      interopClosed = true
      try {
        rendererThread.run { exported.close() }
      } finally {
        d3d11.close()
      }
    }
  }
}

/** Compose's GL texture: ANGLE's pbuffer wrapping the same D3D11 allocation. */
internal class WindowsOpenGlImportedTexture
private constructor(private val extent: MapExtent, private var binding: AngleBoundD3dTexture?) :
  AutoCloseable {
  val textureName: Int
    get() = binding?.textureName ?: 0

  fun target(generation: Long): OpenGlTextureTarget =
    OpenGlTextureTarget(
      context = ComposeOpenGlContext,
      textureName = textureName,
      textureTarget = GL_TEXTURE_2D,
      makeContextCurrent = {},
      extent = extent,
      generation = generation,
    )

  override fun close() {
    val closing = binding ?: return
    binding = null
    closing.close()
  }

  fun abandon() {
    binding = null
  }

  companion object {
    fun bindAngle(d3dTexture: Long, extent: MapExtent): WindowsOpenGlImportedTexture {
      check(AngleGl.isUsable()) { "Compose's ANGLE context has no usable GLES entry points" }
      return WindowsOpenGlImportedTexture(extent, AngleEgl.bindD3dTexture(d3dTexture))
    }
  }
}
