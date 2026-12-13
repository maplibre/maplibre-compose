package org.maplibre.compose.map.internal

import java.lang.FunctionalInterface
import java.lang.invoke.MethodHandles
import org.jetbrains.skia.DirectContext
import org.jetbrains.skia.GLAssembledInterface
import org.jetbrains.skia.makeGLWithInterface
import org.lwjgl.egl.EGL
import org.lwjgl.egl.EGL10.EGL_ALPHA_SIZE
import org.lwjgl.egl.EGL10.EGL_BLUE_SIZE
import org.lwjgl.egl.EGL10.EGL_GREEN_SIZE
import org.lwjgl.egl.EGL10.EGL_HEIGHT
import org.lwjgl.egl.EGL10.EGL_NONE
import org.lwjgl.egl.EGL10.EGL_NO_CONTEXT
import org.lwjgl.egl.EGL10.EGL_NO_DISPLAY
import org.lwjgl.egl.EGL10.EGL_NO_SURFACE
import org.lwjgl.egl.EGL10.EGL_PBUFFER_BIT
import org.lwjgl.egl.EGL10.EGL_RED_SIZE
import org.lwjgl.egl.EGL10.EGL_SURFACE_TYPE
import org.lwjgl.egl.EGL10.EGL_WIDTH
import org.lwjgl.egl.EGL10.eglChooseConfig
import org.lwjgl.egl.EGL10.eglCreateContext
import org.lwjgl.egl.EGL10.eglCreatePbufferSurface
import org.lwjgl.egl.EGL10.eglDestroyContext
import org.lwjgl.egl.EGL10.eglDestroySurface
import org.lwjgl.egl.EGL10.eglGetDisplay
import org.lwjgl.egl.EGL10.eglGetError
import org.lwjgl.egl.EGL10.eglInitialize
import org.lwjgl.egl.EGL10.eglMakeCurrent
import org.lwjgl.egl.EGL10.neglGetProcAddress
import org.lwjgl.egl.EGL12.EGL_RENDERABLE_TYPE
import org.lwjgl.egl.EGL12.eglBindAPI
import org.lwjgl.egl.EGL14.EGL_DEFAULT_DISPLAY
import org.lwjgl.egl.EGL14.EGL_OPENGL_API
import org.lwjgl.egl.EGL14.EGL_OPENGL_BIT
import org.lwjgl.opengl.GL
import org.lwjgl.opengl.GLCapabilities
import org.lwjgl.system.APIUtil.apiCreateCIF
import org.lwjgl.system.Callback
import org.lwjgl.system.CallbackI
import org.lwjgl.system.MemoryStack
import org.lwjgl.system.MemoryUtil.memGetAddress
import org.lwjgl.system.MemoryUtil.memPutAddress
import org.lwjgl.system.Pointer.POINTER_SIZE
import org.lwjgl.system.libffi.LibFFI.ffi_type_pointer

