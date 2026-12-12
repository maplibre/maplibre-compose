package org.maplibre.compose.map.internal

import androidx.compose.ui.graphics.drawscope.DrawScope
import org.maplibre.nativeffi.AcquiredFrameHandle
import org.maplibre.nativeffi.FramePacingOptions
import org.maplibre.nativeffi.GpuSync
import org.maplibre.nativeffi.GpuSyncKind
import org.maplibre.nativeffi.GpuSyncKindFlag
import org.maplibre.nativeffi.TextureReadbackResult

/** Pixel-aligned destination for a completed render target in a Compose draw scope. */
internal data class MapDestination(
  val left: Int,
  val top: Int,
  val width: Int,
  val height: Int,
) {
  val right: Int
    get() = left + width

  val bottom: Int
    get() = top + height
}

/**
 * One renderable frame produced by a [MapHost].
 *
 * Producer access is valid between [MapHost.acquireFrame] and [MapHost.releaseFrame]. After
 * successful completion, the host keeps [target] presentable until a newer completed target is
 * drawn or the host closes, including across resize.
 */
internal class MapFrame(target: MapRenderTarget) {
  /** The target rendered into. Updated to the acquired extent when an exported ring rounds size. */
  var target: MapRenderTarget = target
    internal set

  /** The index of the texture in [target]'s ring that the acquired frame is in. */
  var slot: Int = 0

  /**
   * The physical size and scale factor the acquired frame actually rendered at, when reported by
   * [AcquiredFrameHandle.getInfo], or null when [target]'s extent applies.
   */
  var renderedExtent: MapExtent? = null

  /**
   * The acquired frame handle for hosts that import exported ring textures in
   * [MapHost.completeProducerAccess]. Valid until [releaseAfterReads] runs.
   */
  var acquiredFrame: AcquiredFrameHandle? = null

  /** The frame's pixels in system memory, for a host that draws from a readback. */
  var pixels: TextureReadbackResult? = null

  /**
   * Native ownership, transferred to the host after rendering. The argument reports whether the
   * consumer finished its GPU reads; false detaches or abandons the session so no draw reuses the
   * frame.
   */
  var releaseAfterReads: ((consumerCompleted: Boolean) -> Unit)? = null
}

/** The explicit outcome of asking a host for a frame. */
internal sealed interface MapFrameAcquisition {
  data class Acquired(val frame: MapFrame) : MapFrameAcquisition

  /** The consumer context does not exist yet; retry without changing recovery state. */
  data object NotReady : MapFrameAcquisition
}

/** How a render session's frames are demanded. */
internal sealed interface FrameDemands {
  /**
   * The session demands its own frames at display refreshes, paced with [options]. Frame passes
   * only take frame results. A pass that finds other options than the session's gives the session
   * the new ones.
   */
  data class Paced(val options: FramePacingOptions) : FrameDemands

  /**
   * The session's redraw wake asks the host for a frame pass, which demands one frame. The host
   * schedules the pass at its next display frame, and the session has one demand at a time, so the
   * host's own clock paces rendering.
   */
  data object OnRedraw : FrameDemands
}

/** The map session's view of its host, handed to [MapRenderer.onSurfaceAvailable]. */
internal interface MapHostSession {
  /** Logical host closure rejects a delayed surface offer before physical teardown finishes. */
  val isClosed: Boolean

  val backends: RenderBackendPair

  /**
   * Who demands the frames of a render session attached to this host. Read on the renderer thread
   * at every frame pass.
   */
  val frameDemands: FrameDemands
    get() = FrameDemands.OnRedraw

  /**
   * Whether the host draws the frames it schedules. A paused host draws none, so the session gets
   * no frame demands until the host asks for a frame again.
   */
  val drawsFrames: Boolean
    get() = true

  /**
   * Producer completion sync kinds accepted by this host. Empty ([GpuSyncKindFlag.NONE]) requests
   * frames whose producer GPU work has already finished on the CPU.
   */
  val producerSyncKinds: GpuSyncKindFlag
    get() = GpuSyncKindFlag.NONE

