package org.maplibre.compose.map.internal

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.structuralEqualityPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.camera.Viewport
import org.maplibre.compose.camera.internal.CameraInputAuthority
import org.maplibre.compose.interaction.internal.CameraComponent
import org.maplibre.compose.map.MapAttachment
import org.maplibre.compose.map.MapAttachmentChangedException
import org.maplibre.compose.map.MapEvent
import org.maplibre.compose.map.MapPresentationToken
import org.maplibre.compose.map.MapState
import org.maplibre.compose.map.UnspecifiedMapEvent
import org.maplibre.compose.style.StyleLoadState

/**
 * Tracks the current [MapAttachment] of one [MapState], hands out attachments and viewports to
 * callers that wait for them. The lifecycle authority drives it through the commit and invalidate
 * calls.
 */
internal class MapAttachmentAuthority(
  internal val lifecycle: MapLifecycleAuthority,
  internal val gestureAuthority: CameraInputAuthority,
  private val styleAuthority: MapStyleAuthority,
  cameraPosition: CameraPosition,
) {
  private val eventsFlow =
    MutableSharedFlow<MapEvent>(
      extraBufferCapacity = 64,
      onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
  private var closedState: Boolean by mutableStateOf(false)
  private var cameraPositionState: CameraPosition by
    mutableStateOf(cameraPosition, structuralEqualityPolicy())

  val cameraPosition: CameraPosition
    get() = cameraPositionState

  val isClosed: Boolean
    get() = closedState

  val events: Flow<MapEvent> = eventsFlow.asSharedFlow()

  var current: MapAttachment? by mutableStateOf(null)
    private set

  /** What callers waiting for an attachment or viewport observe. Updated after [current]. */
  private val presence = MutableStateFlow(Presence())

  fun setCameraPosition(position: CameraPosition) {
    lifecycle.requireMain()
    val guard = gestureAuthority.beginProgrammatic()
    requireOpen()
    if (!guard.isValid()) return
    cameraPositionState = position
    val attachment = current ?: return
    attachment.session.setCameraPosition(position, guard)
  }

  suspend fun awaitViewport(): Viewport {
    requireOpen()
    return presence
      .first {
        if (it.closed) throw CancellationException("The map closed while waiting for a viewport")
        it.viewport != null
      }
      .viewport!!
  }

  /** Waits for the first viewport of [attachment], or fails once it is no longer current. */
  suspend fun awaitViewport(attachment: MapAttachment): Viewport =
    presence
      .first {
        if (it.attachment !== attachment) throw MapAttachmentChangedException()
        it.viewport != null
      }
      .viewport!!

  /** Waits for published style handles, or fails when this presentation ends. */
  internal suspend fun awaitStyle(attachment: MapAttachment) {
    combine(presence, styleAuthority.style.loadStates) { presentation, style ->
        if (presentation.attachment !== attachment) throw MapAttachmentChangedException()
        style
      }
      .first { it !is StyleLoadState.Loading }
  }

  /**
   * Publishes the viewport of [session], and the camera it was rendered with, and returns the
   * presentation that holds them. A map with no readable viewport keeps the values it has, so a
   * caller that reacts to a camera event still reaches its presentation.
   */
  internal fun synchronizeCamera(session: MapSession): MapAttachment? {
    lifecycle.requireMain()
    if (!lifecycle.acceptsPresentation(session)) return null
    val viewport = session.getViewport()
    if (!lifecycle.acceptsPresentation(session)) return null
    val current = current ?: return null
    if (viewport != null) {
      cameraPositionState = viewport.cameraPosition
      if (current.viewport !== viewport) {
        current.updateViewport(viewport)
        styleAuthority.updateGroundScale(viewport.cameraPosition.center.latitude)
      }
    }
    return current
  }

  /**
   * Reacts to one engine event that the lifecycle already accepted, then publishes it to [events].
   * Ignores a [session] that this state no longer accepts. Publication follows the reaction, so a
   * collector reads the values that the event produced.
   */
  internal fun onEvent(session: MapSession, event: MapEvent) {
    lifecycle.requireMain()
    val accepted =
      when (event) {
        is MapEvent.CameraMoveStarted,
        MapEvent.CameraMoved,
        is MapEvent.CameraMoveEnded ->
          synchronizeCamera(session)?.also {
            it.setEngineMoving(
              session.isCameraMoving(),
              started = event is MapEvent.CameraMoveStarted,
            )
          } != null
        is MapEvent.FrameRendered -> lifecycle.acceptsPresentation(session)
        MapEvent.StyleLoaded,
        is MapEvent.StyleLoadFailed,
        is MapEvent.SourceDataFailed,
        MapEvent.Idle -> lifecycle.acceptsSession(session)
        UnspecifiedMapEvent -> false
      }
    if (accepted) eventsFlow.tryEmit(event)
  }

  /**
   * Reports whether a gesture holds the camera of [session]. A gesture can end without a camera
   * event, so its end reads the engine's motion again.
   */
  internal fun setGestureActive(session: MapSession, active: Boolean) {
    lifecycle.requireMain()
    val attachment = presentedAttachment(session) ?: return
    val started = active && !attachment.isGestureActive
    attachment.setGestureActive(active)
    if (!active) attachment.setEngineMoving(session.isCameraMoving())
    if (started) gestureAuthority.gestureStarted()
  }

  /** Reports the parts of the camera that the gesture under way on [session] moved. */
  internal fun gestureMoved(session: MapSession, components: Set<CameraComponent>) {
    lifecycle.requireMain()
    presentedAttachment(session) ?: return
    gestureAuthority.gestureMoved(components)
  }

  /** Reports the engagement of the input node over [session]. */
  internal fun setEngaged(session: MapSession, engaged: Boolean) {
    lifecycle.requireMain()
    presentedAttachment(session)?.setEngaged(engaged)
  }

  /** Reads whether the engine behind [session] is changing the camera, outside a camera event. */
  internal fun synchronizeCameraMotion(session: MapSession) {
    lifecycle.requireMain()
    presentedAttachment(session)?.setEngineMoving(session.isCameraMoving())
  }

  private fun presentedAttachment(session: MapSession): MapAttachment? =
    if (lifecycle.acceptsPresentation(session)) current else null

  /**
   * Whether [candidate] is the published presentation. Readable from any thread: every path that
   * replaces or clears [current] invalidates the outgoing attachment first.
   */
  internal fun isCurrent(candidate: MapAttachment): Boolean =
    candidate.isLive && !lifecycle.isClosed

  internal fun <T> withCurrentOrNull(candidate: MapAttachment, block: () -> T): T? {
    if (!isCurrent(candidate)) return null
    val result = block()
    return result.takeIf { isCurrent(candidate) }
  }

  private fun requireOpen() {
    check(!lifecycle.isClosed) { "The map state is closed" }
  }

  internal fun commitClosed() {
    lifecycle.requireMain()
    styleAuthority.invalidateForClose()
    val outgoing = current
    Snapshot.withMutableSnapshot {
      closedState = true
      current = null
      outgoing?.invalidate()
    }
    presence.value = Presence(closed = true)
  }

  internal fun clearPresentation() {
    lifecycle.requireMain()
    val outgoing = current
    Snapshot.withMutableSnapshot {
      current = null
      outgoing?.invalidate()
    }
    presence.value = Presence()
  }

  internal fun configurePresentationSession(session: MapSession) {
    lifecycle.requireMain()
    if (!lifecycle.isPendingPublication(session)) return
    session.setCameraPosition(cameraPositionState)
    styleAuthority.configurePendingSession(session)
  }

  internal fun seedPresentationViewport(token: MapPresentationToken, session: MapSession) {
    lifecycle.requireMain()
    val viewport = session.getViewport() ?: return
    val current = current ?: return
    if (current.token != token || current.session !== session || current.viewport != null) return
    // The seeded camera can predate a command applied at attach; that command's own camera event
    // then corrects it through synchronizeCamera.
    cameraPositionState = viewport.cameraPosition
    current.updateViewport(viewport)
    styleAuthority.updateGroundScale(viewport.cameraPosition.center.latitude)
  }

  internal fun commitPresentation(
    token: MapPresentationToken,
    session: MapSession,
  ) {
    lifecycle.requireMain()
    check(current == null) { "The previous map attachment was not invalidated" }
    val attachment = MapAttachment(this, token, session)
    current = attachment
    presence.value = Presence(attachment)
  }

  suspend fun awaitAttachment(): MapAttachment {
    requireOpen()
    return presence
      .first {
        if (it.closed) throw CancellationException("The map closed while waiting for an attachment")
        it.attachment != null
      }
      .attachment!!
  }

  internal fun viewportPublished(attachment: MapAttachment, viewport: Viewport?) {
    lifecycle.requireMain()
    presence.update { if (it.attachment === attachment) it.copy(viewport = viewport) else it }
  }

  private data class Presence(
    val attachment: MapAttachment? = null,
    val viewport: Viewport? = null,
    val closed: Boolean = false,
  )
}