/** Offscreen EGL OpenGL context backed by a pbuffer and paired with a Skia [DirectContext]. */
internal class EglTestContext
private constructor(private val pbufferWidth: Int, private val pbufferHeight: Int) : AutoCloseable {
  private val ownerThread = Thread.currentThread()
  private var display = EGL_NO_DISPLAY
  private var surface = EGL_NO_SURFACE
  private var context = EGL_NO_CONTEXT
  private lateinit var capabilities: GLCapabilities
  private lateinit var procAddressCallback: GlProcAddressCallback
  private lateinit var glInterface: GLAssembledInterface

  lateinit var directContext: DirectContext
    private set

  init {
    try {
      createEglContext()
      withCurrent {
        capabilities = GL.createCapabilities()
        procAddressCallback =
          object : GlProcAddressCallback() {
            override fun invoke(context: Long, name: Long): Long = neglGetProcAddress(name)
          }
        glInterface =
          GLAssembledInterface.createFromNativePointers(0, procAddressCallback.address())
        directContext = DirectContext.makeGLWithInterface(glInterface)
      }
    } catch (error: Throwable) {
      runCatching { close() }.onFailure { error.addSuppressed(it) }
      throw error
    }
  }

  fun <T> withCurrent(action: () -> T): T {
    check(Thread.currentThread() === ownerThread) { "EGL test context used from the wrong thread" }
    checkEgl(eglMakeCurrent(display, surface, surface, context), "eglMakeCurrent")
    if (::capabilities.isInitialized) GL.setCapabilities(capabilities)
    return action()
  }

  private fun createEglContext() {
    if (runCatching { EGL.getCapabilities() }.isFailure) EGL.create()
    display = eglGetDisplay(EGL_DEFAULT_DISPLAY)
    check(display != EGL_NO_DISPLAY) { eglFailure("eglGetDisplay") }

    MemoryStack.stackPush().use { stack ->
      val major = stack.mallocInt(1)
      val minor = stack.mallocInt(1)
      checkEgl(eglInitialize(display, major, minor), "eglInitialize")
      EGL.createDisplayCapabilities(display, major[0], minor[0])
      checkEgl(eglBindAPI(EGL_OPENGL_API), "eglBindAPI")

      val configs = stack.mallocPointer(1)
      val configCount = stack.mallocInt(1)
      val attributes =
        stack.ints(
          EGL_SURFACE_TYPE,
          EGL_PBUFFER_BIT,
          EGL_RENDERABLE_TYPE,
          EGL_OPENGL_BIT,
          EGL_RED_SIZE,
          8,
          EGL_GREEN_SIZE,
          8,
          EGL_BLUE_SIZE,
          8,
          EGL_ALPHA_SIZE,
          8,
          EGL_NONE,
        )
      checkEgl(eglChooseConfig(display, attributes, configs, configCount), "eglChooseConfig")
      check(configCount[0] > 0) { "EGL returned no pbuffer OpenGL config" }
      val config = configs[0]
      surface =
        eglCreatePbufferSurface(
          display,
          config,
          stack.ints(EGL_WIDTH, pbufferWidth, EGL_HEIGHT, pbufferHeight, EGL_NONE),
        )
      check(surface != EGL_NO_SURFACE) { eglFailure("eglCreatePbufferSurface") }
      context = eglCreateContext(display, config, EGL_NO_CONTEXT, stack.ints(EGL_NONE))
      check(context != EGL_NO_CONTEXT) { eglFailure("eglCreateContext") }
    }
  }

  override fun close() {
    if (display == EGL_NO_DISPLAY) return
    val _ = runCatching {
      withCurrent {
        if (::directContext.isInitialized) directContext.close()
        if (::glInterface.isInitialized) glInterface.close()
        if (::procAddressCallback.isInitialized) procAddressCallback.free()
      }
    }
    if (::capabilities.isInitialized) GL.setCapabilities(null)
    eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT)
    if (context != EGL_NO_CONTEXT) eglDestroyContext(display, context)
    if (surface != EGL_NO_SURFACE) eglDestroySurface(display, surface)
    // The display is shared with other fixtures and map producers; only our resources are owned.
    context = EGL_NO_CONTEXT
    surface = EGL_NO_SURFACE
    display = EGL_NO_DISPLAY
  }

  private fun checkEgl(success: Boolean, operation: String) {
    check(success) { eglFailure(operation) }
  }

  private fun eglFailure(operation: String): String =
    "$operation failed with EGL error 0x${eglGetError().toString(16)}"

  companion object {
    fun create(width: Int = 1024, height: Int = 1024): EglTestContext =
      EglTestContext(width, height)
  }
}

@FunctionalInterface
private fun interface GlProcAddressCallbackI : CallbackI {
  fun invoke(context: Long, name: Long): Long

  override fun getDescriptor(): Callback.Descriptor = Descriptor

  override fun callback(ret: Long, args: Long) {
    val context = memGetAddress(args)
    val name = memGetAddress(memGetAddress(args + POINTER_SIZE))
    memPutAddress(ret, invoke(context, name))
  }

  companion object {
    val Descriptor =
      Callback.Descriptor(
        GlProcAddressCallbackI::class.java,
        MethodHandles.lookup(),
        apiCreateCIF(ffi_type_pointer, ffi_type_pointer, ffi_type_pointer),
      )
  }
}

private abstract class GlProcAddressCallback :
  Callback(GlProcAddressCallbackI.Descriptor), GlProcAddressCallbackI {
  override fun address(): Long = super<Callback>.address()

  override fun getDescriptor(): Callback.Descriptor = super<GlProcAddressCallbackI>.getDescriptor()

  override fun callback(ret: Long, args: Long) {
    super<GlProcAddressCallbackI>.callback(ret, args)
  }

  abstract override fun invoke(context: Long, name: Long): Long
}
