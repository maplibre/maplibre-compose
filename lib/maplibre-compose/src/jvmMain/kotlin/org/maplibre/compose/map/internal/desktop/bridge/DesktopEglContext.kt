package org.maplibre.compose.map.internal.desktop.bridge

import org.lwjgl.PointerBuffer
import org.lwjgl.egl.EGL
import org.lwjgl.egl.EGL10
import org.lwjgl.egl.EGL10.EGL_ALPHA_SIZE
import org.lwjgl.egl.EGL10.EGL_BLUE_SIZE
import org.lwjgl.egl.EGL10.EGL_DEPTH_SIZE
import org.lwjgl.egl.EGL10.EGL_GREEN_SIZE
import org.lwjgl.egl.EGL10.EGL_HEIGHT
import org.lwjgl.egl.EGL10.EGL_NONE
import org.lwjgl.egl.EGL10.EGL_NO_CONTEXT
import org.lwjgl.egl.EGL10.EGL_NO_DISPLAY
import org.lwjgl.egl.EGL10.EGL_NO_SURFACE
import org.lwjgl.egl.EGL10.EGL_PBUFFER_BIT
import org.lwjgl.egl.EGL10.EGL_RED_SIZE
import org.lwjgl.egl.EGL10.EGL_STENCIL_SIZE
import org.lwjgl.egl.EGL10.EGL_SUCCESS
import org.lwjgl.egl.EGL10.EGL_SURFACE_TYPE
import org.lwjgl.egl.EGL10.EGL_WIDTH
import org.lwjgl.egl.EGL10.eglChooseConfig
import org.lwjgl.egl.EGL10.eglCreateContext
import org.lwjgl.egl.EGL10.eglCreatePbufferSurface
import org.lwjgl.egl.EGL10.eglDestroyContext
import org.lwjgl.egl.EGL10.eglDestroySurface
import org.lwjgl.egl.EGL10.eglGetError
import org.lwjgl.egl.EGL10.eglInitialize
import org.lwjgl.egl.EGL10.eglMakeCurrent
import org.lwjgl.egl.EGL12.eglBindAPI
import org.lwjgl.egl.EGL13.EGL_RENDERABLE_TYPE
import org.lwjgl.egl.EGL14
import org.lwjgl.egl.EGL15
import org.lwjgl.egl.EGLCapabilities
import org.lwjgl.egl.EXTDeviceEnumeration
import org.lwjgl.egl.EXTPlatformDevice
import org.lwjgl.opengl.GL
import org.lwjgl.opengl.GL11
import org.lwjgl.opengl.GLCapabilities
import org.lwjgl.system.MemoryStack
import org.lwjgl.system.MemoryUtil.NULL
import org.maplibre.compose.map.internal.MapHostException
import org.maplibre.nativeffi.EglContextDescriptor
import org.maplibre.nativeffi.NativePointer
import org.maplibre.nativeffi.OpenGlContextDescriptor

/**
 * Owns a Linux EGL pbuffer and desktop OpenGL share context. Displays are shared with other maps
 * and host libraries.
 */
