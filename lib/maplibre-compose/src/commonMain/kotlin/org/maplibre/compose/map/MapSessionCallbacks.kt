package org.maplibre.compose.map

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import org.maplibre.compose.interaction.internal.CameraComponent
import org.maplibre.compose.logging.MapLog
import org.maplibre.compose.style.MlnFfiStyleBinding

/**
 * The sink that a session reports to. [onStyleChanged], [onStyleReady], [onStyleFailed], and
 * [onStyleSourcesChanged] are the style handshake: the session offers a binding, reports the
 * composition ready or a source changed for the binding it holds, and reports that a style request
 * failed. [onEvent], [onGestureActive], and [onViewportChanged] refer to no binding.
 */
internal interface MapSessionCallbacks {
  /** Offers the binding for a loaded style, or null when no binding is current. */
  fun onStyleChanged(map: MlnFfiMapSession, style: MlnFfiStyleBinding?)

  /** Reports that the base style and initial composition are ready to present. */
  fun onStyleReady(map: MlnFfiMapSession)

  /**
   * Reports that the style cannot load, either because the base style request failed or because
   * attaching the presentation threw. [reason] is the failure text when the failure carried one.
   */
  fun onStyleFailed(map: MlnFfiMapSession, reason: String?)

  /** Reports that the engine changed the metadata of source [sourceId], such as its TileJSON. */
  fun onStyleSourcesChanged(map: MlnFfiMapSession, sourceId: String)

  /** Reports one engine event whose producing identity is still current. */
  fun onEvent(map: MlnFfiMapSession, event: MapEvent)

  /**
   * Reports that the loaded style lacks the style image [imageId]. The state may supply it later
   * through the style binding; the engine does not wait for it.
   */
  fun resolveMissingImage(map: MlnFfiMapSession, imageId: String)

  /**
   * Reports whether a gesture holds the camera. MapLibre Native does not emit this; the session's
   * gesture token decides it.
   */
  fun onGestureActive(map: MlnFfiMapSession, active: Boolean)

  /**
   * Reports the parts of the camera that the active gesture moved, as MapLibre Native's gesture
   * recognizer reports them.
   */
  fun onGestureMoved(map: MlnFfiMapSession, components: Set<CameraComponent>)

  /** Reports a viewport the map adopted without a camera event, such as after a resize. */
  fun onViewportChanged(map: MlnFfiMapSession)

  /**
   * Reports that [MlnFfiMapSession.isCameraMoving] changed without a camera event, such as when an
   * animation's caller resumes after the camera already came to rest.
   */
  fun onCameraMotionChanged(map: MlnFfiMapSession)
}

internal object EmptyMapSessionCallbacks : MapSessionCallbacks {
  override fun onStyleChanged(map: MlnFfiMapSession, style: MlnFfiStyleBinding?) = Unit

  override fun onStyleReady(map: MlnFfiMapSession) = Unit

  override fun onStyleFailed(map: MlnFfiMapSession, reason: String?) = Unit

  override fun onStyleSourcesChanged(map: MlnFfiMapSession, sourceId: String) = Unit

  override fun onEvent(map: MlnFfiMapSession, event: MapEvent) = Unit

  override fun resolveMissingImage(map: MlnFfiMapSession, imageId: String) = Unit

  override fun onGestureActive(map: MlnFfiMapSession, active: Boolean) = Unit

  override fun onGestureMoved(map: MlnFfiMapSession, components: Set<CameraComponent>) = Unit

  override fun onViewportChanged(map: MlnFfiMapSession) = Unit

  override fun onCameraMotionChanged(map: MlnFfiMapSession) = Unit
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
  private val onStyleBound: (map: MlnFfiMapSession, style: MlnFfiStyleBinding?) -> Unit = { _, _ ->
  },
) : MapSessionCallbacks {
  override fun onStyleChanged(map: MlnFfiMapSession, style: MlnFfiStyleBinding?) {
    if (owner.styleAuthority.updateLoadedStyle(map, style)) onStyleBound(map, style)
  }

  override fun onStyleReady(map: MlnFfiMapSession) {
    owner.styleAuthority.markStyleReady(map)
  }

  override fun onStyleFailed(map: MlnFfiMapSession, reason: String?) {
    owner.styleAuthority.markStyleFailed(map, reason)
  }

  override fun onStyleSourcesChanged(map: MlnFfiMapSession, sourceId: String) {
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

  override fun onEvent(map: MlnFfiMapSession, event: MapEvent) {
    owner.attachmentAuthority.onEvent(map, event)
  }

  override fun resolveMissingImage(map: MlnFfiMapSession, imageId: String) {
    owner.styleAuthority.resolveMissingImage(map, imageId)
  }

  override fun onGestureActive(map: MlnFfiMapSession, active: Boolean) {
    owner.attachmentAuthority.setGestureActive(map, active)
  }

  override fun onGestureMoved(map: MlnFfiMapSession, components: Set<CameraComponent>) {
    owner.attachmentAuthority.gestureMoved(map, components)
  }

  override fun onViewportChanged(map: MlnFfiMapSession) {
    owner.attachmentAuthority.synchronizeCamera(map)
  }

  override fun onCameraMotionChanged(map: MlnFfiMapSession) {
    owner.attachmentAuthority.synchronizeCameraMotion(map)
  }
}
