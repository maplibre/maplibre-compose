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
import kotlinx.coroutines.flow.mapNotNull
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.camera.CameraUpdate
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
  private var detachedCameraPositionState: CameraPosition by
    mutableStateOf(cameraPosition, structuralEqualityPolicy())

  val cameraPosition: CameraPosition
    get() = current?.viewport?.cameraPosition ?: detachedCameraPositionState

  val isClosed: Boolean
    get() = closedState

  val hasEventSubscribers: Boolean
    get() = eventsFlow.subscriptionCount.value > 0

  val events: Flow<MapEvent> = eventsFlow.asSharedFlow()

  var current: MapAttachment? by mutableStateOf(null)
    private set

  /** What callers waiting for an attachment or viewport observe. Updated after [current]. */
  private val presence = MutableStateFlow(Presence())

  fun setCameraPosition(position: CameraPosition) {
    lifecycle.requireMain()
    val revision = gestureAuthority.beginImmediateProgrammatic() ?: return
    val attachment = current
    if (attachment == null) {
      detachedCameraPositionState = position
      return
    }
    if (attachment.viewport == null) {
      detachedCameraPositionState = position
      // A synchronous snapshot write observer can issue a newer command or detach the map.
      if (!gestureAuthority.isCurrentImmediate(revision) || current !== attachment) return
    }
    attachment.session.setCameraPosition(position)
  }

  fun moveCamera(update: CameraUpdate) {
    lifecycle.requireMain()
    // Before a viewport exists, no animation is running yet; cancel pending commands waiting on
    // the viewport so they cannot start later and overwrite this move.
    val revision =
      gestureAuthority.beginImmediateProgrammatic(concurrent = current?.viewport != null) ?: return
    val attachment = current
    if (attachment == null) {
      detachedCameraPositionState = update.applyTo(detachedCameraPositionState)
      return
    }
    if (attachment.viewport == null) {
      val position = update.applyTo(detachedCameraPositionState)
      detachedCameraPositionState = position
      // A synchronous snapshot write observer can issue a newer command or detach the map.
      if (!gestureAuthority.isCurrentImmediate(revision) || current !== attachment) return
      attachment.session.setCameraPosition(position)
      return
    }
    attachment.session.moveCamera(update)
  }

  suspend fun awaitViewport(): Viewport {
    requireOpen()
    return presence
      .mapNotNull {
        if (it.closed) throw CancellationException("The map closed while waiting for a viewport")
        it.attachment?.viewport
      }
      .first()
  }

  /** Waits for the first viewport of [attachment], or fails once it is no longer current. */
  suspend fun awaitViewport(attachment: MapAttachment) {
    presence.first {
      if (it.attachment !== attachment) throw MapAttachmentChangedException()
      it.hasViewport
    }
  }

  /** Waits for published style handles, or fails when this presentation ends. */
  internal suspend fun awaitStyle(attachment: MapAttachment) {
    combine(presence, styleAuthority.style.loadStates) { presentation, style ->
        if (presentation.attachment !== attachment) throw MapAttachmentChangedException()
        style
      }
      .first { it !is StyleLoadState.Loading }
  }

  /**
   * Publishes the applied camera once for each new snapshot, before its events reach collectors.
   */
  internal fun synchronizeCamera(session: MapSession) {
    lifecycle.requireMain()
    val attachment = presentedAttachment(session) ?: return
    val viewport = session.getViewport() ?: return
    if (attachment.viewport === viewport) return
    attachment.updateViewport(viewport)
    styleAuthority.updateGroundScale(viewport.cameraPosition.center.latitude)
  }

  /** Only forward events from the current session or presentation. */
  internal fun onEvent(session: MapSession, event: MapEvent) {
    lifecycle.requireMain()
    val accepted =
      when (event) {
        is MapEvent.CameraMoveStarted,
        MapEvent.CameraMoved,
        is MapEvent.CameraMoveEnded,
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

  /** Motion and its reason can change even when the camera is clamped. */
  internal fun synchronizeCameraMotion(session: MapSession, started: Boolean = false) {
    lifecycle.requireMain()
    presentedAttachment(session)?.setEngineMoving(session.isCameraMoving(), started)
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
    val retainedCamera = outgoing?.viewport?.cameraPosition
    Snapshot.withMutableSnapshot {
      if (retainedCamera != null) detachedCameraPositionState = retainedCamera
      closedState = true
      current = null
      outgoing?.invalidate()
    }
    presence.value = Presence(closed = true)
  }

  internal fun clearPresentation() {
    lifecycle.requireMain()
    val outgoing = current
    val retainedCamera = outgoing?.viewport?.cameraPosition
    Snapshot.withMutableSnapshot {
      if (retainedCamera != null) detachedCameraPositionState = retainedCamera
      current = null
      outgoing?.invalidate()
    }
    presence.value = Presence()
  }

  internal fun configurePresentationSession(session: MapSession) {
    lifecycle.requireMain()
    if (!lifecycle.isPendingPublication(session)) return
    session.setCameraPosition(detachedCameraPositionState)
    styleAuthority.configurePendingSession(session)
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
    // The surface can acquire its first viewport before the presentation is published.
    if (current === attachment) synchronizeCamera(session)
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

  internal fun viewportReady(attachment: MapAttachment) {
    lifecycle.requireMain()
    if (current === attachment) presence.value = Presence(attachment, hasViewport = true)
  }

  private data class Presence(
    val attachment: MapAttachment? = null,
    val hasViewport: Boolean = false,
    val closed: Boolean = false,
  )
}
