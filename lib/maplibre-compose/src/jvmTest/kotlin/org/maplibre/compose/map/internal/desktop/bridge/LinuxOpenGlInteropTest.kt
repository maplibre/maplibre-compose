package org.maplibre.compose.map.internal.desktop.bridge

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import java.nio.file.Files
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.files.Path
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.DirectContext
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Surface
import org.junit.Assume.assumeTrue
import org.lwjgl.opengl.GL11.glEnable
import org.maplibre.compose.interaction.internal.CameraComponent
import org.maplibre.compose.map.DesktopOpenGlGpuContext
import org.maplibre.compose.map.MapEvent
import org.maplibre.compose.map.OpenGlPresentationHost
import org.maplibre.compose.map.createEngineMapRuntime
import org.maplibre.compose.map.internal.EglTestContext
import org.maplibre.compose.map.internal.EngineRuntimeOptions
import org.maplibre.compose.map.internal.FfiTestPlatform
import org.maplibre.compose.map.internal.FrameResult
import org.maplibre.compose.map.internal.MapDestination
import org.maplibre.compose.map.internal.MapExtent
import org.maplibre.compose.map.internal.MapFrame
import org.maplibre.compose.map.internal.MapFrameAcquisition
import org.maplibre.compose.map.internal.MapHostResult
import org.maplibre.compose.map.internal.MapHostSession
import org.maplibre.compose.map.internal.MapRenderBackend
import org.maplibre.compose.map.internal.MapRenderer
import org.maplibre.compose.map.internal.MapSession
import org.maplibre.compose.map.internal.MapSessionCallbacks
import org.maplibre.compose.map.internal.TestMapMain
import org.maplibre.compose.map.internal.TextureSurfaceController
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.internal.StyleBinding
import org.maplibre.compose.testing.RgbaPixel
import org.maplibre.compose.testing.runMapTest

class LinuxOpenGlInteropTest {

  @Test
  fun `losing the consumer context during surface loss or release closes the renderer`() =
    onLinux("the OpenGL consumer bridge exists only on Linux") {
      runMapTest {
        for (releasePresentation in listOf(false, true)) {
          InteropEglContext.create().use { egl ->
            val presentationHost = EglPresentationHost(egl)
            val host = LinuxOpenGlMapHost(presentationHost.host, testProducer())
            try {
              InteropMap(host).use { map ->
                val frame = map.renderStyle(egl, FirstStyle, FirstExtent)
                assertNear(
                  FirstPixel,
                  egl.withCurrent { egl.drawAndRead(host, frame) },
                  "frame before context loss",
                )
                presentationHost.contextAvailable = false
                if (releasePresentation) map.releasePresentation()
                // close loses the surface while the adapter can no longer make its context current.
              }
            } finally {
              host.close()
            }
            assertFalse(
              host.enqueueRenderer { error("The renderer is closed") },
              "The map renderer thread survived surface loss",
            )
          }
        }
      }
    }

  @Test
  fun `a consumer completion exception still closes the host and renderer thread`() =
    onLinux("the OpenGL consumer bridge exists only on Linux") {
      var completions = 0
      val presentationHost =
        OpenGlPresentationHost(
          "a failed context acquisition",
          {
            completions++
            error("consumer completion failed")
          },
          { it.run() },
        )
      val host = LinuxOpenGlMapHost(presentationHost, testProducer())
      val renderer =
        object : MapRenderer {
          override fun render(
            host: MapHostSession,
            frame: MapFrame,
            captureProjection: Boolean,
          ): FrameResult = error("This surface never renders")

          override fun onSurfaceLost(session: MapHostSession) = session.completeConsumerAccess()

          override fun close() = Unit
        }
      val controller = TextureSurfaceController(renderer, MapHostResult.Created(host))
      controller.attach {}
      controller.close()
      assertTrue(completions >= 2, "Both surface loss and host close must try completion")
      assertFalse(
        host.enqueueRenderer { error("The renderer is closed") },
        "The renderer thread survived a completion failure",
      )
    }

  @Test
  fun `an inherited GL error does not poison the first memory import`() =
    onLinux("importing a Vulkan memory fd into OpenGL is a Linux-only path") {
      InteropEglContext.create().use { egl ->
        val host = LinuxOpenGlMapHost(EglPresentationHost(egl).host, testProducer())
        try {
          egl.withCurrent {
            clearGlErrors()
            // OpenGL errors are sticky; leave one behind for the bridge to trip over.
            glEnable(Int.MIN_VALUE)
            val frame = assertIs<MapFrameAcquisition.Acquired>(host.acquireFrame(FirstExtent)).frame
            host.releaseFrame(frame)
          }
        } finally {
          host.close()
        }
      }
    }

