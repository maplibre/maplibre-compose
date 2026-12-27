package org.maplibre.compose.map.internal

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.webgl.WebGLRenderTarget
import androidx.compose.ui.platform.webgl.rememberWebGLRenderTarget
import androidx.compose.ui.unit.IntSize
import kotlin.js.JsAny
import org.maplibre.compose.logging.internal.MapLog
import org.maplibre.compose.map.extent
import web.timers.setTimeout

/**
 * Renders MapLibre into Compose Multiplatform's shared [WebGLRenderTarget] before layout, then
 * draws the texture with [WebGLRenderTarget.painter].
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun WebComposeMapSurface(
  renderer: MapRenderer,
  presentFrames: Boolean,
  modifier: Modifier = Modifier,
) {
  val sizes = remember(renderer) { WebGlTargetSizes() }
  // Resizing a WebGLRenderTarget invalidates its painter. Keep the displayed target in
  // composition until its replacement has a frame, then let Compose dispose it.
  val target = sizes.active.map { size -> key(size) { rememberWebGLRenderTarget(size) } }.last()
  val controller =
    remember(renderer, target?.webGLContext) {
      if (target != null) {
        WebGlComposeSurfaceController(renderer, sizes)
      } else {
        DetachedWebComposeSurfaceController(renderer)
      }
    }
  if (controller is WebGlComposeSurfaceController && target != null) {
    val size = sizes.active.last()
    SideEffect { controller.useTarget(target, size) }
  }
  DisposableEffect(controller) { onDispose { controller.close() } }
  Box(modifier.onSizeChanged(sizes::resize).mapSurface(controller, presentFrames))
}

/** Finish one replacement before starting another, skipping intervening layout sizes. */
private class WebGlTargetSizes {
  private var latest = IntSize.Zero
  var active by mutableStateOf(listOf(IntSize.Zero))
    private set

  fun resize(size: IntSize) {
    if (size.width == 0 || size.height == 0) return
    latest = size
    if (active.size == 1 && active.first() != size) active = listOf(active.first(), size)
  }

  fun prepared(size: IntSize) {
    if (size != active.last() || size == active.first()) return
    active = if (size == latest) listOf(size) else listOf(size, latest)
  }
}

/** The frame scheduling and host session that both browser surfaces share. */
private abstract class WebComposeSurfaceController(protected val renderer: MapRenderer) :
  ComposeMapSurface, MapHostSession {
  private var wake: () -> Unit = {}
  private var attached = false
  protected var closed = false
    private set

  protected var presentFrames = true
    private set

  override val isClosed: Boolean
    get() = closed

  override val maximumFps: Int?
    get() = renderer.maximumFps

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

  /** Stops frame requests and returns whether this call closed the controller. */
  protected fun markClosed(): Boolean {
    if (closed) return false
    closed = true
    wake = {}
    return true
  }
}

