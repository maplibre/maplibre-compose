@file:OptIn(ExperimentalAtomicApi::class)

package org.maplibre.compose.map.internal

import android.graphics.PixelFormat
import android.hardware.HardwareBuffer
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.AttachedSurfaceControl
import android.view.Choreographer
import android.view.Surface
import android.view.SurfaceControl
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.ViewTreeObserver
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.viewinterop.AndroidView
import java.util.concurrent.Executor
import java.util.concurrent.FutureTask
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import org.maplibre.compose.logging.internal.MapLog
import org.maplibre.nativeffi.AcquiredFrameHandle
import org.maplibre.nativeffi.GpuExportKindFlag
import org.maplibre.nativeffi.GpuSync
import org.maplibre.nativeffi.GpuSyncKind
import org.maplibre.nativeffi.GpuSyncKindFlag
import org.maplibre.nativeffi.RenderCapabilities
import org.maplibre.nativeffi.SurfaceTransactionReleaseToken
import org.maplibre.nativeffi.onPreviousSurfaceBufferRelease
import org.maplibre.nativeffi.setSurfaceBuffer
import org.maplibre.nativeffi.supportsAndroidSurfaceBufferRelease

/**
 * An Android API 34+ map surface that renders into an exported [HardwareBuffer] ring paced natively
 * by `AChoreographer`, hands buffers to SurfaceFlinger with raw `SYNC_FD` fences through a child
 * [SurfaceControl], and coordinates buffer presentation atomically with Compose overlay placement
 * whenever Compose redraws.
 *
 * The host [SurfaceView] supplies the framework's window hole-punch (`Canvas.punchHole`),
 * behind-window z-order, clipping, and parent [SurfaceControl] without dequeuing buffers from its
 * own `BLASTBufferQueue`.
 */
@RequiresApi(34)
@Composable
internal fun AndroidSurfaceControlSurface(
  renderer: MapRenderer,
  selection: AndroidBackendSelection,
  maximumFps: Int?,
  preferredFps: Float?,
  presentWindow: Boolean,
  hasActiveOverlays: () -> Boolean,
  onFailure: (Throwable) -> Unit,
  modifier: Modifier = Modifier,
) {
  val density = LocalDensity.current.density.toDouble()
  key(renderer, selection) {
    val controller = remember {
      AndroidSurfaceControlController(
        renderer = renderer,
        selection = selection,
        maximumFps = maximumFps,
        hasActiveOverlays = hasActiveOverlays,
        onFailure = onFailure,
      )
    }

    SideEffect {
      controller.setMaximumFps(maximumFps)
      controller.setPreferredFps(preferredFps)
      controller.setDensity(density)
      controller.setPresentWindow(presentWindow)
    }

    ObserveLifecycleStarted(controller, controller::setActive)

    DisposableEffect(controller) { onDispose { controller.close() } }

    if (!presentWindow) {
      Box(modifier)
    } else {
      AndroidView(
        // Force a traversal for a replacement SurfaceView that would otherwise wait for another
        // window invalidation. https://issuetracker.google.com/issues/554732248
        modifier = modifier.graphicsLayer(),
        factory = { context ->
          SurfaceView(context).apply {
            holder.setFormat(PixelFormat.TRANSLUCENT)
            holder.addCallback(
              object : SurfaceHolder.Callback {
                override fun surfaceCreated(holder: SurfaceHolder) {
                  controller.surfaceViewAvailable(this@apply)
                }

                override fun surfaceChanged(
                  holder: SurfaceHolder,
                  format: Int,
                  width: Int,
                  height: Int,
                ) {
                  controller.surfaceViewChanged(this@apply, width, height)
                }

                override fun surfaceDestroyed(holder: SurfaceHolder) {
                  controller.surfaceViewDestroyed(this@apply)
                }
              },
            )
          }
        },
        onRelease = { view -> controller.surfaceViewDestroyed(view) },
      )
    }
  }
}

