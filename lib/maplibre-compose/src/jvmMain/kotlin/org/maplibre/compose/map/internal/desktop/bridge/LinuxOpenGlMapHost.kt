@file:OptIn(org.maplibre.compose.ExperimentalMaplibreComposeApi::class)

package org.maplibre.compose.map.internal.desktop.bridge

import androidx.compose.ui.graphics.drawscope.DrawScope
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.ValueLayout
import org.jetbrains.skia.SurfaceOrigin
import org.lwjgl.opengl.EXTMemoryObject.GL_DEVICE_UUID_EXT
import org.lwjgl.opengl.EXTMemoryObject.GL_NUM_DEVICE_UUIDS_EXT
import org.lwjgl.opengl.EXTMemoryObject.GL_UUID_SIZE_EXT
import org.lwjgl.opengl.EXTMemoryObject.glGetUnsignedBytei_vEXT
import org.lwjgl.opengl.EXTMemoryObjectFD.GL_HANDLE_TYPE_OPAQUE_FD_EXT
import org.lwjgl.opengl.EXTMemoryObjectFD.glImportMemoryFdEXT
import org.lwjgl.opengl.GL11.GL_NO_ERROR
import org.lwjgl.opengl.GL11.GL_TEXTURE_2D
import org.lwjgl.opengl.GL11.glFinish
import org.lwjgl.opengl.GL11.glGetError
import org.lwjgl.opengl.GL11.glGetInteger
import org.lwjgl.system.MemoryStack
import org.lwjgl.system.linux.UNISTD
import org.lwjgl.vulkan.KHRExternalMemoryFd.VK_KHR_EXTERNAL_MEMORY_FD_EXTENSION_NAME
import org.lwjgl.vulkan.KHRExternalMemoryFd.vkGetMemoryFdKHR
import org.lwjgl.vulkan.VK10.VK_FORMAT_R8G8B8A8_UNORM
import org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED
import org.lwjgl.vulkan.VK11.VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_FD_BIT
import org.lwjgl.vulkan.VkMemoryGetFdInfoKHR
import org.maplibre.compose.map.DesktopOpenGlGpuContext
import org.maplibre.compose.map.OpenGlPresentationHost
import org.maplibre.compose.map.internal.BridgeUnavailableException
import org.maplibre.compose.map.internal.ComposeRenderBackend
import org.maplibre.compose.map.internal.ExportedRingDevice
import org.maplibre.compose.map.internal.ExportedRingTarget
import org.maplibre.compose.map.internal.MapDestination
import org.maplibre.compose.map.internal.MapExtent
import org.maplibre.compose.map.internal.MapFrame
import org.maplibre.compose.map.internal.MapFrameAcquisition
import org.maplibre.compose.map.internal.MapRenderBackend
import org.maplibre.compose.map.internal.MapRenderTarget
import org.maplibre.compose.map.internal.OpenGlTextureTarget
import org.maplibre.compose.map.internal.RenderBackendPair
import org.maplibre.compose.map.internal.TextureRingTarget
import org.maplibre.nativeffi.AcquiredFrameTexture
import org.maplibre.nativeffi.AcquiredFrameTextureKind
import org.maplibre.nativeffi.GpuDeviceOptions
import org.maplibre.nativeffi.GpuExportKindFlag
import org.maplibre.nativeffi.RenderBackend

private const val VK_STRUCTURE_TYPE_MEMORY_GET_FD_INFO_KHR = 1000074002

// What the OpenGL-producer host shares: an image it allocates itself, with its own Vulkan device.
private const val SharedImage = "the map's shared Vulkan image"

/**
 * Shares Linux external memory between a Vulkan or EGL map producer and Compose OpenGL.
 *
 * Vulkan uses FFI's [ExportedRingTarget] with `OPAQUE_FD` (no host-side Vulkan device or image
 * allocation). OpenGL (EGL) keeps a borrowed-texture path because FFI's Linux GL exported rings use
 * dmabufs, which Compose's GLX context cannot import.
 */
internal class LinuxOpenGlMapHost private constructor(delegate: ReplaceableMapHost) :
  ReplaceableMapHost by delegate {
  constructor(
    presentationHost: OpenGlPresentationHost,
    producer: MapRenderBackend = MapRenderBackend.Vulkan,
    memoryImport: () -> OpenGlMemoryImport = ::currentOpenGlMemoryImport,
  ) : this(
    if (producer == MapRenderBackend.Vulkan) {
      LinuxVulkanExportedMapHost(presentationHost, memoryImport)
    } else {
      LinuxOpenGlBorrowedMapHost(presentationHost)
    },
  )
}

