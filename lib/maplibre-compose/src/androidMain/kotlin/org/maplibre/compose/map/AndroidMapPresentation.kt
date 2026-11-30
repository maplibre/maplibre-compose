package org.maplibre.compose.map

import android.content.Context
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.view.View
import androidx.annotation.MainThread
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.maplibre.compose.interaction.MapInteractions
import org.maplibre.compose.mlnffi.AndroidMlnFfiSurfaceController
import org.maplibre.compose.mlnffi.MapRenderBackend
import org.maplibre.compose.mlnffi.selectAndroidRenderBackend

/**
 * Presents [state] on an Android [Surface] that your code owns, without a Compose UI view.
 *
 * One presentation or [MaplibreMap] presents a state at a time; a second throws. Closing the
 * presentation keeps the state and its camera. Closing the state, or destroying [lifecycle], closes
 * the presentation. Rendering pauses while [lifecycle] is below [Lifecycle.State.STARTED].
 *
 * Style content composes with the [Context] and [Configuration] given here and the density of the
 * attached Surface. UI composables and view-dependent locals are not available in style content.
 * Style content and camera operations work while no Surface is attached. The map, style
 * composition, and camera animations update at the refresh rate of the phone display, and at about
 * 60 Hz while that display is off, as on an Android Auto car screen. No frames are produced until
 * the style can be presented, so show your own loading content on the Surface until then.
 *
 * The map keeps its renderer and loaded tiles while no Surface is attached and while [lifecycle] is
 * stopped, so the next Surface shows the map again without reloading it.
 *
 * Pass gestures with the [MapState] methods, such as [MapState.panBy].
 *
 * Call every method on the Android main thread.
 */
