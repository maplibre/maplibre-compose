package org.maplibre.compose.camera.internal

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.maplibre.compose.interaction.GestureOptions
import org.maplibre.compose.interaction.internal.CameraComponent
import org.maplibre.compose.interaction.internal.GestureCallbacks
import org.maplibre.compose.interaction.internal.GestureInputTarget
import org.maplibre.compose.map.MapAttachment
import org.maplibre.compose.map.MapAttachmentChangedException
import org.maplibre.compose.map.MapState
import org.maplibre.compose.map.internal.MapSession

/** One input's hold on the camera, from its admission until it completes or is taken over. */
internal interface CameraInputToken {
  /** Whether the input still holds the camera and may move it. */
  val acceptsCommands: Boolean

  /** Releases the camera at the end of the input. */
  fun complete()
}

internal fun interface CameraCommandGuard {
  fun isValid(): Boolean
}

/** Camera admission, takeover, execution, and completion are confined to main. */
internal class CameraInputAuthority(private val owner: MapState) {
  private var immediateRevision = 0L
  private var cameraGeneration = 0L
  private var active: Token? = null
  private val programmaticJobs = mutableSetOf<Job>()
  private var options = GestureOptions.Standard
  private var callbacks = GestureCallbacks()

  /**
   * Input in progress keeps the options it started with, because the recognizer applies options
   * from the next gesture. A change that turns a gesture or axis off revokes the input instead, so
   * it stops moving the camera in a way the new options forbid.
   */
  fun updateGestureOptions(value: GestureOptions) {
    owner.lifecycle.requireMain()
    val previous = options
    options = value
    if (previous.allowsMoreThan(value)) {
      revokeActive()?.cancelWork()
    }
  }

  private fun GestureOptions.allowsMoreThan(next: GestureOptions): Boolean =
    listOf(
        pan.enabled to next.pan.enabled,
        zoom.enabled to next.zoom.enabled,
        rotate.enabled to next.rotate.enabled,
        pitch.enabled to next.pitch.enabled,
        drag.panEnabled to next.drag.panEnabled,
        pinch.panEnabled to next.pinch.panEnabled,
        pinch.zoomEnabled to next.pinch.zoomEnabled,
        pinch.rotateEnabled to next.pinch.rotateEnabled,
        pinch.pitchEnabled to next.pinch.pitchEnabled,
        quickZoom.enabled to next.quickZoom.enabled,
        doubleTap.enabled to next.doubleTap.enabled,
        twoFingerTap.enabled to next.twoFingerTap.enabled,
        boxZoom.enabled to next.boxZoom.enabled,
      )
      .any { (allowed, stillAllowed) -> allowed && !stillAllowed }

  /** Callback replacements do not revoke input. */
  fun updateGestureCallbacks(value: GestureCallbacks) {
    owner.lifecycle.requireMain()
    callbacks = value
  }

  /** The gesture options of the presentation. */
  val gestureOptions: GestureOptions
    get() = options

  private var gestureStarted = false
  private val movedComponents = mutableSetOf<CameraComponent>()

  /**
   * The gesture under way moved [components]. Fires `onGestureStart` once per gesture and each
   * component's start callback once per gesture, returning true when this move started the gesture.
   */
  fun gestureMoved(components: Set<CameraComponent>): Boolean {
    val started = !gestureStarted
    if (started) {
      gestureStarted = true
      callbacks.onGestureStart?.invoke()
    }
    for (component in components) if (movedComponents.add(component))
      callbacks.onStart[component]?.invoke()
    return started
  }

  /** Resets per-gesture start tracking once the engine reports no gesture in progress. */
  fun gestureEnded() {
    if (!gestureStarted && movedComponents.isEmpty()) return
    gestureStarted = false
    movedComponents.clear()
  }

