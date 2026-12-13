@file:OptIn(ExperimentalAtomicApi::class)

package org.maplibre.compose.map.internal

import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.invalidateMeasurement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import org.maplibre.compose.map.extent

/** The platform transaction behind a Compose map surface. Accessed on the Compose thread. */
internal interface ComposeMapSurface {
  val maximumFps: Int?

  /**
   * True when [prepare] and [present] run in the display frame callback, before layout, instead of
   * during measurement. The browser's WebGL surface shares Compose's GL context, so it must finish
   * rendering before Compose starts its own pass. Android must queue the map buffer before the
   * window collects transactions for the draw. Measurement also calls [present] after a resize.
   */
  val preparesOnFrame: Boolean
    get() = false

  /** Connects a node, including reattachment after a temporary [detach]. */
  fun attach(requestFrame: () -> Unit)

  /** Disconnects scheduling without releasing the composition-owned platform resources. */
  fun detach()

  fun setPresentFrames(value: Boolean)

  /**
   * Returns true only when a new image completed. Requests made here belong to the next attempt.
   */
  fun prepare(extent: MapExtent): Boolean

  /**
   * Selects the geometry shared by drawing and overlay projection, even when an image is retained.
   */
  fun present(extent: MapExtent)

  fun draw(scope: DrawScope)

  /** Releases resources when the owning composition is disposed. */
  fun close()
}

/**
 * Frame rate caps for drivers that follow a display frame clock. Each display frame asks [allows]
 * with its frame time, so a cap never makes a map miss a frame that it could draw on, and calls
 * [rendered] only when a frame actually completes.
 *
 * Allowed frames fall on a grid of the cap's period, so that over any span the map draws no more
 * than the cap's rate, give or take one frame. A frame up to a tenth of a period early takes the
 * grid's next point, since frame times carry jitter at the display cadence. A frame a whole period
 * past it, as after an idle spell, starts the grid again.
 */
internal class FrameClockPacer {
  private var next: Long? = null
  private var lastFps: Int? = null

  fun allows(frameTimeNanos: Long, maximumFps: Int?): Boolean {
    val fps = maximumFps?.takeIf { it > 0 } ?: return true
    if (fps != lastFps) return true
    val point = next ?: return true
    val period = 1_000_000_000L / fps
    return frameTimeNanos >= point - period / 10
  }

  /** Records a frame that completed on the display frame at [frameTimeNanos]. */
  fun rendered(frameTimeNanos: Long, maximumFps: Int?) {
    val fps = maximumFps?.takeIf { it > 0 }
    if (fps == null) {
      next = null
      lastFps = null
      return
    }
    val period = 1_000_000_000L / fps
    val point = if (fps == lastFps) next else null
    lastFps = fps
    next =
      when {
        point == null || frameTimeNanos >= point + period -> frameTimeNanos + period
        frameTimeNanos >= point - period / 10 -> point + period
        else -> point
      }
  }
}

/**
 * A wake-up channel carries no work count. Dirtiness is consumed only when preparation starts.
 *
 * Renderers request frames several times a frame, and a channel send is costly on Kotlin/JS, so a
 * request sends a wake only when none waits unreceived.
 */
private class MapFrameRequests : AutoCloseable {
  private val dirty = AtomicBoolean(true)
  private val closed = AtomicBoolean(false)
  private val wakeSent = AtomicBoolean(false)
  private val wakes = Channel<Unit>(Channel.CONFLATED)

  fun request() {
    if (closed.load()) return
    dirty.store(true)
    if (!wakeSent.exchange(true)) wakes.trySend(Unit)
  }

  val pending: Boolean
    get() = dirty.load()

  fun consume(): Boolean = dirty.exchange(false)

  /** Waits for a wake. The waiter checks [pending] after this returns, so a later request sends. */
  suspend fun awaitWake(): Boolean {
    val received = wakes.receiveCatching().isSuccess
    wakeSent.store(false)
    return received
  }

  override fun close() {
    closed.store(true)
    dirty.store(false)
    wakes.close()
  }
}

internal fun Modifier.mapSurface(surface: ComposeMapSurface, presentFrames: Boolean): Modifier =
  then(MapSurfaceElement(surface, presentFrames))

