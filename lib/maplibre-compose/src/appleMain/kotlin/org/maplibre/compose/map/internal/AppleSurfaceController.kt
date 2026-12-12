package org.maplibre.compose.map.internal

import kotlin.concurrent.Volatile
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.objcPtr
import kotlinx.cinterop.toLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.maplibre.compose.internal.rethrowIfFatal
import org.maplibre.compose.internal.throwCleanupFailures
import org.maplibre.nativeffi.NativePointer
import platform.Foundation.NSThread
import platform.QuartzCore.CAMetalLayer

/**
 * Hosts a map in a `CAMetalLayer` from the main thread; the native Metal worker renders and
 * presents into the layer.
 *
 * The render session demands its own frames at the display's refreshes, within [maximumFps]. When a
 * host supplies a `UIView` or `NSView` (or the layer's delegate is one), pacing follows that view's
 * window display instead of the main display. A frame wake queues a pass on main that only takes
 * the session's frame results.
 *
 * The render session outlives its layer: when the layer goes away or the host becomes inactive, the
 * session only releases its target, and the next layer becomes its new target, so the map keeps its
 * renderer and tiles.
 *
 * Where the platform takes the GPU from an app in the background, the controller also pauses
 * rendering while the scene that shows its layer is inactive, as [observeSceneActivity] reports.
 * The pause lets go of the layer before the scene's notification returns, which is before the app
 * goes to the background, and is separate from the host's activation: the map renders only while
 * both allow it.
 */
internal class AppleSurfaceController(
  renderer: MapRenderer,
  maximumFps: Int? = null,
  private val onFailure: (Throwable) -> Unit,
) : SurfaceRenderLoop<CAMetalLayer>(renderer, "Apple", maximumFps), AutoCloseable {
  override val isClosed: Boolean
    get() = closeRequested

  override val backends = RenderBackendPair(MapRenderBackend.Metal, ComposeRenderBackend.Metal)

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
  private val completion = CompletableDeferred<Result<Unit>>()
  private val cleanupFailures = mutableListOf<Throwable>()
  @Volatile private var closeRequested = false
  private var pacingView: Any? = null
  private val sceneActivity =
    observeSceneActivity({ pacingView ?: surface }) { active -> setPaused(!active) }

  override fun framePacingView(): NativePointer? = surface?.let {
    appleFramePacingView(it, pacingView)
  }

  /** Retains the layer and optional pacing view until native teardown has released them. */
  fun surfaceLayoutChanged(layer: CAMetalLayer, extent: MapExtent, view: Any? = null) {
    enqueueRenderer {
      if (closeRequested) return@enqueueRenderer
      if (layer !== surface) {
        // The render session uses the old layer until it lets go of it.
        loseSurface()
        pacingView = view
        // The new layer's scene may already be inactive, with no notification left to come.
        sceneActivity?.let { setPaused(!it.isActive(view ?: layer)) }
        attachSurface(extent, layer)
      } else {
        pacingView = view
        resizeSurface(extent, reallocates = false)
      }
    }
  }

  /**
   * Releases the layer from the render session and keeps the session for the next layer. A stale
   * loss never detaches its replacement.
   */
  fun surfaceDestroyed(layer: CAMetalLayer): Deferred<Result<Unit>> {
    val detached = CompletableDeferred<Result<Unit>>()
    val accepted = enqueueRenderer {
      val result = runCatching {
        if (surface === layer) {
          loseSurface()
          pacingView = null
        }
      }
        .onFailure(::rethrowIfFatal)
      detached.complete(result)
      result.exceptionOrNull()?.let {
        cleanupFailures.add(it)
        close()
        onFailure(it)
      }
    }
    return if (accepted) detached else completion
  }

  override fun close() {
    if (closeRequested) return
    closeRequested = true
    sceneActivity?.close()
    scope.launch {
      runCatching { detachSurface() }.exceptionOrNull()?.let(cleanupFailures::add)
      pacingView = null
      closed = true
      completion.complete(runCatching { cleanupFailures.throwCleanupFailures() })
      scope.cancel()
    }
  }

  suspend fun awaitClosed() = completion.await().getOrThrow()

  override fun enqueueRenderer(action: () -> Unit): Boolean = schedule(action) != null

  override fun isRenderThread(): Boolean = NSThread.isMainThread

  override fun schedule(action: () -> Unit): ScheduledAction? {
    if (closeRequested) return null
    // Dispatchers.Main always dispatches, so the action runs later even when called on main.
    val job = scope.launch {
      try {
        action()
      } catch (error: Throwable) {
        rethrowIfFatal(error)
        cleanupFailures.add(error)
        close()
        onFailure(error)
      }
    }
    return ScheduledAction { job.cancel() }
  }

  override fun <T> runAndWait(action: () -> T): T {
    val done = ThreadSignal()
    var result: Result<T>? = null
    check(
      enqueueRenderer {
        result = runCatching(action)
        done.signal()
      },
    ) {
      "The Apple map surface controller is shutting down"
    }
    done.await()
    return checkNotNull(result).getOrThrow()
  }

  @OptIn(BetaInteropApi::class)
  override fun renderTarget(surface: CAMetalLayer, extent: MapExtent, generation: Long) =
    MetalSurfaceTarget(
      device = NativePointer.NULL_POINTER,
      layer = NativePointer.ofAddress(surface.objcPtr().toLong()),
      extent = extent,
      generation = generation,
    )

  override fun onTerminalFailure(message: String, error: Throwable, releaseFailure: Throwable?) {
    releaseFailure?.let(cleanupFailures::add)
    onFailure(error)
  }
}
