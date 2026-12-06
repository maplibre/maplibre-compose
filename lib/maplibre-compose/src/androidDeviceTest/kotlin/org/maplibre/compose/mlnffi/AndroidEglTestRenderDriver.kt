package org.maplibre.compose.mlnffi

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.opengl.GLES30
import androidx.compose.ui.graphics.drawscope.DrawScope
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.EmptyCoroutineContext
import org.maplibre.compose.map.MapExtent
import org.maplibre.compose.testing.RgbaPixel
import org.maplibre.nativeffi.EglContextDescriptor
import org.maplibre.nativeffi.NativePointer
import org.maplibre.nativeffi.OpenGlContextDescriptor

/** Deterministic offscreen GLES host for the shared real-map test corpus. */
internal class AndroidEglTestRenderDriver
private constructor(
  private val display: EGLDisplay,
  private val config: EGLConfig,
  /** The root of the share group whose contexts the session renders with. */
  private val context: EGLContext,
) : FfiTestRenderDriver {
  private var surface: EGLSurface = EGL14.EGL_NO_SURFACE
  private val retiredSurfaces = mutableListOf<EGLSurface>()
  private var extent = MapExtent.Empty
  private var generation = 0L

  override val backends = RenderBackendPair(MapRenderBackend.OpenGl, ComposeRenderBackend.OpenGl)

  /**
   * The thread that renders this host's frames. [BridgeMapFixture] creates the host on
   * [TestMapMain] and renders there.
   */
  private val rendererThread = Thread.currentThread()

  /** The first failure of an action queued from another thread, reported by the next frame. */
  @Volatile private var queuedFailure: Throwable? = null

  /** Runs [action] at once on the renderer thread, and otherwise queues it on [TestMapMain]. */
  override fun enqueueRenderer(action: () -> Unit): Boolean {
    if (Thread.currentThread() === rendererThread) {
      action()
    } else {
      TestMapMain.dispatcher.dispatch(
        EmptyCoroutineContext,
        Runnable {
          try {
            action()
          } catch (error: Throwable) {
            queuedFailure = queuedFailure ?: error
          }
        },
      )
    }
    return true
  }

  override fun resize(extent: MapExtent) {
    ensureSurface(extent)
  }

  override fun acquireFrame(extent: MapExtent): MlnFfiMapFrameAcquisition {
    queuedFailure?.let { throw it }
    ensureSurface(extent)
    return MlnFfiMapFrameAcquisition.Acquired(
      MlnFfiMapFrame(
        target =
          OpenGlSurfaceTarget(
            context =
              OpenGlContextDescriptor.Egl(
                EglContextDescriptor(
                  display = NativePointer.ofAddress(display.nativeHandle),
                  config = NativePointer.ofAddress(config.nativeHandle),
                  shareContext = NativePointer.ofAddress(context.nativeHandle),
                  getProcAddress = NativePointer.NULL_POINTER,
                ),
              ),
            surface = NativePointer.ofAddress(surface.nativeHandle),
            extent = extent,
            generation = generation,
          ),
      ),
    )
  }

  override fun draw(
    scope: DrawScope,
    target: MlnFfiRenderTarget,
    slot: Int,
    destination: MlnFfiMapDestination,
  ): Boolean = false

  /** The producer renders directly into this EGL pbuffer, so there is no consumer-side bridge. */
  override fun present(frame: MlnFfiMapFrame): Boolean = true

  override fun discardPresentedFrame() {
    if (surface == EGL14.EGL_NO_SURFACE) return
    // The session that just lost this surface may still name it while it closes.
    retiredSurfaces += surface
    surface = EGL14.EGL_NO_SURFACE
    extent = MapExtent.Empty
  }

  override fun readPixel(x: Int, y: Int): RgbaPixel {
    check(surface != EGL14.EGL_NO_SURFACE) { "No Android test frame has been rendered" }
    // The session renders with a context of its own, so read the pbuffer (default framebuffer)
    // through the share group's root. GLES origin is the bottom left; fixture coordinates are the
    // top left.
    eglCheck(
      display,
      EGL14.eglMakeCurrent(display, surface, surface, context),
      "make the Android test context current",
    )
    GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
    GLES20.glFinish()
    val bytes = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder())
    GLES30.glReadPixels(
      x,
      extent.physicalHeight - 1 - y,
      1,
      1,
      GLES30.GL_RGBA,
      GLES30.GL_UNSIGNED_BYTE,
      bytes,
    )
    check(GLES20.glGetError() == GLES20.GL_NO_ERROR) { "glReadPixels failed" }
    return RgbaPixel(
      red = bytes.get(0).toInt() and 0xff,
      green = bytes.get(1).toInt() and 0xff,
      blue = bytes.get(2).toInt() and 0xff,
      alpha = bytes.get(3).toInt() and 0xff,
    )
  }

  private fun ensureSurface(next: MapExtent) {
    if (surface != EGL14.EGL_NO_SURFACE && extent == next) return
    if (surface != EGL14.EGL_NO_SURFACE) {
      // A scale change makes MlnFfiMapSession close the old renderer after it receives the new
      // frame. That renderer still names the previous EGLSurface while closing, so keep old
      // generations alive until the fixture has closed every native render session.
      retiredSurfaces += surface
    }
    val attributes =
      intArrayOf(
        EGL14.EGL_WIDTH,
        next.physicalWidth,
        EGL14.EGL_HEIGHT,
        next.physicalHeight,
        EGL14.EGL_NONE,
      )
    surface = EGL14.eglCreatePbufferSurface(display, config, attributes, 0)
    check(surface != EGL14.EGL_NO_SURFACE) { eglFailure("create an Android test pbuffer") }
    extent = next
    generation++
  }

  override fun close() {
    EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
    if (surface != EGL14.EGL_NO_SURFACE) {
      EGL14.eglDestroySurface(display, surface)
      surface = EGL14.EGL_NO_SURFACE
    }
    retiredSurfaces.forEach { EGL14.eglDestroySurface(display, it) }
    retiredSurfaces.clear()
    EGL14.eglDestroyContext(display, context)
    EGL14.eglReleaseThread()
  }

  private fun eglFailure(operation: String): String =
    "Failed to $operation (EGL error 0x${EGL14.eglGetError().toString(16)})"

  companion object {
    private const val EGL_OPENGL_ES3_BIT = 0x00000040

    /** The process's default EGL display, which EGL initializes once however often it's asked. */
    private val defaultDisplay: EGLDisplay by lazy {
      val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
      check(display != EGL14.EGL_NO_DISPLAY) { "EGL display is unavailable" }
      val version = IntArray(2)
      check(EGL14.eglInitialize(display, version, 0, version, 1)) { "Could not initialize EGL" }
      display
    }

    fun create(): AndroidEglTestRenderDriver {
      val display = defaultDisplay
      eglCheck(display, EGL14.eglBindAPI(EGL14.EGL_OPENGL_ES_API), "bind the OpenGL ES API")
      val config = chooseConfig(display)
      val context =
        EGL14.eglCreateContext(
          display,
          config,
          EGL14.EGL_NO_CONTEXT,
          intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE),
          0,
        )
      check(context != EGL14.EGL_NO_CONTEXT) { "Could not create the Android test EGL context" }
      return AndroidEglTestRenderDriver(display, config, context)
    }

    private fun chooseConfig(display: EGLDisplay): EGLConfig {
      val attributes =
        intArrayOf(
          EGL14.EGL_RENDERABLE_TYPE,
          EGL_OPENGL_ES3_BIT,
          EGL14.EGL_SURFACE_TYPE,
          EGL14.EGL_PBUFFER_BIT,
          EGL14.EGL_RED_SIZE,
          8,
          EGL14.EGL_GREEN_SIZE,
          8,
          EGL14.EGL_BLUE_SIZE,
          8,
          EGL14.EGL_ALPHA_SIZE,
          8,
          EGL14.EGL_DEPTH_SIZE,
          24,
          EGL14.EGL_STENCIL_SIZE,
          8,
          EGL14.EGL_NONE,
        )
      val configs = arrayOfNulls<EGLConfig>(1)
      val count = IntArray(1)
      eglCheck(
        display,
        EGL14.eglChooseConfig(display, attributes, 0, configs, 0, configs.size, count, 0),
        "choose an EGL pbuffer config",
      )
      check(count[0] > 0 && configs[0] != null) { "No GLES 3 pbuffer config is available" }
      return configs[0]!!
    }

    private fun eglCheck(display: EGLDisplay, success: Boolean, operation: String) {
      check(success) { eglFailure(display, operation) }
    }

    @Suppress("UNUSED_PARAMETER")
    private fun eglFailure(display: EGLDisplay, operation: String): String =
      "Failed to $operation (EGL error 0x${EGL14.eglGetError().toString(16)})"
  }
}
