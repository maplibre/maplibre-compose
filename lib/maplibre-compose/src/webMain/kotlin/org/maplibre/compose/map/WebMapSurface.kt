package org.maplibre.compose.map

import js.numbers.JsNumbers.toKotlinDouble
import kotlin.js.JsAny
import org.maplibre.compose.mlnffi.ComposeRenderBackend
import org.maplibre.compose.mlnffi.MapRenderBackend
import org.maplibre.compose.mlnffi.MlnFfiFrameResult
import org.maplibre.compose.mlnffi.MlnFfiMapFrame
import org.maplibre.compose.mlnffi.MlnFfiMapHostSession
import org.maplibre.compose.mlnffi.MlnFfiMapRenderer
import org.maplibre.compose.mlnffi.RenderBackendPair
import org.maplibre.compose.mlnffi.WebCanvasRenderTarget
import web.animations.cancelAnimationFrame
import web.animations.requestAnimationFrame
import web.cssom.matchMedia
import web.dom.document
import web.events.EventHandler
import web.html.HTMLCanvasElement
import web.html.HTMLElement
import web.resize.ResizeObserver
import web.timers.setTimeout

/** Owns the DOM canvas and frame requests for standalone [WebMapPresentation]. */
internal class WebMapSurface(
  private val onDensityChanged: (Float) -> Unit,
  private val onFailure: (Throwable) -> Unit,
) : MlnFfiMapHostSession, AutoCloseable {
  val element: HTMLElement = document.createElement("div").unsafeCast<HTMLElement>()
  private val canvas: HTMLCanvasElement =
    document.createElement("canvas").unsafeCast<HTMLCanvasElement>()
  private var renderer: MlnFfiMapRenderer? = null
  private var frame: web.animations.FrameRequestId? = null
  private val pacer = FrameClockPacer()
  private var closed = false
  private var host: HTMLElement? = null
  private var extent = MapExtent.fromLogical(1, 1, browserPixelRatio())
  private var hasSize = false
  private var presentFrames = false
  private var hasPresentedFrame = false
  private var canvasGeneration = 1L
  private val observer = ResizeObserver { _, _ -> resize() }
  private var resolution = matchMedia(resolutionQuery(browserPixelRatio()))

  override val isClosed: Boolean
    get() = closed

  override val backends: RenderBackendPair =
    RenderBackendPair(MapRenderBackend.OpenGl, ComposeRenderBackend.OpenGl)

  var isActive: Boolean = true
    set(value) {
      field = value
      if (value) requestFrame() else cancelFrame()
    }

  override val drawsFrames: Boolean
    get() = isActive

  init {
    element.style.overflow = "hidden"
    element.style.width = "100%"
    element.style.height = "100%"
    canvas.style.width = "100%"
    canvas.style.height = "100%"
    canvas.style.display = "block"
    element.appendChild(canvas)
    installContextListeners(
      canvas,
      onLost = { renderer?.onSurfaceLost(this) },
      onRestored = {
        canvasGeneration++
        renderer?.onSurfaceAvailable(this)
        requestFrame()
      },
    )
    park()
    resolution.onchange = EventHandler { updateResolution() }
  }

  fun connect(renderer: MlnFfiMapRenderer) {
    if (closed) return
    val previous = this.renderer
    if (previous != null && previous !== renderer) {
      runCatching { previous.onSurfaceLost(this) }
    }
    this.renderer = renderer
    renderer.onSurfaceAvailable(this)
    if (hasSize) renderer.onSurfaceChanged(extent)
    requestFrame()
  }

  fun disconnect(renderer: MlnFfiMapRenderer) {
    if (this.renderer !== renderer) return
    this.renderer = null
    runCatching { renderer.onSurfaceLost(this) }
  }

  fun attach(container: HTMLElement) {
    observer.disconnect()
    host = container
    container.appendChild(element)
    element.style.position = "relative"
    element.style.left = "0"
    element.style.top = "0"
    observer.observe(container)
    resize()
  }

  fun detach() {
    observer.disconnect()
    host = null
    hasSize = false
    park()
    updateVisibility()
  }

  fun showFrames(value: Boolean) {
    if (presentFrames == value) return
    presentFrames = value
    if (!value) hasPresentedFrame = false
    updateVisibility()
    requestFrame()
  }

  private fun park() {
    element.style.position = "fixed"
    element.style.left = "-100000px"
    element.style.top = "0"
    element.style.visibility = "hidden"
    document.body.appendChild(element)
  }

  private fun resize() {
    if (closed) return
    val host = host
    hasSize = host != null && host.clientWidth > 0 && host.clientHeight > 0
    val scale = browserPixelRatio()
    extent =
      if (host != null && hasSize) {
        MapExtent.fromLogical(host.clientWidth, host.clientHeight, scale)
      } else {
        MapExtent.fromLogical(extent.width, extent.height, scale)
      }
    onDensityChanged(extent.scaleFactor.toFloat())
    renderer?.onSurfaceChanged(extent)
    updateVisibility()
    requestFrame()
  }

  private fun updateResolution() {
    resolution.onchange = null
    resolution = matchMedia(resolutionQuery(browserPixelRatio()))
    resolution.onchange = EventHandler { updateResolution() }
    resize()
  }

  private fun updateVisibility() {
    element.style.visibility = if (hasSize && hasPresentedFrame) "inherit" else "hidden"
  }

  override fun requestFrame() {
    if (closed || !isActive || frame != null || renderer == null) return
    frame = requestAnimationFrame { time ->
      frame = null
      if (!closed && isActive) {
        try {
          val currentRenderer = renderer ?: return@requestAnimationFrame
          val frameTimeNanos = (time.toKotlinDouble() * 1_000_000).toLong()
          val fps = currentRenderer.maximumFps
          if (!pacer.allows(frameTimeNanos, fps)) {
            requestFrame()
            return@requestAnimationFrame
          }
          val target = WebCanvasRenderTarget(canvas, extent, canvasGeneration)
          when (currentRenderer.render(this, MlnFfiMapFrame(target), captureProjection = false)) {
            is MlnFfiFrameResult.Rendered -> {
              pacer.rendered(frameTimeNanos, fps)
              if (presentFrames) {
                hasPresentedFrame = true
                updateVisibility()
              }
            }
            MlnFfiFrameResult.RetryNextFrame -> requestFrame()
            MlnFfiFrameResult.AwaitUpdate -> Unit
          }
        } catch (error: Throwable) {
          onFailure(error)
        }
      }
    }
  }

  override fun enqueueRenderer(action: () -> Unit): Boolean {
    if (closed) return false
    setTimeout({ if (!closed) action() }, 0)
    return true
  }

  override fun <T> withRendererAccess(action: () -> T): T = action()

  private fun cancelFrame() {
    frame?.let(::cancelAnimationFrame)
    frame = null
  }

  override fun close() {
    if (closed) return
    closed = true
    cancelFrame()
    observer.disconnect()
    resolution.onchange = null
    val current = renderer
    renderer = null
    host = null
    runCatching { current?.onSurfaceLost(this) }
    element.remove()
  }
}

internal fun browserPixelRatio(): Double = js("window.devicePixelRatio")

private fun resolutionQuery(density: Double): web.cssom.MediaQuery =
  js("'(resolution: ' + density + 'dppx)'")

private fun installContextListeners(
  canvas: JsAny,
  onLost: () -> Unit,
  onRestored: () -> Unit,
): Unit =
  js(
    """{
      canvas.addEventListener('webglcontextlost', (e) => { e.preventDefault(); onLost(); });
      canvas.addEventListener('webglcontextrestored', () => onRestored());
    }""",
  )
