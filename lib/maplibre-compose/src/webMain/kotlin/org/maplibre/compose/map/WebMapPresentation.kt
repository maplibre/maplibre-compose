package org.maplibre.compose.map

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import js.numbers.JsNumbers.toKotlinDouble
import org.maplibre.compose.ExperimentalMaplibreComposeApi
import org.maplibre.compose.camera.CameraConstraints
import org.maplibre.compose.interaction.GestureOptions
import org.maplibre.compose.interaction.MapInteractions
import org.maplibre.compose.map.internal.MapRenderBackend
import org.maplibre.compose.map.internal.MapViewOptions
import org.maplibre.compose.map.internal.StandaloneComposition
import org.maplibre.compose.map.internal.StandalonePresentationState
import org.maplibre.compose.map.internal.WebMapSurface
import org.maplibre.compose.map.internal.browserPixelRatio
import org.maplibre.compose.map.internal.mapPresentation
import web.animations.cancelAnimationFrame
import web.animations.requestAnimationFrame
import web.dom.document
import web.html.HTMLElement
import web.timers.setTimeout

/**
 * Presents [state] in an HTML container without a Compose UI hierarchy or Skiko initialization.
 * Create and use the presentation on the browser's main thread after the document body exists.
 *
 * One presentation or [MaplibreMap] presents a state at a time. Closing the presentation disposes
 * style effects and its DOM but leaves the state and camera open. Closing the state closes the
 * presentation. Style content and camera operations continue between container attachments, using
 * the last viewport size, or one CSS pixel before the first attachment.
 *
 * The host supplies layout and calls [close] when finished. This presentation installs no gesture
 * handlers or controls. Forward recognized gestures through [MapState], such as [MapState.panBy],
 * and supply attribution and loading UI in your framework. Standalone style content has density and
 * layout direction, but no UI composables or view-dependent composition locals.
 */
// Exposes kotlin-wrappers HTMLElement, which is versioned by date.
@ExperimentalMaplibreComposeApi
public class WebMapPresentation(
  public val state: MapState,
  viewportInsets: PaddingValues = PaddingValues(0.dp),
  cameraConstraints: CameraConstraints = CameraConstraints.Standard,
  renderOptions: RenderOptions = RenderOptions.Standard,
  gestureOptions: GestureOptions = GestureOptions.Standard,
  interactions: MapInteractions = MapInteractions.None,
  layoutDirection: LayoutDirection = LayoutDirection.Ltr,
  isActive: Boolean = true,
) : AutoCloseable {
  private val standalone =
    StandalonePresentationState(
      mapState = state,
      options =
        MapViewOptions(
          viewportInsets = viewportInsets,
          cameraConstraints = cameraConstraints,
          renderOptions = renderOptions,
          gestureOptions = gestureOptions,
          interactions = interactions,
        ),
      platform = "Web",
      post = ::post,
      closePresentation = ::close,
    )
  private val options
    get() = standalone.options

  private var direction by mutableStateOf(layoutDirection)
  private var density by mutableStateOf(browserPixelRatio().toFloat())
  private var composition: StandaloneComposition? = null
  private var binding: ContainerBinding? = null
  private var surface: WebMapSurface? = null
  private var clockFrame: web.animations.FrameRequestId? = null

  /** The error that ended this presentation, if any. Create a new presentation to retry. */
  public var failure: Throwable? by standalone::failure
    private set

  private var active by mutableStateOf(isActive)

  /** Whether the map renders. Style composition continues while inactive. */
  public var isActive: Boolean
    get() = active
    set(value) {
      checkOpen()
      active = value
      surface?.isActive = value
    }

  /** Layout direction for standalone style content and start/end camera padding. */
  public var layoutDirection: LayoutDirection
    get() = direction
    set(value) {
      checkOpen()
      direction = value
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

  init {
    check(!state.isClosed) { "The map state is closed" }
    startComposition()
  }

  private fun startComposition() {
    val owner = MapPresentationOwnerToken()
    try {
      val surface =
        WebMapSurface({ density = it }, standalone::fail).also {
          this.surface = it
          it.isActive = isActive
        }
      composition =
        standalone.startComposition({ animationFrameClock() }) {
          CompositionLocalProvider(
            LocalDensity provides Density(density),
            LocalLayoutDirection provides direction,
          ) {
            mapPresentation(MapRenderBackend.OpenGl, state, owner, options) {
              session,
              _,
              canPresentFrames ->
              DisposableEffect(session) {
                surface.connect(session)
                onDispose { surface.disconnect(session) }
              }
              SideEffect {
                if (surface.showFrames(canPresentFrames)) session.requestRender(force = true)
              }
            }
          }
        }
    } catch (error: Throwable) {
      close()
      throw error
    }
  }

  private fun animationFrameClock(): BroadcastFrameClock {
    lateinit var clock: BroadcastFrameClock
    clock = BroadcastFrameClock {
      clockFrame = requestAnimationFrame { time ->
        clockFrame = null
        clock.sendFrame((time.toKotlinDouble() * 1_000_000).toLong())
      }
    }
    return clock
  }

  /**
   * Attaches to [container], replacing the previous binding. The caller owns the container and
   * gives it a CSS width and height. The presentation adds one child and leaves other children and
   * the container's styles unchanged. Size and device pixel ratio changes are observed.
   *
   * An empty size hides the map until layout gives it a positive size. Use an element in the
   * current document and close the binding before removing or repurposing it.
   */
  public fun attachContainer(container: HTMLElement): ContainerBinding {
    checkOpen()
    require(container.ownerDocument === document) {
      "The container must belong to the current document"
    }
    val surface = checkNotNull(surface)
    require(!surface.element.contains(container)) { "The container cannot be inside the map" }
    binding?.close()
    surface.attach(container)
    return ContainerBinding(this).also { binding = it }
  }

  /** Removes owned DOM and disposes style content. Leaves [state] open. Safe to call again. */
  override fun close() {
    if (standalone.isClosed) return
    standalone.isClosed = true
    binding = null
    try {
      composition?.close()
    } catch (error: Throwable) {
      standalone.recordCleanupFailure(error)
    } finally {
      composition = null
      surface?.close()
      surface = null
      clockFrame?.let(::cancelAnimationFrame)
      clockFrame = null
    }
  }

  private fun detach(binding: ContainerBinding) {
    if (this.binding !== binding) return
    this.binding = null
    surface?.detach()
  }

  private fun update(change: MapViewOptions.() -> MapViewOptions) = standalone.updateOptions(change)

  private fun checkOpen() = standalone.checkOpen()

  /**
   * The presentation's use of one container. Closing an old binding leaves its replacement alone.
   */
  public class ContainerBinding internal constructor(private val presentation: WebMapPresentation) :
    AutoCloseable {
    /**
     * Detaches the map. Style composition and camera state survive until the presentation closes.
     */
    override fun close(): Unit = presentation.detach(this)

    override fun toString(): String = "WebMapPresentation.ContainerBinding()"
  }

  override fun toString(): String = "WebMapPresentation(state=$state)"
}

private fun post(action: () -> Unit) {
  setTimeout(action, 0)
}
