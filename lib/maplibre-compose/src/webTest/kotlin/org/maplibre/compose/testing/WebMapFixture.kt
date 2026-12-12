package org.maplibre.compose.testing

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.registerSkikoComposeImplementation
import androidx.compose.ui.unit.LayoutDirection
import js.date.Date
import js.numbers.JsNumbers.toKotlinDouble
import kotlin.js.JsAny
import kotlin.js.JsArray
import kotlin.js.JsNumber
import kotlin.js.Promise
import kotlin.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asPromise
import kotlinx.coroutines.async
import kotlinx.coroutines.await
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.jetbrains.skiko.wasm.onWasmReady
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.map.MapEvent
import org.maplibre.compose.map.MapRuntime
import org.maplibre.compose.map.createMapRuntime
import org.maplibre.compose.map.internal.ComposeRenderBackend
import org.maplibre.compose.map.internal.FrameResult
import org.maplibre.compose.map.internal.MapExtent
import org.maplibre.compose.map.internal.MapFrame
import org.maplibre.compose.map.internal.MapHostSession
import org.maplibre.compose.map.internal.MapRenderBackend
import org.maplibre.compose.map.internal.MapSession
import org.maplibre.compose.map.internal.MapStateCallbacks
import org.maplibre.compose.map.internal.RenderBackendPair
import org.maplibre.compose.map.internal.WebCanvasRenderTarget
import org.maplibre.compose.network.MapResourceProvider
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.StyleLoadState
import org.maplibre.compose.style.internal.StyleBinding
import org.maplibre.compose.style.internal.StyleSnapshot
import web.dom.document
import web.html.HTMLCanvasElement
import web.timers.setTimeout

/** A browser [MapSession] rendering into a private WebGL2 canvas, driven frame by frame. */
internal class WebMapFixture(private var extent: MapExtent) : MapFixture {
  private val recorder = RecordingMapCallbacks()
  private val runtime = createMapRuntime()
  override val state =
    runtime.createMapState(
      cameraPosition = CameraPosition(zoom = 0.0),
      baseStyle = BaseStyle.Empty,
    )
  private val mlnSession =
    MapSession(
      owner = runtime.engineRuntime,
      lifecycleAuthority = state.lifecycle,
      renderBackend = MapRenderBackend.OpenGl,
      callbacks = recorder,
      layoutDirection = LayoutDirection.Ltr,
    )
  private val token = state.reservePresentation()

  private val canvas: HTMLCanvasElement =
    document.createElement("canvas").unsafeCast<HTMLCanvasElement>().also {
      it.width = extent.physicalWidth.coerceAtLeast(1)
      it.height = extent.physicalHeight.coerceAtLeast(1)
      prepareReadableWebGl2Context(it)
    }

  private var closed = false
  private var hasRendered = false
  private var frameRequested = true

  private val hostSession =
    object : MapHostSession {
      override val isClosed: Boolean
        get() = closed

      override val backends: RenderBackendPair =
        RenderBackendPair(MapRenderBackend.OpenGl, ComposeRenderBackend.OpenGl)

      override fun requestFrame() {
        if (!closed) frameRequested = true
      }

      override fun <T> withRendererAccess(action: () -> T): T = action()

      override fun enqueueRenderer(action: () -> Unit): Boolean {
        if (closed) return false
        setTimeout({ if (!closed) action() }, 0)
        return true
      }
    }

  override val session: MapSession
    get() = mlnSession

  override val style: StyleBinding?
    get() = recorder.style

  override val events: RecordingList<String>
    get() = recorder.events

  override val engineEvents: RecordingList<MapEvent>
    get() = recorder.engineEvents

  override val errors: RecordingList<String>
    get() = recorder.errors

  init {
    recorder.bindState(state)
    mlnSession.beginPresentationAttachment()
    state.publishPresentation(token, mlnSession)
    mlnSession.onSurfaceAvailable(hostSession)
    mlnSession.onSurfaceChanged(extent)
  }

  private fun frame(): Boolean {
    if (closed) return false
    frameRequested = false
    val target = WebCanvasRenderTarget(canvas, extent, generation = 1L)
    return when (mlnSession.render(hostSession, MapFrame(target), captureProjection = false)) {
      is FrameResult.Rendered -> {
        hasRendered = true
        true
      }
      FrameResult.RetryNextFrame -> {
        frameRequested = true
        false
      }
      FrameResult.AwaitUpdate -> false
    }
  }

  override suspend fun loadStyle(style: BaseStyle, timeout: Duration) {
    val styleLoadsBefore = events.count { it == MapFixture.StyleLoaded }
    checkNotNull(state.style.asMutable).baseStyle = style
    if (recorder.style?.isLoaded != true) {
      pumpUntil("style $style to load", timeout) {
        events.count { it == MapFixture.StyleLoaded } > styleLoadsBefore && recorder.style != null
      }
    }
    mlnSession.reconcileStyleRevision(StyleSnapshot.Empty)
    MapStateCallbacks(state).onStyleReady(mlnSession)
    pumpUntil("the loaded style to be ready", timeout) {
      state.style.loadState == StyleLoadState.Ready
    }
  }

  internal fun detachPresentationForTest() {
    state.releasePresentation(token, mlnSession)
  }

