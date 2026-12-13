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

/**
 * Activation may stop transitions or report state, invoking callbacks that replace this command.
 */
internal inline fun runCameraCommand(
  token: CameraInputToken?,
  guard: CameraCommandGuard? = null,
  activate: () -> Unit,
  command: () -> Unit,
): Boolean {
  if (token?.acceptsCommands == false || guard?.isValid() == false) return false
  activate()
  if (token?.acceptsCommands == false || guard?.isValid() == false) return false
  command()
  return true
}

/** Camera admission, takeover, execution, and completion are confined to main. */
internal class CameraInputAuthority(private val owner: MapState) {
  private var commandRevision = 0L
  private var immediateRevision = 0L
  private var cameraGeneration = 0L
  private var active: Token? = null
  private val programmaticJobs = mutableSetOf<Job>()
  private val supersededOnAnyCommandJobs = mutableSetOf<Job>()
  private var options = GestureOptions.Standard
  private var callbacks = GestureCallbacks()

  /** Gesture option changes revoke input in progress. */
  fun updateGestureOptions(value: GestureOptions) {
    owner.lifecycle.requireMain()
    val changed = options != value
    options = value
    if (changed) {
      revokeActive()?.cancelWork()
    }
  }

  /** Callback replacements do not revoke input. */
  fun updateGestureCallbacks(value: GestureCallbacks) {
    owner.lifecycle.requireMain()
    callbacks = value
  }

  /** The gesture options of the presentation. */
  val gestureOptions: GestureOptions
    get() = options

  private val movedComponents = mutableSetOf<CameraComponent>()

  /** A gesture started moving the camera. */
  fun gestureStarted() {
    movedComponents.clear()
    callbacks.onGestureStart?.invoke()
  }

  /** The gesture under way moved [components], which start once each per gesture. */
  fun gestureMoved(components: Set<CameraComponent>) {
    for (component in components) if (movedComponents.add(component))
      callbacks.onStart[component]?.invoke()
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
    val token = Token(attachment, target, ready)
    if (!ready) return token
    val previous = revokeActive()
    val previousJobs = if (programmaticJobs.isEmpty()) emptyList() else programmaticJobs.toList()
    if (previousJobs.isNotEmpty()) programmaticJobs.clear()
    val superseded = takeSupersededJobs()
    cameraGeneration++
    immediateRevision++
    active = token
    previousJobs.forEach { it.cancel(CancellationException("A newer input owns the camera")) }
    superseded.forEach { it.cancel(CancellationException("A newer input owns the camera")) }
    previous?.cancelWork()
    return token
  }

  /**
   * Claims camera ownership for a synchronous programmatic command, returning the claimed immediate
   * revision or null if a cancelled gesture or job superseded it during revocation. When
   * [concurrent] is true, running programmatic animations remain active so only the updated fields
   * are superseded in the engine.
   */
  fun beginImmediateProgrammatic(concurrent: Boolean = false): Long? {
    owner.lifecycle.requireMain()
    check(!owner.lifecycle.isClosed) { "The map state is closed" }
    val previous = revokeActive()
    commandRevision++
    val revision = ++immediateRevision
    val superseded = takeSupersededJobs()
    if (!concurrent) {
      cameraGeneration++
      if (programmaticJobs.isNotEmpty()) {
        val previousJobs = programmaticJobs.toList()
        programmaticJobs.clear()
        previousJobs.forEach { it.cancel(CancellationException("A newer command owns the camera")) }
      }
    }
    superseded.forEach { it.cancel(CancellationException("A newer command owns the camera")) }
    previous?.cancelWork()
    return if (isCurrentImmediate(revision)) revision else null
  }

  /** Whether [revision] still owns the immediate command sequence on an open state. */
  fun isCurrentImmediate(revision: Long): Boolean =
    !owner.lifecycle.isClosed && immediateRevision == revision

  fun beginProgrammatic(
    job: Job? = null,
    concurrent: Boolean = false,
    supersededByAnyCommand: Boolean = false,
  ): CameraCommandGuard {
    owner.lifecycle.requireMain()
    job?.ensureActive()
    check(!owner.lifecycle.isClosed) { "The map state is closed" }
    val previous = revokeActive()
    val revision = ++commandRevision
    val previousJobs =
      if (concurrent || programmaticJobs.isEmpty()) emptyList() else programmaticJobs.toList()
    val superseded = takeSupersededJobs()
    if (!concurrent) {
      if (previousJobs.isNotEmpty()) programmaticJobs.clear()
      cameraGeneration++
      immediateRevision++
    }
    if (job != null) {
      programmaticJobs.add(job)
      if (supersededByAnyCommand) supersededOnAnyCommandJobs.add(job)
    }
    val generation = cameraGeneration
    previousJobs.forEach { it.cancel(CancellationException("A newer command owns the camera")) }
    superseded.forEach { it.cancel(CancellationException("A newer command owns the camera")) }
    job?.invokeOnCompletion {
      owner.lifecycle.postToMain {
        programmaticJobs.remove(job)
        supersededOnAnyCommandJobs.remove(job)
      }
    }
    previous?.cancelWork()
    return CameraCommandGuard {
      !owner.lifecycle.isClosed &&
        cameraGeneration == generation &&
        job?.isCancelled != true &&
        (!supersededByAnyCommand || commandRevision == revision)
    }
  }

  fun clearSupersededByAnyCommand(job: Job?) {
    if (job != null) supersededOnAnyCommandJobs.remove(job)
  }

  private fun takeSupersededJobs(): List<Job> {
    if (supersededOnAnyCommandJobs.isEmpty()) return emptyList()
    val jobs = supersededOnAnyCommandJobs.toList()
    supersededOnAnyCommandJobs.clear()
    return jobs
  }

  /** Revokes input when its presentation ends. */
  fun detach(attachment: MapAttachment) {
    owner.lifecycle.requireMain()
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

  private enum class Status {
    Open,
    Cancelled,
    Completed,
  }

  /** Backends execute and finish this main-confined input lifetime. */
  inner class Token
  internal constructor(
    val attachment: MapAttachment?,
    private val target: GestureInputTarget?,
    ready: Boolean,
  ) : CameraInputToken {
    private var status = if (ready) Status.Open else Status.Cancelled

    override val acceptsCommands: Boolean
      get() =
        active === this &&
          attachment?.let(owner.attachmentAuthority::isCurrent) == true &&
          target?.isGestureReady == true &&
          status == Status.Open

    override fun complete() {
      if (status != Status.Cancelled) status = Status.Completed
      if (active === this) active = null
    }

    fun revoke() {
      if (status != Status.Completed) status = Status.Cancelled
      if (active === this) active = null
    }

    fun cancelWork() {
      target?.cancelGesture(this)
    }
  }
}
