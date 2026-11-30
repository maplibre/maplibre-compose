package org.maplibre.compose.map

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.maplibre.compose.interaction.MapInteractions
import org.maplibre.compose.interaction.internal.FeatureClickDispatcher
import org.maplibre.compose.mlnffi.AppleMlnFfiSurfaceController
import org.maplibre.compose.mlnffi.MapRenderBackend
import org.maplibre.compose.mlnffi.appleRenderBackendDiagnostic
import org.maplibre.compose.util.throwCleanupFailures
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSThread
import platform.QuartzCore.CAMetalLayer
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/**
 * Presents [state] on a caller-owned `CAMetalLayer`, without a Compose UI hierarchy.
 *
 * Use [MaplibreMapView] to host this presentation in UIKit; it supplies the layer, size, and
 * display scale. Custom layer hosts use [attachLayer]. Rendering runs while [isActive] is true. The
 * host must update activation from its own scene lifecycle and [close] when it no longer needs the
 * map.
 *
 * One presentation or [MaplibreMap] presents a state at a time. Closing the presentation disposes
 * style effects but keeps the state and its camera. Closing the state closes the presentation.
 * Style content and camera operations work without an attached layer. UI composables and
 * view-dependent composition locals are not available in standalone style content.
 *
 * Forward recognized gestures through [MapState], for example [MapState.panBy]. All methods and
 * property updates must run on the main thread. Currently available on iOS.
 */