/** Bridges MapLibre's Vulkan exported `OPAQUE_FD` ring into Compose's OpenGL context on Linux. */
private class LinuxVulkanExportedMapHost(
  presentationHost: OpenGlPresentationHost,
  private val memoryImport: () -> OpenGlMemoryImport,
) :
  ExportedRingMapHost<DesktopOpenGlGpuContext, LinuxOpenGlImportedTexture>(
    presentationHost = presentationHost,
    backends = RenderBackendPair(MapRenderBackend.Vulkan, ComposeRenderBackend.OpenGl),
    exportKinds = GpuExportKindFlag.OPAQUE_FD,
    textureKind = AcquiredFrameTextureKind.OPAQUE_FD,
    rendererThreadName = "maplibre-linux-map-renderer",
  ) {
  private val presenter = SkiaTexturePresenter(OpenGlTextureWrapper.Native, SurfaceOrigin.TOP_LEFT)
  @Volatile private var acquireProducerWrites = false
  private var resolvedDevice: ExportedRingDevice? = null
  private var importedFrame = false

  override fun resolveDevice(context: DesktopOpenGlGpuContext): ExportedRingDevice =
    resolvedDevice
      ?: ExportedRingDevice.Created(
          GpuDeviceOptions(
            backend = RenderBackend.VULKAN,
            adapterUuid = memoryImport().requireDeviceUuid(),
          ),
        )
        .also { resolvedDevice = it }

  override fun frameNativeKey(texture: AcquiredFrameTexture): Long =
    (texture as AcquiredFrameTexture.OpaqueFd).value.fd.toLong()

  override fun importFrame(
    context: DesktopOpenGlGpuContext,
    texture: AcquiredFrameTexture,
    extent: MapExtent,
  ): LinuxOpenGlImportedTexture {
    val frame = (texture as AcquiredFrameTexture.OpaqueFd).value
    // The session owns frame.fd, while glImportMemoryFdEXT consumes the descriptor it receives.
    val dup = dupFd(frame.fd)
    val imported =
      try {
        LinuxOpenGlImportedTexture.create(
          fd = dup,
          memorySize = frame.allocationSize.toLong(),
          dedicated = frame.dedicated,
          extent = extent,
        )
      } catch (error: ExternalTextureStorageException) {
        // A driver that cannot use another driver's memory, as Mesa's llvmpipe cannot, reports
        // GL_OUT_OF_MEMORY here just as exhausted memory would. Only a first import is taken for
        // the former: a context that has imported a frame can import this driver's memory.
        if (importedFrame) throw error
        throw BridgeUnavailableException(
          "Compose's OpenGL context cannot use MapLibre's Vulkan image: ${error.message}",
          error,
        )
      }
    importedFrame = true
    return imported
  }

  override fun completeProducerAccess(frame: MapFrame) {
    super.completeProducerAccess(frame)
    acquireProducerWrites = true
  }

  override fun present(
    scope: DrawScope,
    context: DesktopOpenGlGpuContext,
    texture: LinuxOpenGlImportedTexture,
    destination: MapDestination,
  ): Boolean {
    if (acquireProducerWrites) {
      // EXT_memory_object does not make producer completion visible to this context. glFinish
      // acquires those writes.
      glFinish()
      acquireProducerWrites = false
    }
    return presenter.draw(
      scope,
      context.skiaContext,
      texture.presentable,
      destination,
      frameCompletion,
    )
  }

  override fun releaseSlot(texture: LinuxOpenGlImportedTexture) {
    presenter.forget(texture.textureName.toLong())
    texture.close()
  }

  override fun onContextReplaced(textures: List<LinuxOpenGlImportedTexture>) {
    presenter.abandonAll()
    acquireProducerWrites = false
    resolvedDevice = null
    textures.forEach(LinuxOpenGlImportedTexture::abandon)
  }

  override fun onCloseSlots(textures: List<LinuxOpenGlImportedTexture>) {
    // At window close the Compose surface may already be gone; the driver reclaims the GL objects
    // along with the context.
    runCatching {
      checkNotNull(
        presentationHost.withContext {
          textures.closeEach(::releaseSlot)
          presenter.closeAll()
        },
      )
    }
      .onFailure {
        presenter.abandonAll()
        textures.forEach(LinuxOpenGlImportedTexture::abandon)
      }
  }
}

