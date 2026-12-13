package org.maplibre.compose.map.internal

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import java.awt.EventQueue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.DirectContext
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.PictureRecorder
import org.jetbrains.skia.Surface
import org.lwjgl.system.JNI
import org.lwjgl.system.MemoryUtil.NULL
import org.lwjgl.system.macosx.DynamicLinkLoader.RTLD_LOCAL
import org.lwjgl.system.macosx.DynamicLinkLoader.RTLD_NOW
import org.lwjgl.system.macosx.DynamicLinkLoader.dlclose
import org.lwjgl.system.macosx.DynamicLinkLoader.dlopen
import org.lwjgl.system.macosx.DynamicLinkLoader.dlsym
import org.maplibre.compose.map.DesktopGpuContext
import org.maplibre.compose.map.DesktopMapPresentationHost
import org.maplibre.compose.map.DesktopMapPresentationHostImpl
import org.maplibre.compose.map.DesktopMetalGpuContext
import org.maplibre.compose.map.DesktopOpenGlGpuContext
import org.maplibre.compose.map.Direct3D12PresentationHost
import org.maplibre.compose.map.internal.desktop.bridge.MapRendererThread
import org.maplibre.compose.map.internal.desktop.bridge.ObjectiveC
import org.maplibre.compose.map.internal.desktop.skiko.AwtMapPresentationHost
import org.maplibre.compose.map.mapHostFactory
import org.maplibre.compose.testing.RgbaPixel
import org.maplibre.nativeffi.NativePointer

internal class ProductionBridgeTestRenderDriver
private constructor(
  private val environment: DesktopTestGpuEnvironment,
  private val bridge: MapHost,
) : FfiTestRenderDriver, MapHost by bridge {
  fun <T> withComposeContext(action: (DesktopGpuContext) -> T): T = environment.withContext(action)

  override fun acquireFrame(extent: MapExtent): MapFrameAcquisition = environment.withContext {
    bridge.acquireFrame(extent)
  }

  override fun present(frame: MapFrame): Boolean =
    environment.present(bridge, frame.target, frame.slot)

  override fun draw(
    scope: DrawScope,
    target: MapRenderTarget,
    slot: Int,
    destination: MapDestination,
  ): Boolean = environment.present(bridge, target, slot)

  override fun readPixel(x: Int, y: Int): RgbaPixel = environment.readPixel(x, y)

  override fun discardPresentedFrame() {
    environment.discardPresentedFrame()
  }

  override fun close() {
    try {
      bridge.close()
    } finally {
      environment.close()
    }
  }

  companion object {
    fun create(): ProductionBridgeTestRenderDriver {
      val producer = FfiTestPlatform.renderBackend
      val environment = DesktopTestGpuEnvironment.create()
      return try {
        val factory = environment.presentationHost.mapHostFactory
        val backends =
          factory.bridges.singleOrNull { it.producer == producer }
            ?: error("${factory.description} cannot bridge $producer")
        val bridge =
          when (val result = factory.create(backends)) {
            is MapHostResult.Created -> result.host
            is MapHostResult.Failed -> throw IllegalStateException(result.diagnostic, result.cause)
          }
        ProductionBridgeTestRenderDriver(environment, bridge)
      } catch (error: Throwable) {
        environment.close()
        throw error
      }
    }
  }
}

private abstract class DesktopTestGpuEnvironment : AutoCloseable {
  abstract val presentationHost: DesktopMapPresentationHostImpl<*>

  private var destination: Surface? = null
  private var destinationWidth = 0
  private var destinationHeight = 0

  abstract fun <T> withContext(action: (DesktopGpuContext) -> T): T

  fun present(bridge: MapHost, target: MapRenderTarget, slot: Int): Boolean =
    withContext { context ->
      val width = target.extent.physicalWidth
      val height = target.extent.physicalHeight
      val surface = destination(context, width, height)
      surface.canvas.clear(0x00000000)
      var drew = false
      PictureRecorder().use { recorder ->
        val recording = recorder.beginRecording(0f, 0f, width.toFloat(), height.toFloat())
        CanvasDrawScope().draw(
          Density(target.extent.scaleFactor.toFloat()),
          LayoutDirection.Ltr,
          recording.asComposeCanvas(),
          Size(width.toFloat(), height.toFloat()),
        ) {
          drew = bridge.draw(this, target, slot, MapDestination(0, 0, width, height))
        }
        recorder.finishRecordingAsPicture().use(surface.canvas::drawPicture)
      }
      if (drew) surface.flushAndSubmit()
      drew
    }