public class AppleMapPresentation
internal constructor(
  public val state: MapState,
  private val owner: MapPresentationOwnerToken,
  initialOptions: MapViewOptions,
) : AutoCloseable {
  /**
   * Creates a standalone presentation.
   *
   * @param density The initial [density], which also supplies the initial detached map scale.
   */
  public constructor(
    state: MapState,
    viewportInsets: PaddingValues = PaddingValues(0.dp),
    cameraConstraints: CameraConstraints = CameraConstraints.Standard,
    renderOptions: RenderOptions = RenderOptions.Standard,
    interactions: MapInteractions = MapInteractions.Standard,
    density: Density = Density(1f),
    layoutDirection: LayoutDirection = LayoutDirection.Ltr,
    isActive: Boolean = true,
  ) : this(
    state,
    MapPresentationOwnerToken(),
    MapViewOptions(
      viewportInsets = viewportInsets,
      cameraConstraints = cameraConstraints,
      renderOptions = renderOptions,
      interactions = interactions,
    ),
  ) {
    this.density = density
    this.layoutDirection = layoutDirection
    this.isActive = isActive
    startComposition()
  }

  private val logger = state.runtime.logger
  private var options by mutableStateOf(initialOptions)
  private var binding: LayerBinding? by mutableStateOf(null)
  private var controller: AppleMlnFfiSurfaceController? = null
  private var composition: PresentationComposition? = null
  private var scope: CoroutineScope? = null
  internal var isClosed: Boolean by mutableStateOf(false)
    private set

  init {
    checkAppleMainThread()
    check(!state.isClosed) { "The map state is closed" }
  }

  /** The error that ended this presentation, if any. Create a new presentation to retry. */
  public var failure: Throwable? by mutableStateOf(null)
    private set

  private var active by mutableStateOf(true)

  /**
   * Whether rendering is enabled. Style composition continues while inactive. An inactive
   * presentation lets go of its layer but keeps its renderer and tiles, so the map shows again
   * without reloading when it becomes active.
   */
  public var isActive: Boolean
    get() = active
    set(value) {
      checkOpen()
      active = value
      controller?.setActive(value)
    }

  private var contentDensity by mutableStateOf(Density(1f))

  /**
   * Density and font scale for standalone style content. An attached layer supplies its own
   * density. Compose hosts inherit both from their composition instead.
   */
  public var density: Density
    get() = contentDensity
    set(value) {
      checkOpen()
      validateDensity(value)
      contentDensity = value
    }

  private var contentLayoutDirection by mutableStateOf(LayoutDirection.Ltr)

  /** Layout direction for standalone style content. Compose hosts inherit their caller's value. */
  public var layoutDirection: LayoutDirection
    get() = contentLayoutDirection
    set(value) {
      checkOpen()
      contentLayoutDirection = value
    }

  /** Insets added to camera padding for camera moves and fitting. See [MaplibreMap]. */
  public var viewportInsets: PaddingValues
    get() = options.viewportInsets
    set(value) = update { copy(viewportInsets = value) }

  public var cameraConstraints: CameraConstraints
    get() = options.cameraConstraints
    set(value) = update { copy(cameraConstraints = value) }

  public var renderOptions: RenderOptions
    get() = options.renderOptions
    set(value) = update { copy(renderOptions = value) }

  public var interactions: MapInteractions
    get() = options.interactions
    set(value) = update { copy(interactions = value) }

  /**
   * Attaches [layer], replacing the previous binding.
   *
   * The host owns the layer and its layout. Use a BGRA8Unorm layer dedicated to this presentation;
   * MapLibre owns its drawable size and presentation. Call [LayerBinding.close], then await
   * [LayerBinding.awaitClosed] before repurposing the layer. Closing returns immediately; the
   * renderer retains the layer until it has stopped using it, so the host may release its reference
   * without waiting.
   *
   * @param width The width in physical pixels.
   * @param height The height in physical pixels.
   * @param density Physical pixels per logical pixel. A density change recreates the native map.
   */
  public fun attachLayer(
    layer: CAMetalLayer,
    width: Int,
    height: Int,
    density: Float,
  ): LayerBinding {
    checkOpen()
    val extent = layerExtent(width, height, density)
    binding?.close()
    return LayerBinding(this, layer, extent).also { binding = it }
  }

  /**
   * Queues layer detachment and disposes owned style content. Leaves [state] open. Await the
   * binding's [LayerBinding.awaitClosed] before reusing its layer.
   */
  override fun close() {
    checkAppleMainThread()
    if (isClosed) return
    isClosed = true
    binding?.close()
    try {
      try {
        controller?.close()
      } finally {
        controller = null
        composition?.close()
      }
    } catch (error: Throwable) {
      logger?.e(error) { "Apple map presentation cleanup failed" }
      if (failure == null) failure = error
    } finally {
      composition = null
      scope?.cancel()
      scope = null
    }
  }

  private fun startComposition() {
    val scope =
      CoroutineScope(
        SupervisorJob() +
          Dispatchers.Main.immediate +
          CoroutineExceptionHandler { _, error -> postAppleMain { fail(error) } },
      )
    this.scope = scope
    // Only the standalone recomposer uses this clock. A display-linked frame pacer paces the
    // renderer.
    lateinit var clock: BroadcastFrameClock
    clock = BroadcastFrameClock {
      scope.launch {
        delay(16)
        clock.sendFrame((NSProcessInfo.processInfo.systemUptime * 1_000_000_000).toLong())
      }
    }
    try {
      composition =
        PresentationComposition(CoroutineScope(scope.coroutineContext + clock), ::postAppleMain) {
          val scale = binding?.extent?.scaleFactor?.toFloat() ?: density.density
          CompositionLocalProvider(
            LocalDensity provides Density(scale, density.fontScale),
            LocalLayoutDirection provides layoutDirection,
          ) {
            Content { _, _, _ -> }
          }
        }
    } catch (error: Throwable) {
      close()
      throw error
    }
    scope.launch {
      snapshotFlow { state.isClosed }.first { it }
      postAppleMain { close() }
    }
  }

  /** The Compose host calls this inline, preserving its locals, effects, and frame clock. */
  @Composable
  internal fun <T> Content(
    options: MapViewOptions = this.options,
    content: @Composable (MlnFfiMapSession, FeatureClickDispatcher, Boolean) -> T,
  ): T? {
    if (isClosed || state.isClosed) return null
    val runtimeBackends = remember { loadRuntimeBackends(logger) }
    val requestedBackend = options.renderOptions.renderBackend
    val unavailable =
      remember(requestedBackend) { appleRenderBackendDiagnostic(runtimeBackends, requestedBackend) }
    val available = unavailable == null
    DisposableEffect(unavailable) {
      if (unavailable != null) postAppleMain { fail(IllegalStateException(unavailable)) }
      onDispose {}
    }
    return MlnFfiMapPresentation(MapRenderBackend.Metal, state, owner, options) {
      session,
      clicks,
      canPresentFrames ->
      val controller =
        remember(session) {
          AppleMlnFfiSurfaceController(session, logger, options.renderOptions.maximumFps) { error ->
            postAppleMain { fail(error) }
          }
        }
      DisposableEffect(controller) {
        this@AppleMapPresentation.controller = controller
        onDispose {
          if (this@AppleMapPresentation.controller === controller) {
            this@AppleMapPresentation.controller = null
          }
          controller.close()
        }
      }
      SideEffect {
        controller.setMaximumFps(options.renderOptions.maximumFps)
        controller.setActive(isActive)
      }
      val binding = binding?.takeIf { available && canPresentFrames }
      if (binding != null) {
        val extent = binding.extent
        DisposableEffect(controller, binding) {
          binding.attach(controller)
          onDispose { binding.detach(controller) }
        }
        SideEffect { binding.updateSurface(controller, extent) }
      }
      content(session, clicks, canPresentFrames)
    }
  }

  private fun update(change: MapViewOptions.() -> MapViewOptions) {
    checkOpen()
    options = options.change()
  }

  private fun fail(error: Throwable) {
    if (isClosed || failure != null) return
    failure = error
    logger?.e(error) { "Apple map presentation failed" }
    close()
  }

  internal fun checkOpen() {
    checkAppleMainThread()
    check(!isClosed && !state.isClosed) { "The map presentation is closed" }
  }

  /**
   * The presentation's use of one layer. Closed or replaced bindings ignore updates. The binding
   * retains the layer while bound; the renderer retains it until queued detachment completes. Close
   * it, then call [awaitClosed] before using the layer for another renderer.
   */
  public class LayerBinding
  internal constructor(
    private val presentation: AppleMapPresentation,
    private val layer: CAMetalLayer,
    extent: MapExtent,
  ) : AutoCloseable {
    internal var extent by mutableStateOf(extent)
    private val controllers = mutableSetOf<AppleMlnFfiSurfaceController>()
    private val detachments = mutableListOf<Deferred<Result<Unit>>>()
    private val closure = CompletableDeferred<List<Deferred<Result<Unit>>>>()

    internal fun attach(controller: AppleMlnFfiSurfaceController) {
      if (closure.isCompleted) return
      controllers.add(controller)
      updateSurface(controller, extent)
    }

    internal fun updateSurface(controller: AppleMlnFfiSurfaceController, extent: MapExtent) {
      if (controller in controllers) controller.surfaceLayoutChanged(layer, extent)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    internal fun detach(controller: AppleMlnFfiSurfaceController) {
      if (!controllers.remove(controller)) return
      detachments.removeAll { it.isCompleted && it.getCompleted().isSuccess }
      detachments += controller.surfaceDestroyed(layer)
    }

    /** Updates the physical size and density together. */
    public fun update(width: Int, height: Int, density: Float) {
      checkAppleMainThread()
      if (presentation.isClosed || presentation.binding !== this) return
      extent = layerExtent(width, height, density)
    }

    /**
     * Queues detachment without blocking the caller. Use [awaitClosed] before reusing the layer.
     */
    override fun close() {
      checkAppleMainThread()
      if (closure.isCompleted) return
      if (presentation.binding === this) presentation.binding = null
      controllers.toList().forEach(::detach)
      closure.complete(detachments.toList())
      detachments.clear()
    }

    /**
     * Waits until every renderer has stopped using this binding's layer. Call [close] first;
     * replacing the binding or closing its presentation also closes it. Throws if release failed,
     * in which case the layer must not be reused.
     */
    public suspend fun awaitClosed() {
      closure.await().mapNotNull { it.await().exceptionOrNull() }.throwCleanupFailures()
    }
  }
}

private fun layerExtent(width: Int, height: Int, density: Float): MapExtent {
  require(width > 0 && height > 0) {
    "Layer dimensions must be positive, was ${width}x$height"
  }
  require(density.isFinite() && density > 0f) {
    "Density must be positive and finite, was $density"
  }
  return MapExtent.fromPhysical(width, height, density.toDouble())
}

private fun validateDensity(density: Density) {
  require(density.density.isFinite() && density.density > 0f) {
    "Density must be positive and finite, was ${density.density}"
  }
  require(density.fontScale.isFinite() && density.fontScale > 0f) {
    "Font scale must be positive and finite, was ${density.fontScale}"
  }
}

internal fun checkAppleMainThread() {
  check(NSThread.isMainThread) { "The map presentation must be used on the main thread" }
}

internal fun postAppleMain(action: () -> Unit) {
  dispatch_async(dispatch_get_main_queue(), action)
}
