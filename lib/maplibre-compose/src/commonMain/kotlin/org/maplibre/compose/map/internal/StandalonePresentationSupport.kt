package org.maplibre.compose.map.internal

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import org.maplibre.compose.logging.internal.MapLog
import org.maplibre.compose.map.MapState

/**
 * The options, failure, and closed flag that every platform presentation without a Compose UI host
 * shares. The platform class owns its surface and cleanup.
 *
 * @param platform Names the platform in log messages.
 * @param post Runs an action later on the main thread.
 * @param checkMainThread Throws when called off the main thread.
 * @param closePresentation Closes the owning presentation after a failure or when [mapState]
 *   closes.
 */
internal class StandalonePresentationState(
  val mapState: MapState,
  options: MapViewOptions,
  private val platform: String,
  val post: (() -> Unit) -> Unit,
  private val checkMainThread: () -> Unit = {},
  private val closePresentation: () -> Unit,
) {
  var options by mutableStateOf(options)
    private set

  var failure: Throwable? by mutableStateOf(null)

  var isClosed: Boolean = false

  fun checkOpen() {
    checkMainThread()
    check(!isClosed && !mapState.isClosed) { "The map presentation is closed" }
  }

  fun updateOptions(change: MapViewOptions.() -> MapViewOptions) {
    checkOpen()
    options = options.change()
  }

  /** Records the first failure and closes the presentation. */
  fun fail(error: Throwable) {
    if (isClosed || failure != null) return
    failure = error
    MapLog.e(error) { "$platform map presentation failed" }
    closePresentation()
  }

  fun postFailure(error: Throwable) {
    post { fail(error) }
  }

  fun postClose() {
    post(closePresentation)
  }

  fun recordCleanupFailure(error: Throwable) {
    MapLog.e(error) { "$platform map presentation cleanup failed" }
    if (failure == null) failure = error
  }

  /**
   * Starts style composition with no UI host. It runs on the main thread with a clock from
   * [frameClock], which may launch frame work in the scope it receives. Uncaught effect errors fail
   * the presentation, and closing [mapState] closes it.
   */
  fun startComposition(
    frameClock: (CoroutineScope) -> MonotonicFrameClock,
    content: @Composable () -> Unit,
  ): StandaloneComposition = StandaloneComposition(this, frameClock, content)
}

/** The style composition of a [StandalonePresentationState]. Closing it cancels its effects. */
internal class StandaloneComposition(
  presentation: StandalonePresentationState,
  frameClock: (CoroutineScope) -> MonotonicFrameClock,
  content: @Composable () -> Unit,
) : AutoCloseable {
  // The immediate dispatcher lets close() dispose style effects before it returns.
  private val scope =
    CoroutineScope(
      SupervisorJob() +
        Dispatchers.Main.immediate +
        CoroutineExceptionHandler { _, error -> presentation.postFailure(error) },
    )
  private val composition: PresentationComposition

  init {
    try {
      composition = PresentationComposition(scope + frameClock(scope), presentation.post, content)
    } catch (error: Throwable) {
      scope.cancel()
      throw error
    }
    scope.launch {
      snapshotFlow { presentation.mapState.isClosed }.first { it }
      // Apply notifications can resume this collector inside the map's lifecycle lock.
      presentation.postClose()
    }
  }

  override fun close() {
    try {
      composition.close()
    } finally {
      scope.cancel()
    }
  }
}

internal fun requirePhysicalExtent(target: String, width: Int, height: Int, density: Float) {
  require(width > 0 && height > 0) { "$target dimensions must be positive, was ${width}x$height" }
  requirePositiveFinite("Density", density)
}

internal fun requirePositiveFinite(name: String, value: Float) {
  require(value.isFinite() && value > 0f) { "$name must be positive and finite, was $value" }
}