/** Borrowed-texture bridge for the Linux OpenGL (EGL) producer into Compose's GLX context. */
private class LinuxOpenGlBorrowedMapHost(presentationHost: OpenGlPresentationHost) :
  SharedTextureMapHost<DesktopOpenGlGpuContext, LinuxOpenGlBorrowedMapHost.LinuxSharedRing>(
    presentationHost,
    RenderBackendPair(MapRenderBackend.OpenGl, ComposeRenderBackend.OpenGl),
    "maplibre-linux-map-renderer",
  ) {
  private val presenter =
    SkiaTexturePresenter(OpenGlTextureWrapper.Native, MapRenderBackend.OpenGl.surfaceOrigin)
  private var vulkan: VulkanDevice? = null
  private var egl: DesktopEglContext? = null

  @Volatile private var acquireProducerWrites = false

  override fun acquireFrame(extent: MapExtent): MapFrameAcquisition =
    withPreparedContext {
      if (textures.current?.extent != extent) recreateTexture(extent)
      MapFrameAcquisition.Acquired(
        MapFrame(
          target =
            requireNotNull(textures.current) { "Map texture is not initialized" }
              .target(textures.generation),
        ),
      )
    } ?: MapFrameAcquisition.NotReady

  override fun completeProducerAccess(frame: MapFrame) {
    super.completeProducerAccess(frame)
    acquireProducerWrites = true
  }

  override fun present(
    scope: DrawScope,
    context: DesktopOpenGlGpuContext,
    texture: LinuxSharedRing,
    slot: Int,
    generation: Long,
    destination: MapDestination,
  ): Boolean {
    if (acquireProducerWrites) {
      glFinish()
      acquireProducerWrites = false
    }
    return presenter.draw(
      scope,
      context.skiaContext,
      texture.slots[slot].imported.presentable,
      destination,
      frameCompletion,
    )
  }

  override fun release(texture: LinuxSharedRing) {
    texture.close()
  }

  override fun contextReplaced() {
    presenter.abandonAll()
    acquireProducerWrites = false
    textures.retireCurrent()
    textures.all.forEach(LinuxSharedRing::abandonImported)
  }

  override fun closeTextures() {
    runCatching {
      checkNotNull(
        presentationHost.withContext {
          textures.releaseAll()
          presenter.closeAll()
        },
      )
    }
      .onFailure {
        contextReplaced()
        textures.releaseAll()
      }
  }

  override fun closeProducers() {
    val closing = vulkan
    vulkan = null
    egl?.close()
    closing?.close()
  }

  private fun recreateTexture(extent: MapExtent) {
    if (extent.isEmpty) {
      textures.releaseAll()
      textures.replaceCurrent(null)
      return
    }

    val context =
      vulkan ?: VulkanDevice.forOpenGlDevices(currentOpenGlDeviceUuids()).also { vulkan = it }
    val producerContext =
      egl
        ?: run {
          val deviceUuid = vulkanDeviceUuid(context.physicalDevice)
          rendererThread.run {
            DesktopEglContext.create(requiredDeviceUuids = setOf(deviceUuid))
          }
        }
          .also { egl = it }
    val slots = ArrayList<LinuxSharedTexture>(SharedTextureRingSize)
    try {
      repeat(SharedTextureRingSize) { slots += createSlot(extent, context, producerContext) }
    } catch (error: RuntimeException) {
      runCatching { slots.closeEach(LinuxSharedTexture::close) }
        .exceptionOrNull()
        ?.let(error::addSuppressed)
      throw error
    }
    textures.replaceCurrent(LinuxSharedRing(extent, slots))
  }

  private fun createSlot(
    extent: MapExtent,
    context: VulkanDevice,
    producerContext: DesktopEglContext,
  ): LinuxSharedTexture {
    val newExported = context.createExportableImage(extent)
    var producerImport: LinuxOpenGlImportedTexture? = null
    try {
      producerImport = rendererThread.run {
        producerContext.makeCurrent()
        LinuxOpenGlImportedTexture.create(
          fd = newExported.exportFd(),
          memorySize = newExported.memorySize,
          dedicated = true,
          extent = extent,
          importer = "MapLibre's OpenGL context",
          image = SharedImage,
        )
      }
      val newImported =
        LinuxOpenGlImportedTexture.create(
          fd = newExported.exportFd(),
          memorySize = newExported.memorySize,
          dedicated = true,
          extent = extent,
          image = SharedImage,
        )
      return LinuxSharedTexture(extent, newExported, newImported, producerImport)
    } catch (error: RuntimeException) {
      rendererThread.run {
        producerContext.makeCurrent()
        producerImport?.close()
      }
      newExported.close()
      throw error
    }
  }

  internal inner class LinuxSharedRing(val extent: MapExtent, val slots: List<LinuxSharedTexture>) :
    AutoCloseable {
    fun target(generation: Long): MapRenderTarget =
      TextureRingTarget(slots.map { it.target(generation) })

    override fun close() = slots.closeEach(LinuxSharedTexture::close)

    fun abandonImported() = slots.forEach(LinuxSharedTexture::abandonImported)
  }

  internal inner class LinuxSharedTexture(
    val extent: MapExtent,
    val exported: VulkanImage,
    val imported: LinuxOpenGlImportedTexture,
    val producerImport: LinuxOpenGlImportedTexture,
  ) : AutoCloseable {
    fun target(generation: Long): MapRenderTarget =
      OpenGlTextureTarget(
        context = checkNotNull(egl).descriptor,
        textureName = producerImport.textureName,
        textureTarget = GL_TEXTURE_2D,
        makeContextCurrent = { checkNotNull(egl).makeCurrent() },
        extent = extent,
        generation = generation,
      )

    override fun close() {
      rendererThread.run {
        egl?.makeCurrent()
        producerImport.close()
      }
      presenter.forget(imported.textureName.toLong())
      imported.close()
      exported.close()
    }

    fun abandonImported() {
      imported.abandon()
    }
  }
}