internal class DesktopEglContext private constructor(private val requiredDeviceUuids: Set<String>) :
  AutoCloseable {
  private var display = EGL_NO_DISPLAY
  private var config = NULL
  private var surface = EGL_NO_SURFACE
  private var shareContext = EGL_NO_CONTEXT
  private var glCapabilities: GLCapabilities? = null
  private var eglGetProcAddress = NULL

  val descriptor: OpenGlContextDescriptor
    get() =
      OpenGlContextDescriptor.Egl(
        EglContextDescriptor(
          display = NativePointer.ofAddress(display),
          config = NativePointer.ofAddress(config),
          shareContext = NativePointer.ofAddress(shareContext),
          getProcAddress = NativePointer.ofAddress(eglGetProcAddress),
        ),
      )

  fun makeCurrent() {
    check(
      display != EGL_NO_DISPLAY && surface != EGL_NO_SURFACE && shareContext != EGL_NO_CONTEXT,
    ) {
      "EGL context is not initialized"
    }
    check(eglMakeCurrent(display, surface, surface, shareContext), "eglMakeCurrent")
    glCapabilities?.let { GL.setCapabilities(it) }
      ?: run { glCapabilities = GL.createCapabilities() }
  }

  fun waitIdle() {
    if (shareContext == EGL_NO_CONTEXT) {
      return
    }
    makeCurrent()
    GL11.glFinish()
  }

  override fun close() {
    val _ = runCatching { waitIdle() }
    if (glCapabilities != null) GL.setCapabilities(null)
    if (display != EGL_NO_DISPLAY) {
      eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT)
    }
    if (surface != EGL_NO_SURFACE) {
      eglDestroySurface(display, surface)
      surface = EGL_NO_SURFACE
    }
    if (shareContext != EGL_NO_CONTEXT) {
      eglDestroyContext(display, shareContext)
      shareContext = EGL_NO_CONTEXT
    }
    if (display != EGL_NO_DISPLAY) {
      // EGL displays have process-wide identity, including displays used by Nucleus. Terminating
      // one here would invalidate other maps and host contexts. Only our context/surface are owned.
      display = EGL_NO_DISPLAY
    }
    glCapabilities = null
  }

  private fun create() {
    if (runCatching { EGL.getCapabilities() }.isFailure) EGL.create()
    // Mesa's surfaceless platform picks the first render node, which on hybrid-graphics machines
    // may not be the device Compose renders on. Try each display until one is on that device.
    var failure: Throwable? = null
    val tried = mutableSetOf<Long>()
    for (candidate in linuxDisplayCandidates()) {
      val display = runCatching(candidate).getOrDefault(EGL_NO_DISPLAY)
      if (display == EGL_NO_DISPLAY || !tried.add(display)) continue
      try {
        initialize(display)
        if (rendersOnRequiredDevice()) return
      } catch (error: RuntimeException) {
        failure = error
      }
      close()
    }
    throw MapHostException("No EGL display renders on the map's graphics device", failure)
  }

  private fun rendersOnRequiredDevice(): Boolean {
    if (requiredDeviceUuids.isEmpty()) return true
    val uuids = currentOpenGlDeviceUuids()
    return uuids.isEmpty() || uuids.any { it in requiredDeviceUuids }
  }

  private fun initialize(display: Long) {
    check(display != EGL_NO_DISPLAY) { "EGL returned no display" }
    this.display = display
    EglDisplays.initialize(display)
    eglGetProcAddress = EGL.getFunctionProvider().getFunctionAddress("eglGetProcAddress")
    check(eglBindAPI(EGL14.EGL_OPENGL_API), "eglBindAPI")
    chooseConfig()
    createShareContext()
    createPbuffer()
    makeCurrent()
  }

  /** Display factories in preference order; each may throw or return [EGL_NO_DISPLAY]. */
  private fun linuxDisplayCandidates(): Sequence<() -> Long> = sequence {
    yield {
      EGL15.eglGetPlatformDisplay(
        EGL_PLATFORM_SURFACELESS_MESA,
        EGL14.EGL_DEFAULT_DISPLAY,
        null as PointerBuffer?,
      )
    }
    yield { EGL10.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY) }
    val client = EGL.getCapabilities()
    if (client.EGL_EXT_device_enumeration && client.EGL_EXT_platform_device) {
      for (device in enumerateDevices()) {
        yield {
          EGL15.eglGetPlatformDisplay(
            EXTPlatformDevice.EGL_PLATFORM_DEVICE_EXT,
            device,
            null as PointerBuffer?,
          )
        }
      }
    }
  }

  private fun enumerateDevices(): List<Long> =
    MemoryStack.stackPush().use { stack ->
      val count = stack.mallocInt(1)
      if (!EXTDeviceEnumeration.eglQueryDevicesEXT(null, count) || count[0] <= 0) {
        return emptyList()
      }
      val devices = stack.mallocPointer(count[0])
      if (!EXTDeviceEnumeration.eglQueryDevicesEXT(devices, count)) return emptyList()
      List(count[0]) { devices[it] }
    }

  private fun chooseConfig() {
    MemoryStack.stackPush().use { stack ->
      val attributes =
        stack.ints(
          EGL_SURFACE_TYPE,
          EGL_PBUFFER_BIT,
          EGL_RENDERABLE_TYPE,
          EGL14.EGL_OPENGL_BIT,
          EGL_RED_SIZE,
          8,
          EGL_GREEN_SIZE,
          8,
          EGL_BLUE_SIZE,
          8,
          EGL_ALPHA_SIZE,
          8,
          EGL_DEPTH_SIZE,
          24,
          EGL_STENCIL_SIZE,
          8,
          EGL_NONE,
        )
      val configs = stack.mallocPointer(1)
      val count = stack.mallocInt(1)
      check(eglChooseConfig(display, attributes, configs, count), "eglChooseConfig")
      check(count[0] > 0 && configs[0] != NULL) {
        "No EGL config supports the requested pbuffer rendering API"
      }
      config = configs[0]
    }
  }

  private fun createShareContext() {
    MemoryStack.stackPush().use { stack ->
      val attributes = stack.ints(EGL_NONE)
      shareContext = eglCreateContext(display, config, EGL_NO_CONTEXT, attributes)
      check(shareContext != EGL_NO_CONTEXT) { "eglCreateContext failed with ${eglError()}" }
    }
  }

  private fun createPbuffer() {
    MemoryStack.stackPush().use { stack ->
      val attributes = stack.ints(EGL_WIDTH, 8, EGL_HEIGHT, 8, EGL_NONE)
      surface = eglCreatePbufferSurface(display, config, attributes)
      check(surface != EGL_NO_SURFACE) { "eglCreatePbufferSurface failed with ${eglError()}" }
    }
  }

  private fun check(status: Boolean, operation: String) {
    check(status) { "$operation failed with ${eglError()}" }
  }

  private fun eglError(): String {
    val error = eglGetError()
    return if (error == EGL_SUCCESS) "EGL_SUCCESS" else "EGL error 0x${error.toString(16)}"
  }

  companion object {
    private const val EGL_PLATFORM_SURFACELESS_MESA = 0x31DD

    /**
     * [requiredDeviceUuids] restricts the display to one whose OpenGL device UUID is in the set, so
     * exported Vulkan memory can be imported into the producer context.
     */
    fun create(requiredDeviceUuids: Set<String> = emptySet()): DesktopEglContext {
      val context = DesktopEglContext(requiredDeviceUuids)
      try {
        context.create()
        return context
      } catch (error: RuntimeException) {
        runCatching { context.close() }.exceptionOrNull()?.let(error::addSuppressed)
        throw error
      }
    }
  }
}

/** Initializes each process-wide EGL display once without taking ownership from the host. */
private object EglDisplays {
  private val displays = mutableMapOf<Long, EGLCapabilities>()

  @Synchronized
  fun initialize(display: Long): EGLCapabilities =
    displays.getOrPut(display) {
      val major = IntArray(1)
      val minor = IntArray(1)
      check(eglInitialize(display, major, minor)) { "eglInitialize failed: ${eglGetError()}" }
      EGL.createDisplayCapabilities(display, major[0], minor[0])
    }
}
