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
 * failed. [onEvent], [onGestureActive], and [onViewportChanged] refer to no binding.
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

  /** Reports a viewport the map adopted without a camera event, such as after a resize. */
  fun onViewportChanged(map: MapSession)

  /**
   * Reports that [MapSession.isCameraMoving] changed without a camera event, such as when an
   * animation's caller resumes after the camera already came to rest.
   */
  fun onCameraMotionChanged(map: MapSession)
}

internal object EmptyMapSessionCallbacks : MapSessionCallbacks {
  override fun onStyleChanged(map: MapSession, style: StyleBinding?) = Unit

  override fun onStyleReady(map: MapSession) = Unit

  override fun onStyleFailed(map: MapSession, reason: String?) = Unit

  override fun onStyleSourcesChanged(map: MapSession, sourceId: String) = Unit

  override fun onEvent(map: MapSession, event: MapEvent) = Unit

  override fun resolveMissingImage(map: MapSession, imageId: String) = Unit

  override fun onGestureActive(map: MapSession, active: Boolean) = Unit

  override fun onGestureMoved(map: MapSession, components: Set<CameraComponent>) = Unit

  override fun onViewportChanged(map: MapSession) = Unit

  override fun onCameraMotionChanged(map: MapSession) = Unit
}

/**
 * Routes a session's reports to [owner]'s style and attachment authorities.
 *
 * [onStyleBound] runs after [owner] accepts the binding that [onStyleChanged] offers. A
 * presentation uses it to hand the binding to its style composition and resynchronize the camera; a
 * session with no presentation passes nothing.
 */
internal class MapStateCallbacks(
  private val owner: MapState,
  private val onStyleBound: (map: MapSession, style: StyleBinding?) -> Unit = { _, _ -> },
) : MapSessionCallbacks {
  override fun onStyleChanged(map: MapSession, style: StyleBinding?) {
    if (owner.styleAuthority.updateLoadedStyle(map, style)) onStyleBound(map, style)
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

  override fun onViewportChanged(map: MapSession) {
    owner.attachmentAuthority.synchronizeCamera(map)
  }

  override fun onCameraMotionChanged(map: MapSession) {
    owner.attachmentAuthority.synchronizeCameraMotion(map)
  }
}