  @Test
  fun `a resize can still present the last completed generation`() =
    onLinux("the Linux OpenGL bridge this resizes exists only on Linux") {
      runMapTest {
        InteropEglContext.create().use { egl ->
          val host = LinuxOpenGlMapHost(EglPresentationHost(egl).host, testProducer())
          try {
            val first =
              InteropMap(host).use { map -> map.renderStyle(egl, FirstStyle, FirstExtent) }
            InteropMap(host).use { map ->
              val second = map.renderStyle(egl, SecondStyle, SecondExtent)

              val oldPixel = egl.withCurrent { egl.drawAndRead(host, first) }
              assertNear(FirstPixel, oldPixel, "retired generation after resize")

              val newPixel = egl.withCurrent { egl.drawAndRead(host, second) }
              assertNear(SecondPixel, newPixel, "current generation after resize")
            }
          } finally {
            host.close()
          }
        }
      }
    }

  @Test
  fun `a replacement Compose context gets a new shared target`() =
    onLinux("the Linux OpenGL bridge this replaces exists only on Linux") {
      runMapTest {
        InteropEglContext.create().use { firstEgl ->
          InteropEglContext.create().use { secondEgl ->
            val presentationHost = EglPresentationHost(firstEgl)
            val host = LinuxOpenGlMapHost(presentationHost.host, testProducer())
            try {
              InteropMap(host).use { map ->
                val first = map.renderStyle(firstEgl, FirstStyle, FirstExtent)
                assertNear(
                  FirstPixel,
                  firstEgl.withCurrent { firstEgl.drawAndRead(host, first) },
                  "first context before replacement",
                )

                presentationHost.replaceContext(secondEgl)
                val second = map.awaitFrame(secondEgl, FirstExtent)
                assertTrue(
                  second.target.generation != first.target.generation,
                  "replacement context must allocate a new shared target, " +
                    "got generation ${second.target.generation} after ${first.target.generation}",
                )
                assertNear(
                  FirstPixel,
                  secondEgl.withCurrent { secondEgl.drawAndRead(host, second) },
                  "replacement context after a new shared target",
                )
              }
            } finally {
              host.close()
            }
          }
        }
      }
    }

  @Test
  fun `reusing the shared target presents the new pixels`() =
    onLinux("the Linux OpenGL bridge this reuses exists only on Linux") {
      runMapTest {
        InteropEglContext.create().use { egl ->
          val host = LinuxOpenGlMapHost(EglPresentationHost(egl).host, testProducer())
          try {
            InteropMap(host).use { map ->
              val first = map.renderStyle(egl, FirstStyle, FirstExtent)
              assertNear(
                FirstPixel,
                egl.withCurrent { egl.drawAndRead(host, first) },
                "live first frame",
              )
              val second = map.renderStyle(egl, SecondStyle, FirstExtent)
              assertNear(
                SecondPixel,
                egl.withCurrent { egl.drawAndRead(host, second) },
                "live second frame after reuse",
              )
            }
          } finally {
            host.close()
          }
        }
      }
    }

  private inline fun onLinux(reason: String, block: () -> Unit) {
    assumeTrue(reason, System.getProperty("os.name").orEmpty().lowercase().contains("linux"))
    block()
  }

  private fun testProducer(): MapRenderBackend =
    when (val backend = FfiTestPlatform.renderBackend) {
      MapRenderBackend.OpenGl -> MapRenderBackend.OpenGl
      MapRenderBackend.Vulkan -> MapRenderBackend.Vulkan
      else -> error("No Linux OpenGL bridge for $backend")
    }

  private fun assertNear(expected: RgbaPixel, actual: RgbaPixel, label: String) {
    assertTrue(
      near(expected, actual),
      "$label: expected $expected within $ChannelTolerance per channel, got $actual",
    )
  }

  private class EglPresentationHost(egl: InteropEglContext) {
    private val ownerThread = Thread.currentThread()
    private var context = egl.asComposeContext()
    var contextAvailable = true

    val host = OpenGlPresentationHost("the test EGL OpenGL context", { context }, ::runOnGpuThread)

    fun replaceContext(egl: InteropEglContext) {
      context = egl.asComposeContext()
    }