@OptIn(ExperimentalComposeUiApi::class)
private class WebGlComposeSurfaceController(
  renderer: MapRenderer,
  private val sizes: WebGlTargetSizes,
) : WebComposeSurfaceController(renderer) {
  private var failed = false
  private var target: WebGLRenderTarget? = null
  private var targetSize = IntSize.Zero
  private var generation = 0L
  private var preparedTarget: WebGLRenderTarget? = null
  private var preparedProjection: MapFrameProjection? = null
  private var preparedExtent = MapExtent.Empty
  private var destination = MapDestination(0, 0, 0, 0)
  private val deviceKey = Any()

  fun useTarget(next: WebGLRenderTarget, size: IntSize) {
    if (target === next || size == IntSize.Zero) return
    target = next
    targetSize = size
    generation++
    requestFrame()
  }

  override fun prepare(extent: MapExtent, allowRender: Boolean): Boolean {
    val target = target ?: return false
    if (failed || closed || extent.isEmpty) return false
    return try {
      val renderExtent =
        MapExtent.fromPhysical(targetSize.width, targetSize.height, extent.scaleFactor)
      var result: FrameResult = FrameResult.AwaitUpdate
      val rendered = target.render {
        val frameTarget =
          WebGlBorrowedRenderTarget(
            gl = target.webGLContext,
            texture = target.webGlTexture,
            extent = renderExtent,
            generation = generation,
            deviceKey = deviceKey,
            onGlStateMutated = { if (!closed) target.markGLStateStale() },
          )
        result = renderer.render(this, MapFrame(frameTarget), captureProjection = true)
      }
      if (!rendered) {
        requestFrame()
        return false
      }
      when (val outcome = result) {
        is FrameResult.Rendered -> {
          preparedTarget = target
          preparedProjection = outcome.projection
          preparedExtent = renderExtent
          sizes.prepared(targetSize)
          true
        }
        FrameResult.AwaitUpdate -> false
      }
    } catch (error: Throwable) {
      failed = true
      clearPrepared()
      MapLog.e(error) { "The browser map failed while preparing a frame" }
      runCatching { renderer.close() }.onFailure { MapLog.e(it) { "The map failed to close" } }
      false
    }
  }

  private val hasPreparedFrame: Boolean
    get() = presentFrames && preparedTarget != null

  override fun present(extent: MapExtent) {
    if (closed || failed || extent.isEmpty || !hasPreparedFrame) {
      renderer.presentFrame(null, MapDestination(0, 0, 0, 0), 1.0)
      return
    }
    val source = preparedProjection?.anchor ?: preparedExtent.centerPresentationAnchor()
    val anchor = if (extent == preparedExtent) source else renderer.presentationAnchor(extent)
    destination =
      MapDestination(
        left = anchor.x - source.x,
        top = anchor.y - source.y,
        width = preparedExtent.physicalWidth,
        height = preparedExtent.physicalHeight,
      )
    renderer.presentFrame(preparedProjection, destination, extent.scaleFactor)
  }

  override fun draw(scope: DrawScope) {
    val frame = preparedTarget ?: return
    if (!presentFrames) return
    with(scope) {
      clipRect {
        translate(destination.left.toFloat(), destination.top.toFloat()) {
          with(frame.painter) {
            draw(Size(destination.width.toFloat(), destination.height.toFloat()))
          }
        }
      }
    }
  }

  override fun close() {
    if (!markClosed()) return
    clearPrepared()
    runCatching { renderer.onSurfaceLost(this) }
      .onFailure { MapLog.e(it) { "The browser map failed to release its surface" } }
    target?.markGLStateStale()
  }

  private fun clearPrepared() {
    preparedTarget = null
    preparedProjection = null
  }
}

/**
 * The surface when Compose has no WebGL context, as in Compose UI tests without a browser canvas.
 * The map renders into a private `OffscreenCanvas` that nothing draws.
 */
private class DetachedWebComposeSurfaceController(
  renderer: MapRenderer,
) : WebComposeSurfaceController(renderer) {
  private var canvas: JsAny? = null
  private var preparedProjection: MapFrameProjection? = null

  override fun prepare(extent: MapExtent, allowRender: Boolean): Boolean {
    if (closed || extent.isEmpty) return false
    val targetCanvas =
      canvas
        ?: createOffscreenCanvas(extent.physicalWidth, extent.physicalHeight).also { canvas = it }
    val frame = MapFrame(WebCanvasRenderTarget(targetCanvas, extent, generation = 1L))
    return when (val outcome = renderer.render(this, frame, captureProjection = true)) {
      is FrameResult.Rendered -> {
        preparedProjection = outcome.projection
        true
      }
      FrameResult.AwaitUpdate -> false
    }
  }

  override fun present(extent: MapExtent) {
    val projection = preparedProjection?.takeIf { !closed && presentFrames && !extent.isEmpty }
    if (projection == null) {
      renderer.presentFrame(null, MapDestination(0, 0, 0, 0), 1.0)
      return
    }
    renderer.presentFrame(
      projection,
      MapDestination(0, 0, extent.physicalWidth, extent.physicalHeight),
      extent.scaleFactor,
    )
  }

  override fun draw(scope: DrawScope) = Unit

  override fun close() {
    if (!markClosed()) return
    preparedProjection = null
    runCatching { renderer.onSurfaceLost(this) }
      .onFailure { MapLog.e(it) { "The detached browser map failed to release its surface" } }
    canvas = null
  }
}

private fun createOffscreenCanvas(width: Int, height: Int): JsAny =
  js("new OffscreenCanvas(Math.max(1, width), Math.max(1, height))")