  fun readPixel(x: Int, y: Int): RgbaPixel = withContext {
    val surface = checkNotNull(destination) { "No production bridge frame has been presented" }
    require(x in 0 until destinationWidth && y in 0 until destinationHeight) {
      "Pixel ($x, $y) is outside ${destinationWidth}x$destinationHeight"
    }
    Bitmap().use { bitmap ->
      check(bitmap.allocN32Pixels(destinationWidth, destinationHeight)) {
        "Could not allocate bridge-test readback bitmap"
      }
      check(surface.readPixels(bitmap, 0, 0)) { "Skia could not read the presented map" }
      val color = bitmap.getColor(x, y)
      RgbaPixel(
        red = color ushr 16 and 0xff,
        green = color ushr 8 and 0xff,
        blue = color and 0xff,
        alpha = color ushr 24 and 0xff,
      )
    }
  }

  /**
   * Forgets the last presented consumer frame so a later readback cannot use the previous session's
   * GPU objects.
   *
   * Direct3D 12 keeps one Skiko window for the suite. Closing that destination mid-suite stalls the
   * GPU thread on Windows ARM, so that environment leaves the surface in place. The fixture still
   * rejects reads until the next present.
   */
  open fun discardPresentedFrame() = closeDestination()

  protected fun closeDestination() {
    if (destination == null) return
    withContext {
      destination?.close()
      destination = null
      destinationWidth = 0
      destinationHeight = 0
    }
  }

  private fun destination(context: DesktopGpuContext, width: Int, height: Int): Surface {
    if (destination != null && destinationWidth == width && destinationHeight == height) {
      return checkNotNull(destination)
    }
    destination?.close()
    destination =
      Surface.makeRenderTarget(
        context.skiaContext,
        false,
        ImageInfo(width, height, ColorType.RGBA_8888, ColorAlphaType.PREMUL),
      )
    destinationWidth = width
    destinationHeight = height
    return checkNotNull(destination)
  }

  companion object {
    fun create(): DesktopTestGpuEnvironment =
      when {
        System.getProperty("os.name").startsWith("Mac", ignoreCase = true) ->
          MetalTestGpuEnvironment.create()
        System.getProperty("os.name").startsWith("Windows", ignoreCase = true) ->
          Direct3D12TestGpuEnvironment.create()
        System.getProperty("os.name").startsWith("Linux", ignoreCase = true) ->
          OpenGlTestGpuEnvironment.create()
        else ->
          error(
            "No production Desktop bridge test environment for ${System.getProperty("os.name")}",
          )
      }
  }
}

private class MetalTestGpuEnvironment
private constructor(
  private val gpuThread: MapRendererThread,
  private var framework: Long,
  private val device: Long,
  private val queue: Long,
  private val context: DirectContext,
) : DesktopTestGpuEnvironment() {
  private val composeContext = DesktopMetalGpuContext(context, NativePointer.ofAddress(device))

  override val presentationHost =
    DesktopMapPresentationHost.macosMetal(
      description = "the test Metal context",
      gpuContext = { composeContext },
      runOnGpuThread = { action ->
        gpuThread.run { ObjectiveC.runInAutoreleasePool { action.run() } }
      },
    ) as DesktopMapPresentationHostImpl<*>

  override fun <T> withContext(action: (DesktopGpuContext) -> T): T = gpuThread.run {
    ObjectiveC.runInAutoreleasePool { action(composeContext) }
  }

  override fun close() {
    try {
      closeDestination()
      gpuThread.run {
        ObjectiveC.runInAutoreleasePool {
          context.close()
          ObjectiveC.release(queue)
          ObjectiveC.release(device)
          if (framework != NULL) {
            dlclose(framework)
            framework = NULL
          }
        }
      }
    } finally {
      gpuThread.close()
    }
  }

  companion object {
    fun create(): MetalTestGpuEnvironment {
      val gpuThread = MapRendererThread("maplibre-metal-test-consumer")
      return try {
        gpuThread.run {
          ObjectiveC.runInAutoreleasePool {
            val framework =
              dlopen("/System/Library/Frameworks/Metal.framework/Metal", RTLD_NOW or RTLD_LOCAL)
            check(framework != NULL) { "Could not load Metal.framework" }
            try {
              val factory = dlsym(framework, "MTLCreateSystemDefaultDevice")
              check(factory != NULL) { "MTLCreateSystemDefaultDevice was not found" }
              val borrowedDevice = JNI.invokeP(factory)
              check(borrowedDevice != NULL) { "macOS has no system Metal device" }
              val device = ObjectiveC.sendPointer(borrowedDevice, "retain")
              val queue = ObjectiveC.sendPointer(device, "newCommandQueue")
              check(queue != NULL) { "The system Metal device could not create a command queue" }
              try {
                MetalTestGpuEnvironment(
                  gpuThread = gpuThread,
                  framework = framework,
                  device = device,
                  queue = queue,
                  context = DirectContext.makeMetal(device, queue),
                )
              } catch (error: Throwable) {
                ObjectiveC.release(queue)
                ObjectiveC.release(device)
                throw error
              }
            } catch (error: Throwable) {
              dlclose(framework)
              throw error
            }
          }
        }
      } catch (error: Throwable) {
        gpuThread.close()
        throw error
      }
    }
  }
}