@MainThread
public class AndroidMapPresentation(
  private val context: Context,
  public val state: MapState,
  private val lifecycle: Lifecycle,
  configuration: Configuration = context.resources.configuration,
  viewportInsets: PaddingValues = PaddingValues(0.dp),
  cameraConstraints: CameraConstraints = CameraConstraints.Standard,
  renderOptions: RenderOptions = RenderOptions.Standard,
  interactions: MapInteractions = MapInteractions.Standard,
) : AutoCloseable {
  private val mainHandler = Handler(Looper.getMainLooper())
  private val logger = state.runtime.logger
  // The immediate dispatcher lets close() dispose style effects before it returns.
  private val scope =
    CoroutineScope(
      SupervisorJob() +
        Dispatchers.Main.immediate +
        AndroidPresentationFrameClock(mainHandler) +
        CoroutineExceptionHandler { _, error -> mainHandler.post { fail(error) } },
    )
  private var options by
    mutableStateOf(
      MapViewOptions(
        viewportInsets = viewportInsets,
        cameraConstraints = cameraConstraints,
        renderOptions = renderOptions,
        interactions = interactions,
      ),
    )
  private var configuration by mutableStateOf(Configuration(configuration))
  private var binding: SurfaceBinding? by mutableStateOf(null)
  private var active by mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
  private var controller: AndroidMlnFfiSurfaceController? = null
  private var composition: PresentationComposition? = null
  private var closed = false
  private val lifecycleObserver = LifecycleEventObserver { _, event ->
    if (event == Lifecycle.Event.ON_DESTROY) close()
    else active = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
  }

  /** The error that ended this presentation, if any. Create a new presentation to retry. */
  public var failure: Throwable? by mutableStateOf(null)
    private set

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

  /** Camera permissions and click callbacks for recognized gestures and interactive layers. */
  public var interactions: MapInteractions
    get() = options.interactions
    set(value) = update { copy(interactions = value) }

  init {
    checkMainThread()
    check(lifecycle.currentState != Lifecycle.State.DESTROYED) { "The lifecycle is destroyed" }
    check(!state.isClosed) { "The map state is closed" }
    val runtimeBackends = loadRuntimeBackends(logger)
    val owner = MapPresentationOwnerToken()
    try {
      composition =
        PresentationComposition(scope, { mainHandler.post(it) }) { Content(runtimeBackends, owner) }
    } catch (error: Throwable) {
      scope.cancel()
      throw error
    }
    lifecycle.addObserver(lifecycleObserver)
    scope.launch {
      snapshotFlow { state.isClosed }.first { it }
      // Apply notifications can resume this collector inside the map's lifecycle lock.
      mainHandler.post { close() }
    }
  }

  /**
   * Applies the locale, layout direction, font scale, and night mode in [configuration] to style
   * content.
   */
  public fun updateConfiguration(configuration: Configuration) {
    checkOpen()
    this.configuration = Configuration(configuration)
  }

  /**
   * Presents on [surface] until the returned binding closes, replacing the current binding.
   *
   * Close the binding when the Surface goes away, such as in `onSurfaceDestroyed`. The map stops
   * presenting to the Surface, and you can release it once the binding is closed.
   *
   * @param width The width in physical pixels.
   * @param height The height in physical pixels.
   * @param density Physical pixels per logical pixel. A density change recreates the native map.
   */
  public fun attachSurface(
    surface: Surface,
    width: Int,
    height: Int,
    density: Float,
  ): SurfaceBinding {
    checkOpen()
    require(surface.isValid) { "The surface is not valid" }
    validateSurface(width, height, density)
    binding?.close()
    return SurfaceBinding(this, surface, width, height, density).also { binding = it }
  }

  internal fun updateSurface(
    binding: SurfaceBinding,
    width: Int,
    height: Int,
    density: Float,
  ) {
    checkMainThread()
    if (closed || this.binding !== binding) return
    validateSurface(width, height, density)
    binding.width = width
    binding.height = height
    binding.density = density
  }

  /**
   * Stops using the attached Surface, then disposes style content. Leaves [state] open.
   *
   * Successful return acknowledges release of the Surface. Cleanup failures are recorded in
   * [failure] and thrown; the binding remains owned until rendering releases it.
   */
  override fun close() {
    checkMainThread()
    if (closed && controller == null && composition == null) return
    closed = true
    lifecycle.removeObserver(lifecycleObserver)
    // Keep the binding and controller reachable until the borrowed Surface is released, even if
    // disposing the composition fails. A later close must not acknowledge unreleased ownership.
    var cleanupFailure: Throwable? = null
    try {
      controller?.close()
      controller = null
      binding = null
    } catch (error: Throwable) {
      cleanupFailure = error
    }
    val composition = composition
    this.composition = null
    try {
      composition?.close()
    } catch (error: Throwable) {
      val previous = cleanupFailure
      if (previous == null) cleanupFailure = error
      else if (previous !== error) previous.addSuppressed(error)
    } finally {
      scope.cancel()
    }
    cleanupFailure?.let { error ->
      logger?.e(error) { "Android map presentation cleanup failed" }
      if (failure == null) failure = error
      throw error
    }
  }

  internal fun detach(binding: SurfaceBinding) {
    checkMainThread()
    if (this.binding !== binding) return
    // Releases the render session's target before returning. The session keeps its own reference
    // to the Surface's window, so the caller can release the Surface right after.
    controller?.surfaceDestroyed()
    this.binding = null
  }

  internal fun checkOpen() {
    checkMainThread()
    check(!closed && !state.isClosed) { "The map presentation is closed" }
  }

  private fun update(change: MapViewOptions.() -> MapViewOptions) {
    checkOpen()
    options = options.change()
  }

  private fun fail(error: Throwable) {
    if (closed || failure != null) return
    failure = error
    logger?.e(error) { "Android map presentation failed" }
    close()
  }

  @Composable
  private fun Content(runtimeBackends: Set<MapRenderBackend>, owner: MapPresentationOwnerToken) {
    val requestedBackend = options.renderOptions.renderBackend
    val selection =
      remember(requestedBackend) { selectAndroidRenderBackend(runtimeBackends, requestedBackend) }
    val unavailable = selection.diagnostic
    if (unavailable != null) {
      DisposableEffect(unavailable) {
        mainHandler.post { fail(IllegalStateException(unavailable)) }
        onDispose {}
      }
      return
    }
    val backend = selection.bridge.producer
    val configuration = configuration
    val density = binding?.density ?: (configuration.densityDpi / 160f)
    val configuredContext =
      remember(configuration) { context.createConfigurationContext(configuration) }
    CompositionLocalProvider(
      LocalContext provides configuredContext,
      LocalConfiguration provides configuration,
      LocalDensity provides Density(density, configuration.fontScale),
      LocalLayoutDirection provides
        if (configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL) LayoutDirection.Rtl
        else LayoutDirection.Ltr,
    ) {
      // A new backend choice re-creates the presentation, even when it selects the same backend.
      key(requestedBackend) {
        MlnFfiMapPresentation(backend, state, owner, options) { session, _, canPresentFrames ->
          SurfaceHost(session, backend, canPresentFrames)
        }
      }
    }
  }

  /** Attaches the current binding to [session] while a style can be presented. */
  @Composable
  private fun SurfaceHost(
    session: MlnFfiMapSession,
    backend: MapRenderBackend,
    canPresentFrames: Boolean,
  ) {
    val maximumFps = options.renderOptions.maximumFps
    val controller =
      remember(session) {
        AndroidMlnFfiSurfaceController(
          session,
          backend,
          logger,
          maximumFps,
        ) { error ->
          mainHandler.post { fail(error) }
        }
      }
    DisposableEffect(controller) {
      this@AndroidMapPresentation.controller = controller
      onDispose {
        controller.close()
        if (this@AndroidMapPresentation.controller === controller) {
          this@AndroidMapPresentation.controller = null
        }
      }
    }
    SideEffect { controller.setMaximumFps(maximumFps) }
    val active = active
    DisposableEffect(controller, active) {
      controller.setActive(active)
      onDispose {}
    }
    // An attached Surface would show black until a style loads; the host keeps its own image.
    val binding = binding?.takeIf { canPresentFrames } ?: return
    val scaleFactor = LocalDensity.current.density.toDouble()
    // Read the size here, not in the effect, so a resize recomposes this host.
    val width = binding.width
    val height = binding.height
    DisposableEffect(controller, binding) {
      controller.surfaceCreated(binding.surface, width, height, scaleFactor)
      onDispose { controller.surfaceDestroyed() }
    }
    SideEffect { controller.surfaceChanged(width, height, scaleFactor) }
  }

  /**
   * The map's use of one Surface. Update the physical size and density together when they change.
   * Close the binding when the Surface goes away. A closed or replaced binding ignores updates.
   */
  @MainThread
  public class SurfaceBinding
  internal constructor(
    private val presentation: AndroidMapPresentation,
    internal val surface: Surface,
    width: Int,
    height: Int,
    density: Float,
  ) : AutoCloseable {
    internal var width by mutableStateOf(width)
    internal var height by mutableStateOf(height)
    internal var density by mutableStateOf(density)

    /** Updates the physical size and density. Ignored once this binding is closed or replaced. */
    public fun update(width: Int, height: Int, density: Float): Unit =
      presentation.updateSurface(this, width, height, density)

    /**
     * Stops presenting to the Surface. The map keeps its renderer and tiles for the next binding.
     */
    override fun close(): Unit = presentation.detach(this)
  }
}

private fun validateSurface(width: Int, height: Int, density: Float) {
  require(width > 0 && height > 0) {
    "Surface dimensions must be positive, was ${width}x$height"
  }
  require(density.isFinite() && density > 0f) {
    "Density must be positive and finite, was $density"
  }
}

private fun checkMainThread() {
  check(Looper.myLooper() == Looper.getMainLooper()) {
    "The map presentation must be used on the Android main thread"
  }
}
