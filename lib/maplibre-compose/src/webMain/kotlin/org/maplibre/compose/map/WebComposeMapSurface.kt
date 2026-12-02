package org.maplibre.compose.map

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.webgl.WebGLRenderTarget
import androidx.compose.ui.platform.webgl.rememberWebGLRenderTarget
import androidx.compose.ui.unit.IntSize
import kotlin.js.JsAny
import org.maplibre.compose.logging.MapLog
import org.maplibre.compose.mlnffi.ComposeRenderBackend
import org.maplibre.compose.mlnffi.MapRenderBackend
import org.maplibre.compose.mlnffi.MlnFfiFrameResult
import org.maplibre.compose.mlnffi.MlnFfiMapDestination
import org.maplibre.compose.mlnffi.MlnFfiMapFrame
import org.maplibre.compose.mlnffi.MlnFfiMapFrameProjection
import org.maplibre.compose.mlnffi.MlnFfiMapHostSession
import org.maplibre.compose.mlnffi.MlnFfiMapRenderer
import org.maplibre.compose.mlnffi.RenderBackendPair
import org.maplibre.compose.mlnffi.WebCanvasRenderTarget
import org.maplibre.compose.mlnffi.WebGlBorrowedRenderTarget
import web.timers.setTimeout

/**
 * Renders MapLibre Native FFI into Compose Multiplatform's shared [WebGLRenderTarget] before
 * layout, then draws the adopted texture with [WebGLRenderTarget.painter].
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun WebComposeMapSurface(
  renderer: MlnFfiMapRenderer,
  modifier: Modifier,
  logger: MapLog?,
  presentFrames: Boolean,
) {
  var physicalSize by remember { mutableStateOf(IntSize.Zero) }
  val target = rememberWebGLRenderTarget(physicalSize)
  val controller =
    remember(renderer, target) {
      if (target != null) {
        WebGlComposeSurfaceController(renderer, target, logger)
      } else {
        DetachedWebComposeSurfaceController(renderer, logger)
      }
    }
  if (controller is WebGlComposeSurfaceController) {
    SideEffect { controller.requestedSize = physicalSize }
  }
  DisposableEffect(controller) { onDispose { controller.close() } }
  Box(modifier.onSizeChanged { physicalSize = it }.mapSurface(controller, presentFrames))
}

@OptIn(ExperimentalComposeUiApi::class)
private class WebGlComposeSurfaceController(
  private val renderer: MlnFfiMapRenderer,
  private val target: WebGLRenderTarget,
  private val logger: MapLog?,
) : ComposeMapSurface, MlnFfiMapHostSession {
  private var wake: () -> Unit = {}
  private var attached = false
  private var closed = false
  private var failed = false
  private var presentFrames = true
  private var preparedGeneration = -1
  private var preparedProjection: MlnFfiMapFrameProjection? = null
  private var preparedExtent: MapExtent = MapExtent.Empty
  private val deviceKey = Any()

  /** Mirrors the size last committed to [target] by [rememberWebGLRenderTarget]. */
  var requestedSize: IntSize = IntSize.Zero

  override val isClosed: Boolean
    get() = closed

  override val backends: RenderBackendPair =
    RenderBackendPair(MapRenderBackend.OpenGl, ComposeRenderBackend.OpenGl)

  override val maximumFps: Int?
    get() = renderer.maximumFps

  override val preparesOnFrame: Boolean = true

  init {
    target.onTextureWillBeInvalidated = {
      preparedGeneration = -1
      preparedProjection?.close()
      preparedProjection = null
    }
  }

  override fun requestFrame() {
    if (!closed) wake()
  }

  override fun enqueueRenderer(action: () -> Unit): Boolean {
    if (closed) return false
    setTimeout({ if (!closed) action() }, 0)
    return true
  }

  override fun <T> withRendererAccess(action: () -> T): T = action()

  override fun setPresentFrames(value: Boolean) {
    if (presentFrames == value) return
    presentFrames = value
    requestFrame()
  }

  override fun attach(requestFrame: () -> Unit) {
    wake = requestFrame
    if (!attached) {
      attached = true
      renderer.onSurfaceAvailable(this)
    }
    requestFrame()
  }

  override fun detach() {
    wake = {}
  }

  override fun prepare(extent: MapExtent): Boolean {
    if (failed || closed || extent.isEmpty) return false
    // Wait until Compose commits the matching target size before calling target.render.
    if (
      requestedSize.width != extent.physicalWidth || requestedSize.height != extent.physicalHeight
    ) {
      return false
    }
    return try {
      var result: MlnFfiFrameResult = MlnFfiFrameResult.AwaitUpdate
      var renderedGeneration = -1
      val rendered = target.render {
        if (
          target.size.width != extent.physicalWidth || target.size.height != extent.physicalHeight
        ) {
          return@render
        }
        renderedGeneration = target.generation
        val frameTarget =
          WebGlBorrowedRenderTarget(
            gl = target.webGLContext,
            texture = target.webGlTexture,
            extent = extent,
            generation = renderedGeneration.toLong(),
            deviceKey = deviceKey,
            onGlStateMutated = { if (!closed) target.markGLStateStale() },
          )
        result = renderer.render(this, MlnFfiMapFrame(frameTarget), captureProjection = true)
      }
      if (!rendered) {
        requestFrame()
        return false
      }
      when (val outcome = result) {
        is MlnFfiFrameResult.Rendered -> {
          preparedProjection?.close()
          preparedProjection = outcome.projection
          preparedExtent = extent
          preparedGeneration = renderedGeneration
          true
        }
        MlnFfiFrameResult.AwaitUpdate -> false
        MlnFfiFrameResult.RetryNextFrame -> {
          requestFrame()
          false
        }
      }
    } catch (error: Throwable) {
      failed = true
      preparedGeneration = -1
      preparedProjection?.close()
      preparedProjection = null
      logger?.e(error) { "The browser map failed while preparing a frame" }
      runCatching { renderer.close() }.onFailure { logger?.e(it) { "The map failed to close" } }
      false
    }
  }

  override fun present(extent: MapExtent) {
    val ready =
      !closed &&
        !failed &&
        presentFrames &&
        !extent.isEmpty &&
        preparedGeneration == target.generation &&
        preparedGeneration > 0
    if (!ready) {
      renderer.presentFrame(null, MlnFfiMapDestination(0, 0, 0, 0), 1.0)
      return
    }
    val destination =
      MlnFfiMapDestination(
        left = 0,
        top = 0,
        width = preparedExtent.physicalWidth,
        height = preparedExtent.physicalHeight,
      )
    renderer.presentFrame(preparedProjection, destination, extent.scaleFactor)
  }

  override fun draw(scope: DrawScope) {
    with(scope) {
      if (presentFrames && preparedGeneration == target.generation && preparedGeneration > 0) {
        with(target.painter) { draw(size) }
      } else {
        drawRect(Color.Transparent)
      }
    }
  }

  override fun close() {
    if (closed) return
    closed = true
    wake = {}
    target.onTextureWillBeInvalidated = null
    preparedGeneration = -1
    preparedProjection?.close()
    preparedProjection = null
    runCatching { renderer.onSurfaceLost(this) }
      .onFailure { logger?.e(it) { "The browser map failed to release its surface" } }
    target.markGLStateStale()
  }
}

