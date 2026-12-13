package org.maplibre.compose.map.internal

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import org.maplibre.compose.interaction.internal.CameraComponent
import org.maplibre.compose.logging.internal.MapLog
import org.maplibre.compose.map.MapEvent
import org.maplibre.compose.map.MapState
import org.maplibre.compose.style.internal.StyleBinding

/**
 * The sink that a session reports to. [onStyleChanged], [onStyleReady], [onStyleFailed], and
 * [onStyleSourcesChanged] are the style handshake: the session offers a binding, reports the
 * composition ready or a source changed for the binding it holds, and reports that a style request
 * failed. [onEvent] and [onGestureActive] refer to no binding.
 */
internal interface MapSessionCallbacks {
  /** Offers the binding for a loaded style, or null when no binding is current. */
  fun onStyleChanged(map: MapSession, style: StyleBinding?)

  /** Reports that the base style and initial composition are ready to present. */
  fun onStyleReady(map: MapSession)

  /**
   * Reports that the style cannot load, either because the base style request failed or because
   * attaching the presentation threw. [reason] is the failure text when the failure carried one.
   */
  fun onStyleFailed(map: MapSession, reason: String?)

  /** Reports that the engine changed the metadata of source [sourceId], such as its TileJSON. */
  fun onStyleSourcesChanged(map: MapSession, sourceId: String)

  /** Whether any collector is observing [org.maplibre.compose.map.MapState.events]. */
  val hasEventSubscribers: Boolean
    get() = true

  /** Reports one engine event whose producing identity is still current. */
  fun onEvent(map: MapSession, event: MapEvent)

  /**
   * Reports that the loaded style lacks the style image [imageId]. The state may supply it later
   * through the style binding; the engine does not wait for it.
   */
  fun resolveMissingImage(map: MapSession, imageId: String)

  /**
   * Reports whether a gesture holds the camera. MapLibre Native does not emit this; the session's
   * gesture token decides it.
   */
  fun onGestureActive(map: MapSession, active: Boolean)

  /**
   * Reports the parts of the camera that the active gesture moved, as MapLibre Native's gesture
   * recognizer reports them.
   */
  fun onGestureMoved(map: MapSession, components: Set<CameraComponent>)
}

internal object EmptyMapSessionCallbacks : MapSessionCallbacks {
  override fun onStyleChanged(map: MapSession, style: StyleBinding?) = Unit

  override fun onStyleReady(map: MapSession) = Unit

  override fun onStyleFailed(map: MapSession, reason: String?) = Unit

  override fun onStyleSourcesChanged(map: MapSession, sourceId: String) = Unit

  override val hasEventSubscribers: Boolean
    get() = false

  override fun onEvent(map: MapSession, event: MapEvent) = Unit

  override fun resolveMissingImage(map: MapSession, imageId: String) = Unit

  override fun onGestureActive(map: MapSession, active: Boolean) = Unit

  override fun onGestureMoved(map: MapSession, components: Set<CameraComponent>) = Unit
}

/**
 * Routes a session's reports to [owner]'s style and attachment authorities.
 *
 * [onStyleBound] hands an accepted binding to the presentation's style composition.
 */
internal class MapStateCallbacks(
  private val owner: MapState,
  private val onStyleBound: (StyleBinding?) -> Unit = {},
) : MapSessionCallbacks {
  override fun onStyleChanged(map: MapSession, style: StyleBinding?) {
    if (owner.styleAuthority.updateLoadedStyle(map, style)) onStyleBound(style)
  }

  override fun onStyleReady(map: MapSession) {
    owner.styleAuthority.markStyleReady(map)
  }

  override fun onStyleFailed(map: MapSession, reason: String?) {
    owner.styleAuthority.markStyleFailed(map, reason)
  }

  override fun onStyleSourcesChanged(map: MapSession, sourceId: String) {
    // Starts undispatched so the read captures its binding inside the engine callback, then
    // finishes on the runtime's main scope rather than the composition's.
    owner.runtime.mainScope.launch(start = CoroutineStart.UNDISPATCHED) {
      try {
        owner.styleAuthority.refreshStyleSource(map, sourceId)
      } catch (error: CancellationException) {
        throw error
      } catch (error: Throwable) {
        MapLog.w(error) { "Could not read source '$sourceId' of the loaded style" }
      }
    }
  }

  override val hasEventSubscribers: Boolean
    get() = owner.attachmentAuthority.hasEventSubscribers

  override fun onEvent(map: MapSession, event: MapEvent) {
    owner.attachmentAuthority.onEvent(map, event)
  }

  override fun resolveMissingImage(map: MapSession, imageId: String) {
    owner.styleAuthority.resolveMissingImage(map, imageId)
  }

  override fun onGestureActive(map: MapSession, active: Boolean) {
    owner.attachmentAuthority.setGestureActive(map, active)
  }

  override fun onGestureMoved(map: MapSession, components: Set<CameraComponent>) {
    owner.attachmentAuthority.gestureMoved(map, components)
  }
}