    private fun runOnGpuThread(action: Runnable) {
      check(Thread.currentThread() === ownerThread) {
        "EGL test context used from the wrong thread"
      }
      action.run()
    }

    private fun InteropEglContext.asComposeContext() =
      DesktopOpenGlGpuContext(directContext) { action ->
        if (contextAvailable) withCurrent { action.run() }
      }
  }

  /**
   * A map on [TestMapMain] whose frames the test renders into [host] on that thread, with the
   * test's EGL context current.
   */
  private class InteropMap(private val host: LinuxOpenGlMapHost) {
    private val cacheDirectory = Files.createTempDirectory("maplibre-egl-interop-test")

    private val styleLoads = MutableStateFlow(0)
    private val failure = MutableStateFlow<String?>(null)
    private val frameRequests = MutableStateFlow(0L)

    private val callbacks =
      object : MapSessionCallbacks {
        override fun onStyleChanged(map: MapSession, style: StyleBinding?) {
          if (style != null) styleLoads.update { it + 1 }
        }

        override fun onStyleReady(map: MapSession) {}

        override fun onStyleFailed(map: MapSession, reason: String?) {
          failure.value = reason ?: "unknown map load failure"
        }

        override fun onStyleSourcesChanged(map: MapSession, sourceId: String) {}

        override fun onEvent(map: MapSession, event: MapEvent) {}

        override fun resolveMissingImage(map: MapSession, imageId: String) {}

        override fun onCameraMotionChanged(
          map: MapSession,
          motion: org.maplibre.compose.camera.CameraMotion,
        ) {}

        override fun onGestureMoved(map: MapSession, components: Set<CameraComponent>) {}
      }

    private val runtime =
      createEngineMapRuntime(
        EngineRuntimeOptions(
          cacheFile = Path(cacheDirectory.resolve("cache.db").toString()),
          mainDispatcher = TestMapMain.dispatcher,
        ),
      )
    private val state = runtime.createMapState(BaseStyle.Demo)
    private val renderer =
      MapSession(
        lifecycleAuthority = state.lifecycle,
        callbacks = callbacks,
        renderBackend = host.backends.producer,
        layoutDirection = LayoutDirection.Ltr,
        owner = runtime.engineRuntime,
      )

    private val hostSession =
      object : MapHostSession {
        override val isClosed = false

        override fun requestFrame() {
          frameRequests.update { it + 1 }
        }

        override fun completeConsumerAccess() = host.completeConsumerAccess()

        override fun <T> withRendererAccess(action: () -> T): T = host.withRendererAccess(action)

        override fun enqueueRenderer(action: () -> Unit): Boolean = host.enqueueRenderer(action)
      }

    init {
      state.reservePresentation()
      renderer.beginPresentationAttachment()
      renderer.onSurfaceAvailable(hostSession)
    }

    /** Applies [style] and returns the first frame rendered at [extent] after it loads. */
    suspend fun renderStyle(
      egl: InteropEglContext,
      style: BaseStyle,
      extent: MapExtent,
    ): MapFrame {
      val expectedStyleLoads = styleLoads.value + 1
      renderer.setBaseStyle(style)
      // A frame rendered before the style applies would still show the previous one.
      withTimeoutOrNull(TestTimeout) {
        combine(styleLoads, failure) { loads, failed ->
            failed?.let { error(it) }
            loads >= expectedStyleLoads
          }
          .first { it }
      }
        ?: error(
          "Timed out loading style $style; style loads: ${styleLoads.value}/$expectedStyleLoads",
        )
      return awaitFrame(egl, extent)
    }

    /** Renders at [extent] with [egl] current, and again whenever the map asks, until one draws. */
    suspend fun awaitFrame(egl: InteropEglContext, extent: MapExtent): MapFrame {
      var rendered: MapFrame? = null
      var lastResult: FrameResult? = null
      withTimeoutOrNull(TestTimeout) {
        while (true) {
          failure.value?.let { error(it) }
          val requested = frameRequests.value
          val visit = egl.withCurrent { renderFrame(extent) }
          lastResult = visit.result
          rendered = visit.frame
          if (rendered != null) break
          frameRequests.first { it != requested }
        }
      }
      return rendered
        ?: error(
          "Timed out rendering at $extent; last result: $lastResult, failure: ${failure.value}",
        )
    }

    private fun renderFrame(extent: MapExtent): FrameVisit {
      val frame = assertIs<MapFrameAcquisition.Acquired>(host.acquireFrame(extent)).frame
      try {
        val result = host.withProducerAccess(frame) { renderer.render(hostSession, frame) }
        if (result is FrameResult.Rendered) {
          host.completeProducerAccess(frame)
          return FrameVisit(result, frame)
        }
        return FrameVisit(result, null)
      } finally {
        host.releaseFrame(frame)
      }
    }