/** What Compose's OpenGL context reports about importing another API's memory. */
internal class OpenGlMemoryImport(
  val memoryObject: Boolean,
  val memoryObjectFd: Boolean,
  val deviceUuids: List<ByteArray>,
) {
  /**
   * The identifier of the GPU that the context imports memory from, which MapLibre's Vulkan device
   * must be on. A context that cannot import a Vulkan image has none to give, and MapLibre must not
   * be asked for a device at all.
   */
  fun requireDeviceUuid(): ByteArray {
    if (!memoryObject) {
      throw BridgeUnavailableException(
        "Compose's OpenGL context does not expose GL_EXT_memory_object, which is required to " +
          "import MapLibre's Vulkan image",
      )
    }
    if (!memoryObjectFd) {
      throw BridgeUnavailableException(
        "Compose's OpenGL context does not expose GL_EXT_memory_object_fd, which is required " +
          "to import MapLibre's Vulkan image",
      )
    }
    return deviceUuids.firstOrNull()?.takeIf { it.size == GL_UUID_SIZE_EXT }
      ?: throw BridgeUnavailableException(
        "Compose's OpenGL context does not name the GPU it imports memory from",
      )
  }
}

/** Reads [OpenGlMemoryImport] from the current context. */
private fun currentOpenGlMemoryImport(): OpenGlMemoryImport {
  val capabilities = ensureCapabilities()
  return OpenGlMemoryImport(
    memoryObject = capabilities.GL_EXT_memory_object,
    memoryObjectFd = capabilities.GL_EXT_memory_object_fd,
    deviceUuids =
      if (capabilities.GL_EXT_memory_object) currentOpenGlDeviceUuidBytes() else emptyList(),
  )
}

/** Raw device UUIDs reported by a context that exposes `GL_EXT_memory_object`. */
private fun currentOpenGlDeviceUuidBytes(): List<ByteArray> {
  val count = glGetInteger(GL_NUM_DEVICE_UUIDS_EXT)
  if (count <= 0) return emptyList()
  MemoryStack.stackPush().use { stack ->
    return (0..<count).map { index ->
      val uuid = stack.malloc(GL_UUID_SIZE_EXT)
      glGetUnsignedBytei_vEXT(GL_DEVICE_UUID_EXT, index, uuid)
      ByteArray(GL_UUID_SIZE_EXT) { uuid.get(it) }
    }
  }
}

/**
 * The device UUIDs Compose's OpenGL context can import memory from. Vulkan and OpenGL must be on
 * the same physical device for the export/import to work.
 */
internal fun currentOpenGlDeviceUuids(): Set<String> {
  val capabilities = ensureCapabilities()
  if (!capabilities.GL_EXT_memory_object) return emptySet()
  val count = glGetInteger(GL_NUM_DEVICE_UUIDS_EXT)
  if (count <= 0) return emptySet()
  MemoryStack.stackPush().use { stack ->
    return (0..<count).mapTo(linkedSetOf()) { index ->
      val uuid = stack.malloc(GL_UUID_SIZE_EXT)
      glGetUnsignedBytei_vEXT(GL_DEVICE_UUID_EXT, index, uuid)
      uuid.toUuidHex(GL_UUID_SIZE_EXT)
    }
  }
}

/**
 * A Vulkan device that can export memory as file descriptors, on one of [deviceUuids] when any are
 * given: Vulkan and OpenGL must be on the same physical device for the export/import to work.
 */