  override suspend fun awaitMapReady(timeout: Duration) {
    pumpUntil("the map to render its first frame", timeout) { hasRendered }
  }

  override fun resize(extent: MapExtent) {
    this.extent = extent
    mlnSession.onSurfaceChanged(extent)
    frameRequested = true
  }

  override suspend fun pump(frames: Int) {
    repeat(frames) {
      frame()
      yieldToBrowser()
    }
  }

  override suspend fun pumpUntil(
    description: String,
    timeout: Duration,
    condition: suspend () -> Boolean,
  ) {
    val start = Date.now()
    var frames = 0
    while (!condition()) {
      check(Date.now() - start <= timeout.inWholeMilliseconds) {
        "Timed out after $frames frames waiting for $description. Errors: $errors"
      }
      frame()
      frames++
      yieldToBrowser()
    }
  }

  override suspend fun settle(quiet: Duration, timeout: Duration) {
    val deadline = Date.now() + timeout.inWholeMilliseconds
    var quietSince = Date.now()
    while (Date.now() - quietSince < quiet.inWholeMilliseconds) {
      check(Date.now() <= deadline) {
        "Timed out waiting for the map to stop asking for frames. Errors: $errors"
      }
      if (frameRequested && frame()) quietSince = Date.now()
      yieldToBrowser()
    }
  }

  override suspend fun readPixel(x: Int, y: Int): RgbaPixel {
    awaitMapReady()
    frame()
    val pixels =
      readCanvasPixel(canvas, x, canvas.height - 1 - y).toList().map {
        it.toKotlinDouble().toInt()
      }
    return RgbaPixel(pixels[0], pixels[1], pixels[2], pixels[3])
  }

  override suspend fun <T> awaitWhileRendering(
    description: String,
    timeout: Duration,
    block: suspend () -> T,
  ): T = coroutineScope {
    val work = async { block() }
    pumpUntil(description, timeout) { work.isCompleted }
    work.await()
  }

  override fun closeSession() {
    state.close()
  }

  override fun close() {
    if (closed) return
    closed = true
    mlnSession.onSurfaceLost(hostSession)
    state.close()
    registerWebTestCleanup {
      try {
        state.awaitClosed()
      } finally {
        try {
          runtime.close()
          runtime.awaitClosed()
        } finally {
          loseWebGlContext(canvas)
        }
      }
    }
  }
}

private val webTestCleanups = mutableListOf<suspend () -> Unit>()

private fun registerWebTestCleanup(cleanup: suspend () -> Unit) {
  webTestCleanups += cleanup
}

internal actual fun createMapFixture(extent: MapExtent): MapFixture = WebMapFixture(extent)

internal actual suspend fun withTestMapRuntime(
  provider: MapResourceProvider?,
  plugins: List<org.maplibre.compose.map.MapPlugin>,
  block: suspend (MapRuntime) -> Unit,
) {
  val runtime = createMapRuntime {
    resourceProvider = provider
    this.plugins = plugins
  }
  try {
    block(runtime)
  } finally {
    withContext(NonCancellable) {
      runtime.close()
      runtime.awaitClosed()
    }
  }
}

/**
 * `Promise` without its parameter: an `expect class` cannot be actualized by a parameterized one.
 */
@JsName("Promise") external class JsPromise : JsAny

actual typealias MapTestResult = JsPromise

@OptIn(InternalComposeUiApi::class)
internal actual fun runMapTest(block: suspend CoroutineScope.() -> Unit): MapTestResult =
  MainScope()
    .async<JsAny?> {
      // Style declarations use a Skia graphics context, even on a map with its own WebGL canvas.
      Promise<JsAny?> { resolve, _ -> onWasmReady { resolve(null) } }.await()
      registerSkikoComposeImplementation()
      try {
        block()
      } finally {
        val pending = webTestCleanups.toList()
        webTestCleanups.clear()
        for (cleanup in pending) {
          cleanup()
        }
      }
      null
    }
    .asPromise()
    .unsafeCast<JsPromise>()

internal actual fun skipMapTest(reason: String): Nothing =
  error("Browser tests must run with the required capabilities: $reason")

private fun prepareReadableWebGl2Context(canvas: HTMLCanvasElement): Unit =
  js(
    """{
      canvas.getContext('webgl2', {
        alpha: true,
        premultipliedAlpha: true,
        antialias: false,
        depth: true,
        stencil: true,
        preserveDrawingBuffer: true,
      });
    }""",
  )

private fun readCanvasPixel(canvas: HTMLCanvasElement, x: Int, y: Int): JsArray<JsNumber> =
  js(
    """{
      const gl = canvas.getContext('webgl2');
      const pixels = new Uint8Array(4);
      gl.readPixels(x, y, 1, 1, gl.RGBA, gl.UNSIGNED_BYTE, pixels);
      return Array.from(pixels);
    }""",
  )

private fun loseWebGlContext(canvas: HTMLCanvasElement): Unit =
  js(
    """{
      const gl = canvas.getContext('webgl2');
      if (gl) {
        const ext = gl.getExtension('WEBGL_lose_context');
        if (ext) ext.loseContext();
      }
    }""",
  )