  fun acquire(session: MapSession): CameraInputToken {
    owner.lifecycle.requireMain()
    val attachment = owner.currentMapAttachment
    val target = attachment?.session
    val ready =
      attachment != null &&
        owner.attachmentAuthority.isCurrent(attachment) &&
        attachment.viewport != null &&
        target?.isGestureReady == true &&
        session === attachment.session
    val token = Token(attachment, target)
    if (!ready) return token
    val previous = revokeActive()
    val previousJobs = if (programmaticJobs.isEmpty()) emptyList() else programmaticJobs.toList()
    if (previousJobs.isNotEmpty()) programmaticJobs.clear()
    cameraGeneration++
    immediateRevision++
    active = token
    previousJobs.forEach { it.cancel(CancellationException("A newer input owns the camera")) }
    previous?.cancelWork()
    return token
  }

  /**
   * Claims camera ownership for a synchronous programmatic command, returning the claimed immediate
   * revision or null if a cancelled gesture or job superseded it during revocation. When
   * [concurrent] is true, held input and running programmatic animations remain active, so the
   * engine supersedes only the updated fields and the input continues from the moved camera.
   */
  fun beginImmediateProgrammatic(concurrent: Boolean = false): Long? {
    owner.lifecycle.requireMain()
    check(!owner.lifecycle.isClosed) { "The map state is closed" }
    val previous = if (concurrent) null else revokeActive()
    val revision = ++immediateRevision
    if (!concurrent) {
      cameraGeneration++
      if (programmaticJobs.isNotEmpty()) {
        val previousJobs = programmaticJobs.toList()
        programmaticJobs.clear()
        previousJobs.forEach { it.cancel(CancellationException("A newer command owns the camera")) }
      }
    }
    previous?.cancelWork()
    return if (isCurrentImmediate(revision)) revision else null
  }

  /** Whether [revision] still owns the immediate command sequence on an open state. */
  fun isCurrentImmediate(revision: Long): Boolean =
    !owner.lifecycle.isClosed && immediateRevision == revision

  fun beginProgrammatic(
    job: Job? = null,
    concurrent: Boolean = false,
  ): CameraCommandGuard {
    owner.lifecycle.requireMain()
    job?.ensureActive()
    check(!owner.lifecycle.isClosed) { "The map state is closed" }
    val previous = revokeActive()
    immediateRevision++
    val previousJobs =
      if (concurrent || programmaticJobs.isEmpty()) emptyList() else programmaticJobs.toList()
    if (!concurrent) {
      if (previousJobs.isNotEmpty()) programmaticJobs.clear()
      cameraGeneration++
    }
    job?.let(programmaticJobs::add)
    val generation = cameraGeneration
    previousJobs.forEach { it.cancel(CancellationException("A newer command owns the camera")) }
    job?.invokeOnCompletion {
      owner.lifecycle.postToMain { programmaticJobs.remove(job) }
    }
    previous?.cancelWork()
    return CameraCommandGuard {
      !owner.lifecycle.isClosed && cameraGeneration == generation && job?.isCancelled != true
    }
  }

  /** Revokes input when its presentation ends. */
  fun detach(attachment: MapAttachment) {
    owner.lifecycle.requireMain()
    gestureEnded()
    val token = active?.takeIf { it.attachment === attachment }
    token?.revoke()
    cameraGeneration++
    immediateRevision++
    val jobs = if (programmaticJobs.isEmpty()) emptyList() else programmaticJobs.toList()
    if (jobs.isNotEmpty()) programmaticJobs.clear()
    if (jobs.isNotEmpty() || token != null) {
      owner.runtime.physicalScope.launch {
        jobs.forEach { it.cancel(MapAttachmentChangedException()) }
        token?.cancelWork()
      }
    }
  }

  private fun revokeActive(): Token? = active?.also { it.revoke() }

  /** Backends execute and finish this main-confined input lifetime. */
  inner class Token
  internal constructor(
    val attachment: MapAttachment?,
    private val target: GestureInputTarget?,
  ) : CameraInputToken {
    override val acceptsCommands: Boolean
      get() =
        active === this &&
          attachment?.let(owner.attachmentAuthority::isCurrent) == true &&
          target?.isGestureReady == true

    override fun complete() {
      if (active === this) active = null
    }

    fun revoke() {
      if (active === this) active = null
    }

    fun cancelWork() {
      target?.cancelGesture(this)
    }
  }
}