private data class MapSurfaceElement(val surface: ComposeMapSurface, val presentFrames: Boolean) :
  ModifierNodeElement<MapSurfaceNode>() {
  override fun create() = MapSurfaceNode(surface, presentFrames)

  override fun update(node: MapSurfaceNode) {
    node.update(surface, presentFrames)
  }

  override fun InspectorInfo.inspectableProperties() {
    name = "mapSurface"
  }
}

private class MapSurfaceNode(
  private var surface: ComposeMapSurface,
  private var presentFrames: Boolean,
) : Modifier.Node(), LayoutModifierNode, DrawModifierNode {
  private var requests = MapFrameRequests()
  private var pacer = FrameClockPacer()
  private var wakeJob: Job? = null
  private var extent = MapExtent.Empty
  private var permittedFrameTimeNanos: Long? = null

  override fun onAttach() {
    requests = MapFrameRequests()
    pacer = FrameClockPacer()
    extent = MapExtent.Empty
    permittedFrameTimeNanos = null
    val currentRequests = requests
    surface.setPresentFrames(presentFrames)
    surface.attach(currentRequests::request)
    wakeJob = coroutineScope.launch {
      while (currentRequests.awaitWake()) {
        // Draws on the first display frame that the frame rate cap allows.
        while (currentRequests.pending && permittedFrameTimeNanos == null) {
          if (extent.isEmpty) break
          withFrameNanos { frameTimeNanos ->
            val fps = surface.maximumFps
            if (currentRequests.pending && pacer.allows(frameTimeNanos, fps)) {
              if (surface.preparesOnFrame) {
                if (!extent.isEmpty) prepareOnFrame(currentRequests, frameTimeNanos, fps)
              } else {
                permittedFrameTimeNanos = frameTimeNanos
                invalidateMeasurement()
              }
            }
          }
        }
      }
    }
  }

  /**
   * Prepares and presents a frame in the display frame callback, which runs before layout, so
   * overlays placed in this frame read its presentation without measuring the map again.
   */
  private fun prepareOnFrame(requests: MapFrameRequests, frameTimeNanos: Long, fps: Int?) {
    requests.consume()
    Snapshot.withoutReadObservation {
      if (surface.prepare(extent)) pacer.rendered(frameTimeNanos, fps)
      surface.present(extent)
    }
    Snapshot.sendApplyNotifications()
    invalidateDraw()
  }

  fun update(next: ComposeMapSurface, presentFrames: Boolean) {
    this.presentFrames = presentFrames
    if (surface === next) {
      surface.setPresentFrames(presentFrames)
      return
    }
    if (isAttached) onDetach()
    surface = next
    if (isAttached) onAttach()
  }

  override fun onDetach() {
    requests.close()
    wakeJob?.cancel()
    wakeJob = null
    surface.detach()
  }

  override fun MeasureScope.measure(
    measurable: Measurable,
    constraints: Constraints,
  ): MeasureResult {
    val child = measurable.measure(constraints)
    val next = MapExtent.fromPhysical(child.width, child.height, density.toDouble())
    val resized = next != extent
    extent = next
    if (resized) requests.request()
    var attempted = false
    val frameTimeNanos = permittedFrameTimeNanos
    val uncapped = surface.maximumFps?.takeIf { it > 0 } == null
    if (next.isEmpty) {
      permittedFrameTimeNanos = null
    } else if (
      !surface.preparesOnFrame &&
        (frameTimeNanos != null || (resized && uncapped)) &&
        requests.pending
    ) {
      permittedFrameTimeNanos = null
      requests.consume()
      attempted = true
      // Publish before sibling overlays are placed; drawing would be too late.
      if (Snapshot.withoutReadObservation { surface.prepare(next) }) {
        if (frameTimeNanos != null) pacer.rendered(frameTimeNanos, surface.maximumFps)
        else pacer.rendered(0L, null)
      }
    }
    Snapshot.withoutReadObservation { surface.present(next) }
    // Placement readers must observe the projection published during this measurement.
    Snapshot.sendApplyNotifications()
    if (resized || attempted) invalidateDraw()
    return layout(child.width, child.height) { child.place(0, 0) }
  }

  override fun ContentDrawScope.draw() {
    surface.draw(this)
  }
}