    suspend fun releasePresentation() = renderer.presentation.release()

    /** Runs [block] with this map, then loses its surface and closes its runtime. */
    suspend inline fun <T> use(block: (InteropMap) -> T): T =
      try {
        block(this)
      } finally {
        close()
      }

    suspend fun close() {
      renderer.onSurfaceLost(hostSession)
      runtime.close()
      runtime.awaitClosed()
      cacheDirectory.toFile().deleteRecursively()
    }

    private class FrameVisit(val result: FrameResult, val frame: MapFrame?)
  }

  private class InteropEglContext
  private constructor(private val egl: EglTestContext, private val destination: Surface) :
    AutoCloseable {
    val directContext: DirectContext
      get() = egl.directContext

    fun <T> withCurrent(action: () -> T): T = egl.withCurrent(action)

    fun drawAndRead(host: LinuxOpenGlMapHost, frame: MapFrame): RgbaPixel {
      val target = frame.target
      destination.canvas.clear(0xff00ff00.toInt())
      var drew = false
      CanvasDrawScope().draw(
        Density(1f),
        LayoutDirection.Ltr,
        destination.canvas.asComposeCanvas(),
        Size(DrawWidth.toFloat(), DrawHeight.toFloat()),
      ) {
        drew =
          host.draw(
            this,
            target,
            frame.slot,
            MapDestination(0, 0, target.extent.physicalWidth, target.extent.physicalHeight),
          )
      }
      assertTrue(drew, "The OpenGL host did not draw generation ${target.generation}")
      return readDestination()
    }

    private fun readDestination(): RgbaPixel {
      destination.flushAndSubmit()

      Bitmap().use { bitmap ->
        assertTrue(bitmap.allocN32Pixels(DrawWidth, DrawHeight), "Could not allocate readback")
        assertTrue(destination.readPixels(bitmap, 0, 0), "Skia could not read the presented map")
        val color = bitmap.getColor(DrawWidth / 2, DrawHeight / 2)
        return RgbaPixel(
          red = color ushr 16 and 0xff,
          green = color ushr 8 and 0xff,
          blue = color and 0xff,
          alpha = color ushr 24 and 0xff,
        )
      }
    }

    override fun close() {
      try {
        val _ = runCatching { egl.withCurrent { destination.close() } }
      } finally {
        egl.close()
      }
    }

    companion object {
      fun create(): InteropEglContext {
        val egl = EglTestContext.create(DrawWidth, DrawHeight)
        return try {
          val destination = egl.withCurrent {
            checkNotNull(
              Surface.makeRenderTarget(
                egl.directContext,
                false,
                ImageInfo(DrawWidth, DrawHeight, ColorType.RGBA_8888, ColorAlphaType.PREMUL),
              ),
            ) {
              "Skia could not create the EGL test render target"
            }
          }
          InteropEglContext(egl, destination)
        } catch (error: Throwable) {
          egl.close()
          throw error
        }
      }
    }
  }

  private companion object {
    const val DrawWidth = 320
    const val DrawHeight = 240
    const val ChannelTolerance = 2

    fun near(expected: RgbaPixel, actual: RgbaPixel): Boolean =
      abs(expected.red - actual.red) <= ChannelTolerance &&
        abs(expected.green - actual.green) <= ChannelTolerance &&
        abs(expected.blue - actual.blue) <= ChannelTolerance &&
        abs(expected.alpha - actual.alpha) <= ChannelTolerance

    val TestTimeout = 30.seconds

    val FirstExtent = MapExtent.fromLogical(256, 192, 1.0)
    val SecondExtent = MapExtent.fromLogical(320, 240, 1.0)

    val FirstPixel = RgbaPixel(red = 0x33, green = 0x66, blue = 0x99, alpha = 0xff)
    val SecondPixel = RgbaPixel(red = 0x99, green = 0x33, blue = 0x66, alpha = 0xff)

    val FirstStyle = solidStyle("#336699")
    val SecondStyle = solidStyle("#993366")

    fun solidStyle(color: String) =
      BaseStyle.Json(
        """
        {"version":8,"transition":{"duration":0,"delay":0},"sources":{},"layers":[
          {"id":"background","type":"background","paint":{"background-color":"$color"}}
        ]}
        """,
      )
  }
}
