@file:OptIn(ExperimentalAtomicApi::class)

package org.maplibre.compose.map.internal

import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.incrementAndFetch
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.launch
import org.maplibre.compose.camera.internal.CameraInputAuthority
import org.maplibre.compose.map.MapPresentationOwnerToken
import org.maplibre.compose.map.MapPresentationToken
import org.maplibre.compose.map.MapState
import org.maplibre.compose.map.addCleanupFailure
import org.maplibre.compose.map.cleanupResult
import org.maplibre.compose.style.StyleLoadState

/** Reserves one presentation and aggregates cleanup for one map state's MapLibre session. */
internal class MapLifecycleAuthority(
  private val owner: MapState,
  private val physicalScope: CoroutineScope,
  private val mainDispatcher: CoroutineDispatcher,
  private val mainThread: MainThreadGuard,
) {
  internal val gestureCamera: CameraInputAuthority
    get() = owner.gestureAuthority

  fun requireMain() = mainThread.requireMain()

  fun postToMain(block: () -> Unit) = postToMain(mainDispatcher, mainThread, block)

  /** The session that presents this state, once one exists. Main only. */
  var session: MapSession? = null
    private set

  private var attachment: Attachment? = null
  private val releases = mutableListOf<CompletableDeferred<Result<Unit>>>()
  private val closure = CompletableDeferred<Result<Unit>>()
  private val closeRequested = AtomicBoolean(false)

  val isClosed: Boolean
    get() = closeRequested.load()

  fun close() {
    if (!closeRequested.compareAndSet(expectedValue = false, newValue = true)) return
    postToMain {
      attachment = null
      owner.attachmentAuthority.commitClosed()
      val map = session
      map?.close()
      val pending = releases.toList()
      physicalScope.launch(start = CoroutineStart.UNDISPATCHED) {
        val failures = mutableListOf<Throwable>()
        pending.forEach { release ->
          release.await().exceptionOrNull()?.let(failures::addCleanupFailure)
        }
        if (map != null) {
          runCatching { map.awaitClosed() }.exceptionOrNull()?.let(failures::addCleanupFailure)
        }
        closure.complete(failures.cleanupResult("Map state"))
        owner.runtime.childClosed(owner)
      }
    }
  }

  suspend fun awaitClosed() = closure.await().getOrThrow()

  /** Returns this state's session, creating it with [create] when there is none yet. */
  fun session(create: () -> MapSession): MapSession {
    requireMain()
    requireOpen()
    return session ?: create().also { adopt(it) }
  }

  private fun adopt(candidate: MapSession): Boolean {
    requireMain()
    if (isClosed) {
      candidate.close()
      return false
    }
    check(session == null || session === candidate) { "The map state already has a session" }
    session = candidate
    return true
  }

  fun sessionClosing(closing: MapSession) = postToMain {
    if (session === closing) close()
  }

  fun reservePresentation(ownerToken: MapPresentationOwnerToken): MapPresentationToken {
    requireMain()
    requireOpen()
    val current = attachment
    check(current == null || current.releasing || current.owner === ownerToken) {
      "The map state already has a presentation"
    }
    if (current != null && !current.releasing) releasePresentation(current.token, current.session)
    val token = MapPresentationToken(nextPresentationToken.incrementAndFetch())
    attachment = Attachment(ownerToken, token)
    return token
  }

  fun isPresentedByOtherOwner(ownerToken: MapPresentationOwnerToken): Boolean {
    requireMain()
    val current = attachment ?: return false
    return !current.releasing && current.owner !== ownerToken
  }

  fun selectSessionForPresentation(session: MapSession): Boolean {
    requireMain()
    if (isClosed) return false
    val current = attachment ?: return false
    if (current.releasing || !adopt(session)) return false
    if (current.session == null && owner.styleAuthority.style.loadState == StyleLoadState.Pending) {
      owner.styleAuthority.beginStyleLoadForNewSession()
    }
    current.session = session
    return true
  }

  fun publishPresentation(token: MapPresentationToken, session: MapSession) {
    requireMain()
    if (isClosed) return
    val current = attachment
    check(current?.token == token && !current.releasing) {
      "The map presentation reservation is no longer current"
    }
    if (owner.currentMapAttachment?.session === session) return
    if (!selectSessionForPresentation(session)) return
    try {
      owner.attachmentAuthority.configurePresentationSession(session)
    } catch (error: CancellationException) {
      throw error
    } catch (error: Exception) {
      owner.styleAuthority.markStyleFailed(session, error.message)
    }
    if (isClosed || attachment !== current || current.releasing) return
    owner.attachmentAuthority.commitPresentation(token, session)
    owner.attachmentAuthority.seedPresentationViewport(token, session)
  }

  fun releasePresentation(token: MapPresentationToken, session: MapSession?) {
    requireMain()
    val current = attachment ?: return
    if (current.token != token || current.releasing) return
    if (session != null && current.session !== session) return
    current.releasing = true
    owner.attachmentAuthority.clearPresentation()
    val map = current.session
    if (map == null) {
      attachment = null
      return
    }
    val completion = CompletableDeferred<Result<Unit>>().also(releases::add)
    // Detach begins inline on main; the native session records it before another attach starts.
    physicalScope.launch(mainDispatcher, start = CoroutineStart.UNDISPATCHED) {
      val result = runCatching { map.detachPresentation() }
      if (attachment === current) attachment = null
      if (result.isSuccess) releases.remove(completion)
      completion.complete(result)
    }
  }

  fun seedCurrentPresentationViewport(session: MapSession) = postToMain {
    val token =
      attachment?.takeIf { it.session === session && !it.releasing }?.token ?: return@postToMain
    owner.attachmentAuthority.seedPresentationViewport(token, session)
  }

  fun acceptsSession(candidate: MapSession): Boolean = !isClosed && session === candidate

  fun acceptsPresentation(session: MapSession): Boolean =
    !isClosed && owner.currentMapAttachment?.session === session

  fun isPendingPublication(session: MapSession): Boolean =
    !isClosed && attachment?.session === session && attachment?.releasing == false

  private fun requireOpen() {
    check(!isClosed) { "The map state is closed" }
  }

  private class Attachment(
    val owner: MapPresentationOwnerToken,
    val token: MapPresentationToken,
    var session: MapSession? = null,
    var releasing: Boolean = false,
  )

  private companion object {
    val nextPresentationToken = AtomicLong(0L)
  }
}

/**
 * Runs [block] on [dispatcher], inline when no dispatch is needed. Either way the block runs on the
 * main thread that [guard] pins, and the guard learns that thread from the first block it runs.
 */
private fun postToMain(dispatcher: CoroutineDispatcher, guard: MainThreadGuard, block: () -> Unit) {
  if (dispatcher.isDispatchNeeded(EmptyCoroutineContext)) {
    dispatcher.dispatch(
      EmptyCoroutineContext,
      Runnable {
        guard.pin()
        block()
      },
    )
  } else {
    guard.requireMain()
    block()
  }
}