internal fun VulkanDevice.Companion.forOpenGlDevices(deviceUuids: Set<String>): VulkanDevice =
  create(setOf(VK_KHR_EXTERNAL_MEMORY_FD_EXTENSION_NAME)) { physical, _ ->
    deviceUuids.isEmpty() || vulkanDeviceUuid(physical) in deviceUuids
  }

/** A `VkImage` of [extent] whose memory is exportable to OpenGL as a file descriptor. */
internal fun VulkanDevice.createExportableImage(extent: MapExtent) =
  VulkanImage.create(
    this,
    extent,
    VK_FORMAT_R8G8B8A8_UNORM,
    VK_IMAGE_LAYOUT_UNDEFINED,
    VulkanImageMemory.Exported(VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_FD_BIT),
  )

/**
 * Exports the image memory as a file descriptor. Ownership transfers to the caller: importing it
 * into GL consumes it, and a failed import must close it.
 */
internal fun VulkanImage.exportFd(): Int {
  MemoryStack.stackPush().use { stack ->
    val fdInfo =
      VkMemoryGetFdInfoKHR.calloc(stack)
        .sType(VK_STRUCTURE_TYPE_MEMORY_GET_FD_INFO_KHR)
        .memory(memory)
        .handleType(VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_FD_BIT)
    val fdOut = stack.mallocInt(1)
    checkVulkan(vkGetMemoryFdKHR(vulkan.device, fdInfo, fdOut), "vkGetMemoryFdKHR")
    return fdOut[0]
  }
}

/** Compose's view of an external memory allocation, imported into its GL context as a texture. */
internal class LinuxOpenGlImportedTexture
private constructor(
  private val fd: Int,
  private val memorySize: Long,
  private val dedicated: Boolean,
  private val extent: MapExtent,
  private val importer: String,
  private val image: String,
) : AutoCloseable {
  private val texture = ExternalMemoryGlTexture()

  /** The GL name of the imported texture. */
  val textureName: Int
    get() = texture.textureName

  val presentable: PresentableOpenGlTexture
    get() = PresentableOpenGlTexture(textureName = textureName, extent = extent)

  private fun create() {
    var importedFd = false
    try {
      val capabilities = ensureCapabilities()
      if (!capabilities.GL_EXT_memory_object) {
        throw BridgeUnavailableException(
          "$importer does not expose GL_EXT_memory_object, which is required to import $image",
        )
      }
      if (!capabilities.GL_EXT_memory_object_fd) {
        throw BridgeUnavailableException(
          "$importer does not expose GL_EXT_memory_object_fd, which is required to import $image",
        )
      }
      texture.import(extent, dedicated = dedicated) { memoryObject ->
        glImportMemoryFdEXT(memoryObject, memorySize, GL_HANDLE_TYPE_OPAQUE_FD_EXT, fd)
        val importError = glGetError()
        if (importError != GL_NO_ERROR) {
          throw BridgeUnavailableException(
            "$importer cannot import $image: " +
              "glImportMemoryFdEXT failed with GL error 0x${importError.toString(16)}",
          )
        }
        // The import took ownership of the descriptor; closing it now would be a double close.
        importedFd = true
      }
    } catch (error: RuntimeException) {
      if (!importedFd) closeFd(fd)
      throw error
    }
  }

  override fun close() {
    if (texture.isEmpty) return
    val _ = runCatching {
      ensureCapabilities()
      texture.delete()
    }
  }

  /** Forgets names allocated by a lost context, which the replacement context must not delete. */
  fun abandon() = texture.abandon()

  companion object {
    /**
     * Imports [fd], which this takes ownership of even when the import fails. A failure names
     * [importer], the current context, and [image], what the memory holds.
     */
    fun create(
      fd: Int,
      memorySize: Long,
      dedicated: Boolean = true,
      extent: MapExtent,
      importer: String = "Compose's OpenGL context",
      image: String = "MapLibre's Vulkan image",
    ): LinuxOpenGlImportedTexture =
      LinuxOpenGlImportedTexture(fd, memorySize, dedicated, extent, importer, image).apply {
        create()
      }
  }
}

private val posixDupHandle by lazy {
  val linker = Linker.nativeLinker()
  val symbol =
    linker.defaultLookup().find("dup").orElseThrow {
      IllegalStateException("Could not resolve POSIX dup(2)")
    }
  linker.downcallHandle(symbol, FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT))
}

internal fun dupFd(fd: Int): Int {
  val duplicated = posixDupHandle.invokeExact(fd) as Int
  check(duplicated >= 0) { "Failed to duplicate file descriptor $fd" }
  return duplicated
}

internal fun closeFd(fd: Int) {
  if (fd >= 0) {
    val _ = runCatching { UNISTD.close(null, fd) }
  }
}
