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
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.maplibre.compose.camera.CameraConstraints
import org.maplibre.compose.interaction.GestureOptions
import org.maplibre.compose.interaction.MapInteractions
import org.maplibre.compose.interaction.internal.FeatureClickDispatcher
import org.maplibre.compose.internal.throwCleanupFailures
import org.maplibre.compose.map.internal.AppleSurfaceController
import org.maplibre.compose.map.internal.MapExtent
import org.maplibre.compose.map.internal.MapRenderBackend
import org.maplibre.compose.map.internal.MapSession
import org.maplibre.compose.map.internal.MapViewOptions
import org.maplibre.compose.map.internal.StandaloneComposition
import org.maplibre.compose.map.internal.StandalonePresentationState
import org.maplibre.compose.map.internal.appleRenderBackendDiagnostic
import org.maplibre.compose.map.internal.loadRuntimeBackends
import org.maplibre.compose.map.internal.mapPresentation
import org.maplibre.compose.map.internal.observeAppMemoryPressure
import org.maplibre.compose.map.internal.requirePhysicalExtent
import org.maplibre.compose.map.internal.requirePositiveFinite
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSThread
import platform.QuartzCore.CAMetalLayer
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/**
 * Presents [state] on a caller-owned `CAMetalLayer`, without a Compose UI hierarchy.
 *
 * On iOS, use `MaplibreMapView` to host this presentation in UIKit; it supplies the layer, size,
 * and display scale. Custom layer hosts on iOS and macOS use [attachLayer]. Use [isActive] to pause
 * rendering and [close] when the host no longer needs the map. On iOS, the renderer frees memory it
 * can rebuild, such as caches, when the app receives a memory warning, resigns active, or enters
 * the background.
 *
 * One presentation or [MaplibreMap] presents a state at a time. Closing the presentation disposes
 * style effects but keeps the state and its camera. Closing the state closes the presentation.
 * Style content and camera operations work without an attached layer. UI composables and
 * view-dependent composition locals are not available in standalone style content.
 *
 * Forward recognized gestures through [MapState], for example [MapState.panBy]. All methods and
 * property updates must run on the main thread.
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
    gestureOptions: GestureOptions = GestureOptions.Standard,
    interactions: MapInteractions = MapInteractions.None,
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
      gestureOptions = gestureOptions,
      interactions = interactions,
    ),
  ) {
    this.density = density
    this.layoutDirection = layoutDirection
    this.isActive = isActive
    startComposition()
  }

  private val standalone =
    StandalonePresentationState(
      mapState = state,
      options = initialOptions,
      platform = "Apple",
      post = ::postAppleMain,
      checkMainThread = ::checkAppleMainThread,
      closePresentation = ::close,
    )
  private val options
    get() = standalone.options

  internal var binding: LayerBinding? by mutableStateOf(null)
    private set

  private var controller: AppleSurfaceController? = null
  // Only the public constructor composes standalone. Compose hosts call Content inline.
  private var composition: StandaloneComposition? = null
  private var closedInComposition by mutableStateOf(false)
  internal val isClosed: Boolean by standalone::isClosed

  init {
    checkAppleMainThread()
    check(!state.isClosed) { "The map state is closed" }
  }

  /** The error that ended this presentation, if any. Create a new presentation to retry. */
  public var failure: Throwable? by standalone::failure
    private set

  private var active by mutableStateOf(true)

  /**
   * Whether rendering is enabled. Style composition continues while inactive. An inactive
   * presentation lets go of its layer but keeps its renderer and tiles, so the map shows again
   * without reloading when it becomes active.
   *
   * On iOS, the map also pauses when its scene is about to become inactive. It resumes once the
   * scene is active and [isActive] is true. A layer without a scene follows the app's activation.
   * These changes leave the value set by the host intact.
   */
  public var isActive: Boolean
    get() = active
    set(value) {
      checkOpen()
      active = value
      controller?.setActive(value)
    }

  private var contentDensity by mutableStateOf(Density(1f))
  private var lastAttachedScale by mutableStateOf<Float?>(null)

  /**
   * Density and font scale for standalone style content. An attached layer supplies its own
   * density, which persists across layer detachments until another layer attaches or this property
   * is set again. Compose hosts inherit both from their composition instead.
   */
  public var density: Density
    get() = contentDensity
    set(value) {
      checkOpen()
      validateDensity(value)
      contentDensity = value
      lastAttachedScale = null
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

  /** Camera movement permissions, momentum, settling, and gesture behavior. */
  public var gestureOptions: GestureOptions
    get() = options.gestureOptions
    set(value) = update { copy(gestureOptions = value) }

  /** Click and gesture-start callbacks for recognized gestures and interactive layers. */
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
   * On iOS, attach a view's layer once the view is in a window so the map follows that window's
   * scene. Reattach the layer if the view moves to another scene. A layer without a scene at
   * attachment follows the app's activation until detached.
   *
   * @param width The width in physical pixels.
   * @param height The height in physical pixels.
   * @param density Physical pixels per logical pixel.
   */
  public fun attachLayer(
    layer: CAMetalLayer,
    width: Int,
    height: Int,
    density: Float,
  ): LayerBinding {
    checkOpen()
    val extent = layerExtent(width, height, density)
    lastAttachedScale = density
    binding?.close()
    return LayerBinding(this, layer, extent).also { binding = it }
  }

  /**
   * Queues layer detachment and disposes owned style content. Leaves [state] open. Await the
   * binding's [LayerBinding.awaitClosed] before reusing its layer.
   */
  override fun close() {
    checkAppleMainThread()
    if (standalone.isClosed) return
    val currentBinding = Snapshot.withoutReadObservation { binding }
    val globalBinding = Snapshot.global { binding }
    if (!Snapshot.current.readOnly && currentBinding !== globalBinding) {
      binding = null
    }
    standalone.isClosed = true
    Snapshot.global {
      closedInComposition = true
      currentBinding?.close()
      if (globalBinding !== currentBinding) globalBinding?.close()
      binding = null
      try {
        try {
          controller?.close()
        } finally {
          controller = null
          composition?.close()
        }
      } catch (error: Throwable) {
        standalone.recordCleanupFailure(error)
      } finally {
        composition = null
      }
    }
  }

  private fun startComposition() {
    try {
      composition =
        standalone.startComposition(::standaloneFrameClock) {
          val scale =
            binding?.extent?.scaleFactor?.toFloat() ?: lastAttachedScale ?: density.density
          CompositionLocalProvider(
            LocalDensity provides Density(scale, density.fontScale),
            LocalLayoutDirection provides layoutDirection,
          ) {
            content { _, _, _ -> }
          }
        }
    } catch (error: Throwable) {
      close()
      throw error
    }
  }

  /** The Compose host calls this inline, preserving its locals, effects, and frame clock. */
  @Composable
  internal fun <T> content(
    options: MapViewOptions = this.options,
    content: @Composable (MapSession, FeatureClickDispatcher, Boolean) -> T,
  ): T? {
    if (closedInComposition || isClosed || state.isClosed) return null
    val runtimeBackends = remember { loadRuntimeBackends() }
    val requestedBackend = options.renderOptions.renderBackend
    val unavailable =
      remember(requestedBackend) { appleRenderBackendDiagnostic(runtimeBackends, requestedBackend) }
    val available = unavailable == null
    DisposableEffect(unavailable) {
      if (unavailable != null) standalone.postFailure(IllegalStateException(unavailable))
      onDispose {}
    }
    return mapPresentation(MapRenderBackend.Metal, state, owner, options) {
      session,
      clicks,
      canPresentFrames ->
      val controller =
        remember(session) {
          AppleSurfaceController(
            session,
            options.renderOptions.maximumFps,
            standalone::postFailure,
          )
        }
      DisposableEffect(controller) {
        this@AppleMapPresentation.controller = controller
        // The renderer outlives its layer, including while the scene is inactive.
        val memoryPressure = observeAppMemoryPressure {
          session.presentation.reduceMemoryUse(controller)
        }
        onDispose {
          memoryPressure?.close()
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

  private fun update(change: MapViewOptions.() -> MapViewOptions) = standalone.updateOptions(change)

  internal fun checkOpen(): Unit = standalone.checkOpen()

  override fun toString(): String = "AppleMapPresentation(state=$state)"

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
    private val controllers = mutableSetOf<AppleSurfaceController>()
    private val detachments = mutableListOf<Deferred<Result<Unit>>>()
    private val closure = CompletableDeferred<List<Deferred<Result<Unit>>>>()

    internal fun attach(controller: AppleSurfaceController) {
      if (closure.isCompleted) return
      controllers.add(controller)
      updateSurface(controller, extent)
    }

    internal fun updateSurface(controller: AppleSurfaceController, extent: MapExtent) {
      if (controller in controllers) controller.surfaceLayoutChanged(layer, extent)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    internal fun detach(controller: AppleSurfaceController) {
      if (!controllers.remove(controller)) return
      detachments.removeAll { it.isCompleted && it.getCompleted().isSuccess }
      detachments += controller.surfaceDestroyed(layer)
    }

    override fun toString(): String = "AppleMapPresentation.LayerBinding(extent=$extent)"

    /** Updates the physical size and density together. */
    public fun update(width: Int, height: Int, density: Float) {
      checkAppleMainThread()
      if (presentation.isClosed || presentation.binding !== this) return
      extent = layerExtent(width, height, density)
      presentation.lastAttachedScale = density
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
  requirePhysicalExtent("Layer", width, height, density)
  return MapExtent.fromPhysical(width, height, density.toDouble())
}

private fun validateDensity(density: Density) {
  requirePositiveFinite("Density", density.density)
  requirePositiveFinite("Font scale", density.fontScale)
}

/** Paces only the standalone recomposer. A display-linked frame pacer paces the renderer. */
private fun standaloneFrameClock(scope: CoroutineScope): BroadcastFrameClock {
  lateinit var clock: BroadcastFrameClock
  clock = BroadcastFrameClock {
    scope.launch {
      delay(16)
      clock.sendFrame((NSProcessInfo.processInfo.systemUptime * 1_000_000_000).toLong())
    }
  }
  return clock
}

internal fun checkAppleMainThread() {
  check(NSThread.isMainThread) { "The map presentation must be used on the main thread" }
}

internal fun postAppleMain(action: () -> Unit) {
  dispatch_async(dispatch_get_main_queue(), action)
}