  /**
   * Ensures the producer rendering represented by [sync] is visible before the host reads the
   * acquired frame. Called on the renderer thread while the acquired frame is live.
   */
  fun awaitProducerSync(sync: GpuSync) {
    check(sync.kind == GpuSyncKind.CPU_COMPLETE) {
      "The host draws only frames whose producer work is complete, not ${sync.kind}"
    }
  }

  /** Asks the host to schedule another frame. Safe to call from any thread; requests coalesce. */
  fun requestFrame()

  /** Finishes consumer reads and releases held native frames before session teardown. */
  fun completeConsumerAccess() {}

  /**
   * Runs [action] with exclusive access to renderer graphics state, making the host's context
   * current if the backend needs it. Re-entrant calls from the renderer thread run directly.
   */
  fun <T> withRendererAccess(action: () -> T): T

  /**
   * Queues [action] for the renderer thread without waiting. Returns false when the host can no
   * longer run it. After rejecting work, the host must still deliver `onSurfaceLost` before
   * destroying its targets or stopping the renderer thread. Re-entrant calls from that thread run
   * directly.
   */
  fun enqueueRenderer(action: () -> Unit): Boolean
}

/**
 * Bridges MapLibre Native's rendering into whatever the platform composites with. A host owns the
 * GPU objects on both sides of the handoff, and serves one map.
 */
internal interface MapHost : AutoCloseable {
  val backends: RenderBackendPair

  /** See [MapHostSession.producerSyncKinds]. */
  val producerSyncKinds: GpuSyncKindFlag
    get() = GpuSyncKindFlag.NONE

  /** See [MapHostSession.awaitProducerSync]. */
  fun awaitProducerSync(sync: GpuSync) {
    check(sync.kind == GpuSyncKind.CPU_COMPLETE) {
      "The host draws only frames whose producer work is complete, not ${sync.kind}"
    }
  }

  /**
   * Acquires the next frame to render into. Returns [MapFrameAcquisition.NotReady] when the
   * consumer graphics context does not exist yet; the caller skips that frame and asks for another
   * without entering failure recovery. Throws when a context exists but no target can be produced.
   * Called before Compose overlay placement. The host must obtain exclusive access to the consumer
   * graphics context when needed; it cannot assume a draw callback made it current.
   */
  fun acquireFrame(extent: MapExtent): MapFrameAcquisition

  /** Runs [action] with the producer side able to render into [frame]'s target. */
  fun <T> withProducerAccess(frame: MapFrame, action: () -> T): T = action()

  /**
   * Signals that the producer finished rendering into [frame]. The implementation must ensure the
   * consumer can safely read the result. Called only when the renderer reported
   * [FrameResult.Rendered].
   */
  fun completeProducerAccess(frame: MapFrame) {}

  /** Finishes consumer reads and releases held native frames before session teardown. */
  fun completeConsumerAccess() {}

  /** Releases ownership that was not transferred to the consumer, including on failure. */
  fun releaseFrame(frame: MapFrame) {
    frame.acquiredFrame = null
    frame.releaseAfterReads?.invoke(true)
    frame.releaseAfterReads = null
  }

  /** Runs [action] with exclusive access to renderer graphics state. */
  fun <T> withRendererAccess(action: () -> T): T = action()

  /**
   * Queues [action] for the renderer thread without waiting. Returns false when the host can no
   * longer run it. Re-entrant calls from the renderer thread run directly.
   */
  fun enqueueRenderer(action: () -> Unit): Boolean {
    action()
    return true
  }

  /**
   * Draws the texture in [slot] of [target] at [destination], clipped in the Compose scene, and
   * returns whether anything was drawn.
   *
   * [target] is the most recently completed target, which may be from an earlier frame if the
   * renderer skipped this one.
   */
  fun draw(
    scope: DrawScope,
    target: MapRenderTarget,
    slot: Int,
    destination: MapDestination,
  ): Boolean
}