/**
 * Drives a natively paced [ExportedRingTarget] off the Android main thread and presents acquired
 * `AHardwareBuffer` frames on a child [SurfaceControl] with strict `SYNC_FD` synchronization.
 *
 * Threading:
 * - Target lifecycle (`attach`, `resize`, `releaseTarget`, `detach`), `setFramePacing`, and
 *   `acquireFrame` run on a dedicated [HandlerThread] (`renderThread`) so the UI thread never
 *   blocks on GPU setup or teardown.
 * - Projection publishing (`MapRenderer.presentFrame`), `SurfaceControl` transactions, and
 *   `ViewTreeObserver.OnPreDrawListener` run on the Android main thread.
 * - SurfaceFlinger buffer-release callbacks arrive on a Binder thread and immediately return the
 *   consumer `SYNC_FD` to `AcquiredFrameHandle.release` under [bufferLock], with zero CPU waits or
 *   thread-pool bounces.
 */
@RequiresApi(34)
internal class AndroidSurfaceControlController(
  renderer: MapRenderer,
  private val selection: AndroidBackendSelection,
  maximumFps: Int?,
  private val hasActiveOverlays: () -> Boolean,
  private val onFailure: (Throwable) -> Unit,
) : SurfaceController<Unit>(renderer, "Android SurfaceControl", maximumFps), AutoCloseable {

  private data class PendingFrame(
    val frame: AcquiredFrameHandle,
    val extent: MapExtent,
    val projection: MapFrameProjection,
  )

  override val isClosed: Boolean
    get() = closed

  override val producerSyncKinds: GpuSyncKindFlag
    get() = GpuSyncKindFlag.SYNC_FD

  private val usePerBufferRelease = supportsAndroidSurfaceBufferRelease()
  private val device = AndroidMapDevice(selection.backend)
  private val mainHandler = Handler(Looper.getMainLooper())
  private val mainChoreographer = Choreographer.getInstance()
  private val renderThread = HandlerThread("MapLibre-SurfaceControl").apply { start() }
  private val renderHandler = Handler(renderThread.looper)

  // Shared across renderThread (producer) and main thread (consumer).
  private val framePickupScheduled = AtomicBoolean(false)
  private val hasPublishedProjection = AtomicBoolean(false)

  // Lock ordering: always acquire layerLock before bufferLock.
  private val layerLock = Any()
  private var layer: SurfaceControl? = null
  private var layerExtent: MapExtent = MapExtent.Empty
  private var layerGeneration: Long = 0L
  private var inFlightOnDrawTransactions: Int = 0

  // Shared across main thread (submit/teardown), renderThread (direct submit /
  // completeConsumerAccess),
  // and SurfaceFlinger binder thread (release). Never block on mainHandler from renderThread.
  private val bufferLock = Any()
  private val submittedFrames = mutableSetOf<AcquiredFrameHandle>()
  private val releaseTokens = mutableMapOf<AcquiredFrameHandle, SurfaceTransactionReleaseToken>()
  private var displayedFrame: AcquiredFrameHandle? = null
  private var latestFrame: PendingFrame? = null
  private var pendingCommit: PendingFrame? = null

  // Main-thread UI state.
  private var preferredFps: Float? = null
  private var view: SurfaceView? = null
  private var density: Double = 1.0
  private var presentWindow: Boolean = true
  private var viewExtent: MapExtent = MapExtent.Empty
  private var retainedProjection: MapFrameProjection? = null
  private var retainedExtent: MapExtent? = null
  private var lastDestination: MapDestination? = null
  private var hasVisibleFrame: Boolean = false
  private var directFlushScheduled: Boolean = false
  private var geometryDirty: Boolean = false

  private val clearProjectionRunnable = Runnable {
    if (closed || hasActiveOverlays() || hasStagedFrame()) {
      return@Runnable
    }
    retainedProjection = null
    retainedExtent = null
    renderer.presentFrame(null, MapDestination(0, 0, 0, 0), 1.0)
  }

  private val preDrawListener = ViewTreeObserver.OnPreDrawListener {
    if (closed) return@OnPreDrawListener true
    val currentView = view ?: return@OnPreDrawListener true
    if (!presentWindow || !currentView.isAttachedToWindow) return@OnPreDrawListener true
    if (hasPendingCommit() || geometryDirty) {
      // Pre-draw can run without a window draw. Only overlays need to wait for that draw.
      commitPending(currentView, onDraw = hasActiveOverlays())
    }
    true
  }

  private val choreographerCallback = Choreographer.FrameCallback {
    framePickupScheduled.store(false)
    if (closed) return@FrameCallback
    pickupLatestFrameOnMain()
  }

  private val directFlushRunnable = Runnable {
    directFlushScheduled = false
    if (closed) return@Runnable
    val currentView = view ?: return@Runnable
    if (!presentWindow || !currentView.isAttachedToWindow) return@Runnable
    if (hasPendingCommit() || geometryDirty) {
      commitPending(currentView, onDraw = false)
    }
  }

  fun setPreferredFps(fps: Float?) {
    if (preferredFps == fps) return
    preferredFps = fps
    synchronized(layerLock) { layer?.setFrameRate(fps ?: 0f) }
  }

  private fun SurfaceControl.setFrameRate(fps: Float) {
    SurfaceControl.Transaction().use {
      it.setFrameRate(this, fps, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT).apply()
    }
  }

  fun setDensity(density: Double) {
    if (this.density == density) return
    this.density = density
    val currentView = view ?: return
    if (currentView.width > 0 && currentView.height > 0) {
      updateExtent(currentView.width, currentView.height)
    }
  }

  fun setPresentWindow(present: Boolean) {
    if (presentWindow == present) return
    presentWindow = present
    if (!present) {
      clearWindowPresentation()
      onRenderThread { loseSurface() }
    } else {
      val currentView = view ?: return
      if (currentView.width > 0 && currentView.height > 0) {
        updateExtent(currentView.width, currentView.height)
      }
    }
  }

  fun surfaceViewAvailable(surfaceView: SurfaceView) {
    if (closed) return
    if (view !== surfaceView) {
      detachPreDrawListener()
      view = surfaceView
      surfaceView.viewTreeObserver.addOnPreDrawListener(preDrawListener)
    }
    if (surfaceView.width > 0 && surfaceView.height > 0) {
      updateExtent(surfaceView.width, surfaceView.height)
    }
  }

  fun surfaceViewChanged(surfaceView: SurfaceView, width: Int, height: Int) {
    if (closed) return
    if (view !== surfaceView) {
      surfaceViewAvailable(surfaceView)
    }
    if (width <= 0 || height <= 0) return
    geometryDirty = true
    updateExtent(width, height)
    if (retainedProjection != null) {
      publishProjection()
    }
  }

  fun surfaceViewDestroyed(surfaceView: SurfaceView) {
    if (view !== surfaceView) return
    detachPreDrawListener()
    view = null
    viewExtent = MapExtent.Empty
    clearWindowPresentation()
    if (!closed) {
      tearDownOnRenderThread { loseSurface() }
    }
  }

  override fun close() {
    if (closed) return
    detachPreDrawListener()
    view = null
    viewExtent = MapExtent.Empty
    clearWindowPresentation()
    tearDownOnRenderThread {
      if (closed) return@tearDownOnRenderThread
      try {
        detachSurface()
        closed = true
      } catch (error: Throwable) {
        fail("Failed to close the Android SurfaceControl map surface", error)
        throw error
      }
    }
    renderThread.quitSafely()
  }

  override fun isRenderThread(): Boolean = Looper.myLooper() == renderThread.looper

  override fun schedule(action: () -> Unit): Boolean = !closed && renderHandler.post(action)

  override fun <T> runAndWait(action: () -> T): T = postToRenderThread(action).get()

  override fun renderTarget(surface: Unit, extent: MapExtent, generation: Long) =
    ExportedRingTarget(
      device = device,
      exportKinds = GpuExportKindFlag.ANDROID_HARDWARE_BUFFER,
      // While SurfaceFlinger displays one buffer and queues another, the UI can hold both a
      // pending draw and the next frame for pickup. Leave one slot for the renderer.
      textureCount = RingDepth,
      androidHardwareBufferUsage = HardwareBuffer.USAGE_COMPOSER_OVERLAY.toULong(),
      backend = selection.backend,
      extent = extent,
      generation = generation,
    )

  override fun onTargetAttached(capabilities: RenderCapabilities) {
    if (
      capabilities.producerSyncKind != GpuSyncKind.SYNC_FD ||
        GpuSyncKindFlag.SYNC_FD !in capabilities.consumerSyncKinds
    ) {
      throw UnsupportedOperationException(
        "Android SurfaceControl requires SYNC_FD producer and consumer support " +
          "(got producer=${capabilities.producerSyncKind}, consumer=${capabilities.consumerSyncKinds})",
      )
    }
  }

  override fun onAcquiredFrame(
    frame: AcquiredFrameHandle,
    extent: MapExtent,
    projection: MapFrameProjection,
  ) {
    if (!hasActiveOverlays() && tryCommitDirectOnRenderThread(frame, extent, projection)) {
      if (hasPublishedProjection.compareAndSet(true, false)) {
        mainHandler.post(clearProjectionRunnable)
      }
      return
    }
    synchronized(bufferLock) {
      latestFrame?.frame?.release(CpuComplete)
      latestFrame = PendingFrame(frame, extent, projection)
    }
    if (framePickupScheduled.compareAndSet(false, true)) {
      mainChoreographer.postFrameCallback(choreographerCallback)
    }
  }

  override fun completeConsumerAccess() {
    // Acquire layerLock before bufferLock so teardown cannot race an in-flight buffer submission.
    synchronized(layerLock) {
      synchronized(bufferLock) {
        latestFrame?.frame?.release(CpuComplete)
        latestFrame = null
        pendingCommit?.frame?.release(CpuComplete)
        pendingCommit = null
        releaseTokens.values.forEach { it.cancel() }
        releaseTokens.clear()
        submittedFrames.forEach { it.discard() }
        submittedFrames.clear()
        displayedFrame = null
      }
    }
  }

  override fun onTerminalFailure(message: String, error: Throwable, releaseFailure: Throwable?) {
    releaseFailure?.let { MapLog.e(it) { "Failed to release the Android SurfaceControl surface" } }
    mainHandler.post {
      clearWindowPresentation()
      if (releaseFailure == null && selection.fallBackAfterLoss(error)) return@post
      // Do not close the renderer: AndroidMapSurface falls back to direct SurfaceView on it.
      onFailure(IllegalStateException(message, error))
    }
  }

  private fun detachPreDrawListener() {
    view?.viewTreeObserver?.takeIf { it.isAlive }?.removeOnPreDrawListener(preDrawListener)
  }

  private fun hasPendingCommit(): Boolean = synchronized(bufferLock) { pendingCommit != null }

  private fun hasStagedFrame(): Boolean =
    synchronized(bufferLock) { latestFrame != null || pendingCommit != null }

  private fun clearStagedFrame() {
    synchronized(bufferLock) {
      latestFrame?.frame?.release(CpuComplete)
      latestFrame = null
      pendingCommit?.frame?.release(CpuComplete)
      pendingCommit = null
    }
  }

  private fun updateExtent(width: Int, height: Int) {
    if (!presentWindow || view == null) return
    val nextExtent = MapExtent.fromPhysical(width, height, density)
    if (nextExtent == viewExtent) return
    val hadSurface = !viewExtent.isEmpty
    viewExtent = nextExtent
    synchronized(layerLock) { layerExtent = nextExtent }
    onRenderThread {
      if (hadSurface && surface != null) {
        resizeSurface(nextExtent)
      } else {
        attachSurface(nextExtent, Unit)
      }
    }
  }

  private fun pickupLatestFrameOnMain() {
    val currentView = view
    if (currentView == null || !presentWindow || !currentView.isAttachedToWindow) {
      synchronized(bufferLock) {
        latestFrame?.frame?.release(CpuComplete)
        latestFrame = null
      }
      return
    }
    val next =
      synchronized(bufferLock) {
        val staged = latestFrame ?: return
        latestFrame = null
        pendingCommit?.frame?.release(CpuComplete)
        pendingCommit = staged
        staged
      }
    retainedProjection = next.projection
    retainedExtent = next.extent
    publishProjection()
    scheduleDirectFlush()
  }

  private fun publishProjection() {
    val projection = retainedProjection
    val extent = retainedExtent
    val currentExtent = viewExtent
    if (closed || !presentWindow || projection == null || extent == null || currentExtent.isEmpty) {
      hasPublishedProjection.store(false)
      renderer.presentFrame(null, MapDestination(0, 0, 0, 0), 1.0)
      return
    }
    val destination = computeDestination(extent, projection.anchor, currentExtent)
    hasPublishedProjection.store(true)
    Snapshot.withoutReadObservation {
      renderer.presentFrame(projection, destination, currentExtent.scaleFactor)
    }
    Snapshot.sendApplyNotifications()
  }

  private fun scheduleDirectFlush() {
    if (directFlushScheduled) return
    directFlushScheduled = true
    mainHandler.post(directFlushRunnable)
  }

  private fun onDrawTransactionCommitted(generation: Long) {
    val shouldFlush =
      synchronized(layerLock) {
        if (layerGeneration != generation) return
        if (inFlightOnDrawTransactions > 0) inFlightOnDrawTransactions--
        inFlightOnDrawTransactions == 0 && !closed && (hasPendingCommit() || geometryDirty)
      }
    if (shouldFlush) {
      mainHandler.post { if (!closed) scheduleDirectFlush() }
    }
  }

  private fun tryCommitDirectOnRenderThread(
    frame: AcquiredFrameHandle,
    extent: MapExtent,
    projection: MapFrameProjection,
  ): Boolean {
    synchronized(layerLock) {
      val child = layer ?: return false
      if (inFlightOnDrawTransactions > 0 || layerExtent.isEmpty || hasStagedFrame()) return false
      val destination = computeDestination(extent, projection.anchor, layerExtent)
      return submitTransactionLocked(
        child = child,
        destination = destination,
        frame = frame,
        root = null,
        onDraw = false,
      )
    }
  }

  private fun commitPending(currentView: SurfaceView, onDraw: Boolean) {
    val currentExtent = viewExtent
    val projection = retainedProjection
    val extent = retainedExtent
    if (currentExtent.isEmpty || projection == null || extent == null) return
    val root = currentView.rootSurfaceControl ?: return
    val parentControl = currentView.surfaceControl
    if (!parentControl.isValid) return

    val destination = computeDestination(extent, projection.anchor, currentExtent)
    synchronized(layerLock) {
      // Never let a direct apply() overtake an earlier applyTransactionOnDraw() buffer.
      if (!onDraw && inFlightOnDrawTransactions > 0) return
      val child = ensureLayerLocked(parentControl, currentExtent)
      val frameToCommit =
        synchronized(bufferLock) {
          val staged = pendingCommit
          if (staged == null && destination == lastDestination && hasVisibleFrame) {
            geometryDirty = false
            return
          }
          pendingCommit = null
          staged
        }
      if (
        submitTransactionLocked(
          child = child,
          destination = destination,
          frame = frameToCommit?.frame,
          root = root,
          onDraw = onDraw,
        )
      ) {
        hasVisibleFrame = true
        lastDestination = destination
        geometryDirty = false
      }
    }
  }

  private fun submitTransactionLocked(
    child: SurfaceControl,
    destination: MapDestination,
    frame: AcquiredFrameHandle?,
    root: AttachedSurfaceControl?,
    onDraw: Boolean,
  ): Boolean {
    val transaction = SurfaceControl.Transaction()
    var releaseToken: SurfaceTransactionReleaseToken? = null
    var trackedFrame: AcquiredFrameHandle? = null
    var previousFrame: AcquiredFrameHandle? = null
    try {
      transaction
        .setVisibility(child, true)
        .setPosition(child, destination.left.toFloat(), destination.top.toFloat())

      if (frame != null) {
        if (usePerBufferRelease) {
          val added =
            synchronized(bufferLock) {
              if (frame.isClosed) false else submittedFrames.add(frame)
            }
          if (!added) {
            transaction.close()
            return false
          }
          trackedFrame = frame
          val token =
            frame.setSurfaceBuffer(transaction, child) { sync ->
              releaseSubmittedFrame(frame, sync)
            }
          if (token != null) {
            synchronized(bufferLock) {
              if (frame in submittedFrames) {
                releaseTokens[frame] = token
              } else {
                token.cancel()
              }
            }
          }
          releaseToken = token
        } else {
          var added = false
          val prev =
            synchronized(bufferLock) {
              if (frame.isClosed) {
                null
              } else {
                added = true
                submittedFrames.add(frame)
                val prevDisplayed = displayedFrame
                displayedFrame = frame
                prevDisplayed
              }
            }
          if (!added) {
            transaction.close()
            return false
          }
          trackedFrame = frame
          previousFrame = prev
          frame.setSurfaceBuffer(transaction, child)
          if (prev != null) {
            val token =
              transaction.onPreviousSurfaceBufferRelease(child) { sync ->
                releaseSubmittedFrame(prev, sync)
              }
            synchronized(bufferLock) {
              if (prev in submittedFrames) {
                releaseTokens[prev] = token
              } else {
                token.cancel()
              }
            }
            releaseToken = token
          }
        }
      }

      if (onDraw && root != null) {
        val generation = layerGeneration
        inFlightOnDrawTransactions++
        var submitted = false
        try {
          transaction.addTransactionCommittedListener(DirectExecutor) {
            onDrawTransactionCommitted(generation)
          }
          if (!root.applyTransactionOnDraw(transaction)) {
            transaction.apply()
          }
          submitted = true
        } finally {
          if (!submitted && inFlightOnDrawTransactions > 0) {
            inFlightOnDrawTransactions--
          }
        }
      } else {
        transaction.apply()
      }
      transaction.close()
      return true
    } catch (error: Throwable) {
      releaseToken?.cancel()
      if (trackedFrame != null) {
        synchronized(bufferLock) {
          releaseTokens.remove(trackedFrame)
          previousFrame?.let { releaseTokens.remove(it) }
          if (!usePerBufferRelease && displayedFrame === trackedFrame) {
            displayedFrame = previousFrame
          }
          if (submittedFrames.remove(trackedFrame)) {
            trackedFrame.release(CpuComplete)
          }
        }
      }
      transaction.close()
      onRenderThread { fail("Failed to present Android SurfaceControl buffer", error) }
      return false
    }
  }

  private fun releaseSubmittedFrame(frame: AcquiredFrameHandle, sync: GpuSync): Boolean =
    synchronized(bufferLock) {
      releaseTokens.remove(frame)
      if (!submittedFrames.remove(frame)) return false
      if (displayedFrame === frame) displayedFrame = null
      try {
        frame.release(sync)
        true
      } catch (error: Throwable) {
        MapLog.d(error) { "Failed to release Android SurfaceControl frame with $sync; discarding" }
        val _ = runCatching { frame.discard() }
        false
      }
    }

  private fun ensureLayerLocked(
    parentControl: SurfaceControl,
    extent: MapExtent,
  ): SurfaceControl {
    layerExtent = extent
    return layer
      ?: SurfaceControl.Builder()
        .setName("MapLibre Compose map")
        .setParent(parentControl)
        .setFormat(PixelFormat.RGBA_8888)
        .build()
        .also { child ->
          layer = child
          preferredFps?.let { child.setFrameRate(it) }
        }
  }

  private fun clearWindowPresentation() {
    clearStagedFrame()
    retainedProjection = null
    retainedExtent = null
    lastDestination = null
    hasVisibleFrame = false
    geometryDirty = false
    hasPublishedProjection.store(false)
    renderer.presentFrame(null, MapDestination(0, 0, 0, 0), 1.0)
    synchronized(layerLock) {
      layerGeneration++
      inFlightOnDrawTransactions = 0
      layer?.let { child ->
        SurfaceControl.Transaction().use { it.reparent(child, null).apply() }
        child.release()
      }
      layer = null
      layerExtent = MapExtent.Empty
    }
  }

  private fun computeDestination(
    renderedExtent: MapExtent,
    sourceAnchor: MapPresentationAnchor,
    currentExtent: MapExtent,
  ): MapDestination {
    if (renderedExtent == currentExtent) {
      return MapDestination(0, 0, renderedExtent.physicalWidth, renderedExtent.physicalHeight)
    }
    val destinationAnchor =
      MapPresentationAnchor(
        x = currentExtent.physicalWidth / 2 + sourceAnchor.x - renderedExtent.physicalWidth / 2,
        y = currentExtent.physicalHeight / 2 + sourceAnchor.y - renderedExtent.physicalHeight / 2,
      )
    return MapDestination(
      left = destinationAnchor.x - sourceAnchor.x,
      top = destinationAnchor.y - sourceAnchor.y,
      width = renderedExtent.physicalWidth,
      height = renderedExtent.physicalHeight,
    )
  }

  private fun onRenderThread(action: () -> Unit) {
    if (isRenderThread()) action() else schedule(action)
  }

  private fun <T> tearDownOnRenderThread(action: () -> T): T {
    if (isRenderThread()) return action()
    holdUpdatesForTeardown()
    return postToRenderThread {
      resumeUpdatesAfterTeardown()
      action()
    }
      .get()
  }

  private fun <T> postToRenderThread(action: () -> T): FutureTask<T> =
    FutureTask(action).also {
      check(renderHandler.post(it)) { "The Android SurfaceControl render thread is shutting down" }
    }

  private companion object {
    const val RingDepth = 5u
    val CpuComplete = GpuSync(GpuSyncKind.CPU_COMPLETE)
    val DirectExecutor = Executor { it.run() }
  }
}