private class OpenGlTestGpuEnvironment
private constructor(private val gpuThread: MapRendererThread, private val egl: EglTestContext) :
  DesktopTestGpuEnvironment() {
  private val composeContext =
    DesktopOpenGlGpuContext(egl.directContext) { action ->
      egl.withCurrent { action.run() }
    }

  override val presentationHost =
    DesktopMapPresentationHost.linuxOpenGl(
      description = "the test EGL OpenGL context",
      gpuContext = { composeContext },
      runOnGpuThread = { action -> gpuThread.run { egl.withCurrent { action.run() } } },
    ) as DesktopMapPresentationHostImpl<*>

  override fun <T> withContext(action: (DesktopGpuContext) -> T): T =
    checkNotNull(presentationHost.withContext(action))

  override fun close() {
    try {
      closeDestination()
      gpuThread.run { egl.close() }
    } finally {
      gpuThread.close()
    }
  }

  companion object {
    fun create(): OpenGlTestGpuEnvironment {
      val gpuThread = MapRendererThread("maplibre-opengl-test-consumer")
      return try {
        OpenGlTestGpuEnvironment(gpuThread, gpuThread.run(EglTestContext::create))
      } catch (error: Throwable) {
        gpuThread.close()
        throw error
      }
    }
  }
}

@OptIn(ExperimentalComposeUiApi::class)
private class Direct3D12TestGpuEnvironment private constructor(private val window: ComposeWindow) :
  DesktopTestGpuEnvironment() {
  override val presentationHost =
    AwtMapPresentationHost(window).presentationHost as Direct3D12PresentationHost

  override fun <T> withContext(action: (DesktopGpuContext) -> T): T = presentationHost.onGpuThread {
    action(checkNotNull(presentationHost.currentContext()))
  }

  override fun discardPresentedFrame() {}

  // Drivers own their render bridges; the test worker owns this shared consumer environment.
  override fun close() {}

  companion object {
    // Skiko destroys the Direct3D device asynchronously. Keep one window for the worker so a
    // replacement never starts during teardown. Gradle exits its test worker explicitly; let the
    // process reclaim this fixture instead of waiting for AWT or GPU work in a shutdown hook.
    private val shared by lazy { createShared() }

    fun create(): Direct3D12TestGpuEnvironment = shared

    private fun createShared(): Direct3D12TestGpuEnvironment {
      lateinit var window: ComposeWindow
      EventQueue.invokeAndWait {
        window = ComposeWindow()
        window.isUndecorated = true
        window.setSize(WindowWidth, WindowHeight)
        window.setLocation(-WindowWidth * 2, -WindowHeight * 2)
        window.setContent {}
        window.isVisible = true
        window.renderImmediately()
      }
      val environment = Direct3D12TestGpuEnvironment(window)
      try {
        val deadline = TimeSource.Monotonic.markNow() + ContextTimeout
        while (environment.presentationHost.currentContext() == null) {
          check(deadline.hasNotPassedNow()) { "Timed out waiting for Skiko's D3D12 context" }
          EventQueue.invokeAndWait { window.renderImmediately() }
          Thread.sleep(10)
        }
        return environment
      } catch (error: Throwable) {
        EventQueue.invokeAndWait { window.dispose() }
        throw error
      }
    }

    private const val WindowWidth = 512
    private const val WindowHeight = 512
    private val ContextTimeout = 30.seconds
  }
}
