package org.maplibre.compose.map.internal

import android.graphics.PixelFormat
import android.hardware.HardwareBuffer
import android.hardware.SyncFence
import android.os.Handler
import android.os.Looper
import android.view.SurfaceControl
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.viewinterop.AndroidView
import java.lang.ref.WeakReference
import java.util.concurrent.FutureTask
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import org.maplibre.nativeffi.AcquiredFrameHandle
import org.maplibre.nativeffi.GpuExportKindFlag
import org.maplibre.nativeffi.GpuSync
import org.maplibre.nativeffi.GpuSyncKind
import org.maplibre.nativeffi.getHardwareBuffer

/** The SurfaceView supplies the window hole, clipping and position for its child buffer layer. */
@RequiresApi(33)
@Composable
internal fun AndroidOverlaySurface(
  renderer: MapRenderer,
  backend: MapRenderBackend,
  presentWindow: Boolean,
  onFailure: (Throwable) -> Unit,
  modifier: Modifier = Modifier,
) {
  var started by remember { mutableStateOf(false) }
  ObserveLifecycleStarted(renderer) { started = it }
  Box(modifier) {
    if (!presentWindow || !started) return@Box
    key(renderer, backend) {
      var host by remember { mutableStateOf<MapHostResult.Created?>(null) }
      AndroidView(
        modifier = Modifier.matchParentSize().graphicsLayer(),
        factory = { context ->
          SurfaceView(context).apply {
            holder.setFormat(PixelFormat.TRANSLUCENT)
            holder.addCallback(
              object : SurfaceHolder.Callback {
                override fun surfaceCreated(holder: SurfaceHolder) {
                  // Even the same view can get a new parent layer before the next composition.
                  host = MapHostResult.Created(AndroidOverlayHost(this@apply, backend))
                }

                override fun surfaceChanged(
                  holder: SurfaceHolder,
                  format: Int,
                  width: Int,
                  height: Int,
                ) = Unit

                override fun surfaceDestroyed(holder: SurfaceHolder) {
                  host = null
                }
              },
            )
          }
        },
      )
      host?.let { result ->
        TextureMapSurface(
          renderer = renderer,
          hostResult = result,
          modifier = Modifier.matchParentSize(),
          preparesOnFrame = true,
          onFailure = onFailure,
        )
      }
    }
  }
}

/**
 * The frame callback selects the buffer and publishes its projection before overlay placement.
 * Queue the buffer in that callback too. By the time Compose draws, Android may already have
 * collected the transactions for the window frame.
 */
@RequiresApi(33)
private class AndroidOverlayHost(
  private val view: SurfaceView,
  private val backend: MapRenderBackend,
) : MapHost {
  override val backends = RenderBackendPair(backend, ComposeRenderBackend.OpenGl)
  private val main = Handler(Looper.getMainLooper())
  private val device = AndroidMapDevice(backend)
  private var layer: SurfaceControl? = null
  private var pending: AcquiredFrameHandle? = null
  private val submitted = mutableSetOf<AcquiredFrameHandle>()
  private var position: MapDestination? = null

  override fun acquireFrame(extent: MapExtent) =
    MapFrameAcquisition.Acquired(
      MapFrame(
        ExportedRingTarget(
          device = device,
          exportKinds = GpuExportKindFlag.ANDROID_HARDWARE_BUFFER,
          androidHardwareBufferUsage = HardwareBuffer.USAGE_COMPOSER_OVERLAY.toULong(),
          // One on screen, one queued for a draw, one for MapLibre to render into.
          textureCount = 3u,
          backend = backend,
          extent = extent,
          generation = 1L,
        ),
      ),
    )

  override fun completeProducerAccess(frame: MapFrame) {
    pending?.release(Complete)
    pending = checkNotNull(frame.acquiredFrame)
    frame.acquiredFrame = null
    frame.releaseAfterReads = null
  }

  override fun draw(
    scope: DrawScope,
    target: MapRenderTarget,
    slot: Int,
    destination: MapDestination,
  ): Boolean = true

  override fun present(destination: MapDestination) {
    val frame = pending
    if (frame == null && position == destination) return
    val root = checkNotNull(view.rootSurfaceControl)
    val child =
      layer
        ?: SurfaceControl.Builder()
          .setName("MapLibre Compose map")
          .setParent(view.surfaceControl)
          .setFormat(PixelFormat.RGBA_8888)
          .build()
          .also { layer = it }
    val transaction = SurfaceControl.Transaction()
    try {
      transaction
        .setVisibility(child, true)
        .setPosition(child, destination.left.toFloat(), destination.top.toFloat())
      if (frame != null) {
        frame.getHardwareBuffer().use { buffer ->
          transaction.setBuffer(child, buffer, null) { fence ->
            releaseAfterRead(frame, fence)
          }
        }
        pending = null
        submitted += frame
      }
      // Android 13 holds the transaction until its render-thread callback runs.
      val reference = WeakReference(transaction)
      transaction.addTransactionCommittedListener(view.context.mainExecutor) {
        reference.get()?.close()
      }
      check(root.applyTransactionOnDraw(transaction)) { "Window rejected the map buffer" }
      position = destination
      view.invalidate()
    } catch (error: Throwable) {
      transaction.close()
      throw error
    }
  }

  // The public SyncFence API cannot exchange sync fds with the FFI. Keep the slot acquired
  // until SurfaceFlinger finishes reading it, without blocking the UI thread.
  private fun releaseAfterRead(frame: AcquiredFrameHandle, fence: SyncFence) {
    FenceWaiter.execute {
      val complete = fence.use { !it.isValid || it.awaitForever() }
      main.post {
        // Teardown may already have discarded this frame while we waited.
        if (submitted.remove(frame)) {
          if (complete) frame.release(Complete) else frame.discard()
        }
      }
    }
  }

  override fun completeConsumerAccess() = withRendererAccess {
    pending?.release(Complete)
    pending = null
    // The compositor may still be reading. Discard quarantines these slots until detach.
    submitted.forEach { it.discard() }
    submitted.clear()
  }

  override fun <T> withRendererAccess(action: () -> T): T {
    if (Looper.myLooper() == main.looper) return action()
    return FutureTask(action)
      .also { check(main.post(it)) { "The Android main thread is shutting down" } }
      .get()
  }

  override fun enqueueRenderer(action: () -> Unit): Boolean {
    if (Looper.myLooper() != main.looper) return main.post(action)
    action()
    return true
  }

  override fun close() {
    completeConsumerAccess()
    layer?.let { child ->
      SurfaceControl.Transaction().use { it.reparent(child, null).apply() }
      child.release()
    }
    layer = null
  }

  private companion object {
    val FenceWaiter = Dispatchers.IO.asExecutor()
    val Complete = GpuSync(GpuSyncKind.CPU_COMPLETE)
  }
}