/**
 * Fallback surface when Compose runs without a WebGL host (for example in headless Compose UI
 * tests): renders into a private `OffscreenCanvas` so lifecycle, style, and query contracts still
 * execute.
 */
private class DetachedWebComposeSurfaceController(
  private val renderer: MlnFfiMapRenderer,
  private val logger: MapLog?,
) : ComposeMapSurface, MlnFfiMapHostSession {
  private var wake: () -> Unit = {}
  private var attached = false
  private var closed = false
  private var presentFrames = true
  private var canvas: JsAny? = null
  private var preparedProjection: MlnFfiMapFrameProjection? = null

  override val isClosed: Boolean
    get() = closed

  override val backends: RenderBackendPair =
    RenderBackendPair(MapRenderBackend.OpenGl, ComposeRenderBackend.OpenGl)

  override val maximumFps: Int?
    get() = renderer.maximumFps

  override val preparesOnFrame: Boolean = true

  override fun requestFrame() {
    if (!closed) wake()
  }

  override fun enqueueRenderer(action: () -> Unit): Boolean {
    if (closed) return false
    setTimeout({ if (!closed) action() }, 0)
    return true
  }

  override fun <T> withRendererAccess(action: () -> T): T = action()

  override fun setPresentFrames(value: Boolean) {
    if (presentFrames == value) return
    presentFrames = value
    requestFrame()
  }

  override fun attach(requestFrame: () -> Unit) {
    wake = requestFrame
    if (!attached) {
      attached = true
      renderer.onSurfaceAvailable(this)
    }
    requestFrame()
  }

  override fun detach() {
    wake = {}
  }

  override fun prepare(extent: MapExtent): Boolean {
    if (closed || extent.isEmpty) return false
    val targetCanvas =
      canvas
        ?: createOffscreenCanvas(extent.physicalWidth, extent.physicalHeight).also { canvas = it }
    val frame = MlnFfiMapFrame(WebCanvasRenderTarget(targetCanvas, extent, generation = 1L))
    return when (val outcome = renderer.render(this, frame, captureProjection = true)) {
      is MlnFfiFrameResult.Rendered -> {
        preparedProjection?.close()
        preparedProjection = outcome.projection
        true
      }
      MlnFfiFrameResult.AwaitUpdate -> false
      MlnFfiFrameResult.RetryNextFrame -> {
        requestFrame()
        false
      }
    }
  }

  override fun present(extent: MapExtent) {
    val projection = preparedProjection?.takeIf { !closed && presentFrames && !extent.isEmpty }
    if (projection == null) {
      renderer.presentFrame(null, MlnFfiMapDestination(0, 0, 0, 0), 1.0)
      return
    }
    renderer.presentFrame(
      projection,
      MlnFfiMapDestination(0, 0, extent.physicalWidth, extent.physicalHeight),
      extent.scaleFactor,
    )
  }

  override fun draw(scope: DrawScope) {
    scope.drawRect(Color.Transparent)
  }

  override fun close() {
    if (closed) return
    closed = true
    wake = {}
    preparedProjection?.close()
    preparedProjection = null
    runCatching { renderer.onSurfaceLost(this) }
      .onFailure { logger?.e(it) { "The detached browser map failed to release its surface" } }
    canvas = null
  }
}

private fun createOffscreenCanvas(width: Int, height: Int): JsAny =
  js("new OffscreenCanvas(Math.max(1, width), Math.max(1, height))")
