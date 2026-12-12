package org.maplibre.compose.map.internal.desktop.bridge

import androidx.compose.ui.graphics.drawscope.DrawScope
import org.maplibre.compose.internal.rethrowIfFatal
import org.maplibre.compose.logging.internal.MapLog
import org.maplibre.compose.map.DesktopGpuContext
import org.maplibre.compose.map.DesktopMapPresentationHostImpl
import org.maplibre.compose.map.internal.MapDestination
import org.maplibre.compose.map.internal.MapFrame
import org.maplibre.compose.map.internal.MapRenderBackend
import org.maplibre.compose.map.internal.MapRenderTarget
import org.maplibre.compose.map.internal.RecoverableFrameException
import org.maplibre.compose.map.internal.RenderBackendPair

/**
 * The textures in each ring a host gives MapLibre. With two, MapLibre renders the next frame while
 * Compose still holds the one it draws.
 */
internal const val SharedTextureRingSize = 2

/** A producer's view of a shared texture. Access and disposal run on the renderer thread. */
internal interface ImportedMapTexture : AutoCloseable {
  fun target(generation: Long): MapRenderTarget
}

/**
 * Runs [close] on every element, even after one throws, then rethrows the first failure with the
 * rest suppressed.
 */
internal inline fun <E> Iterable<E>.closeEach(close: (E) -> Unit) {
  var failure: Throwable? = null
  for (element in this) {
    try {
      close(element)
    } catch (error: Throwable) {
      failure?.addSuppressed(error) ?: run { failure = error }
    }
  }
  failure?.let { throw it }
}

/**
 * What every desktop host shares: MapLibre renders on [rendererThread] into a ring of textures of
 * type [T] that Compose then draws through a context of type [C].
 *
 * Subclasses allocate textures in [acquireFrame] and hand them to [textures]. This class draws
 * them, releases each once Compose has drawn a newer generation, and tears everything down in
 * [close]: textures first, then the producer contexts on the renderer thread, then the thread.
 */
internal abstract class SharedTextureMapHost<C : DesktopGpuContext, T : Any>(
  protected val presentationHost: DesktopMapPresentationHostImpl<C>,
  final override val backends: RenderBackendPair,
  rendererThreadName: String,
) : ReplaceableMapHost {
  protected val producer: MapRenderBackend
    get() = backends.producer

  final override val rendererThread = MapRendererThread(rendererThreadName)

  @Volatile
  final override var hasPresentableFrame = false
    private set

  // TODO: replace the CPU wait with GPU consumer synchronization.
  protected val frameCompletion = ComposeFrameCompletion()
  protected val textures = SharedTextures<T> { release(it) }

  /**
   * Runs [action] with exclusive access to Compose's context, or returns null while Compose has
   * none. With OpenGL, the context is current.
   */
  protected fun <R> withComposeContext(action: (C) -> R): R? = presentationHost.withContext(action)

  /** Drops what belonged to Compose's previous context, after Compose replaced it. */
  protected abstract fun contextReplaced()

  /**
   * Draws the frame in [slot] of [texture], the texture of [generation], and returns whether
   * anything was drawn. A host whose [T] holds one texture always gets slot 0.
   */
  protected abstract fun present(
    scope: DrawScope,
    context: C,
    texture: T,
    slot: Int,
    generation: Long,
    destination: MapDestination,
  ): Boolean

  /** Frees [texture] once Compose will not draw it again. */
  protected abstract fun release(texture: T)

  /** Releases every texture and the Skia wrappers around them, for [close]. */
  protected abstract fun closeTextures()

  /** Closes the producer's contexts after their textures are gone. Runs on the renderer thread. */
  protected abstract fun closeProducers()

  /** Wraps each action MapLibre runs on the renderer thread. */
  protected open fun <R> onRendererThread(action: () -> R): R = action()

  /** [withComposeContext], after waiting for Compose to finish reading the shared texture. */
  protected fun <R> withPreparedContext(action: (C) -> R): R? = withComposeContext { context ->
    frameCompletion.prepare(context.skiaContext, ::contextReplaced)
    action(context)
  }

  override fun <R> withProducerAccess(frame: MapFrame, action: () -> R): R =
    withRendererAccess(action)

  override fun <R> withRendererAccess(action: () -> R): R = rendererThread.run {
    onRendererThread(action)
  }

  override fun enqueueRenderer(action: () -> Unit): Boolean = rendererThread.post {
    onRendererThread(action)
  }

  override fun completeProducerAccess(frame: MapFrame) {
    presentationHost.onGpuThread {
      frame.releaseAfterReads?.let(frameCompletion::holdFrame)
      frame.releaseAfterReads = null
    }
    // The frame is in a texture that acquireFrame made on Compose's device.
    hasPresentableFrame = true
  }

  final override fun completeConsumerAccess() {
    val completed =
      try {
        withPreparedContext {} != null
      } catch (error: Throwable) {
        rethrowIfFatal(error)
        MapLog.w(error) { "Could not finish Compose map reads; abandoning the held frame" }
        false
      }
    if (!completed) presentationHost.onGpuThread { frameCompletion.abandon() }
  }

  final override fun draw(
    scope: DrawScope,
    target: MapRenderTarget,
    slot: Int,
    destination: MapDestination,
  ): Boolean {
    if (target.backend != producer) return false
    return withComposeContext { context ->
      frameCompletion.adoptContext(context.skiaContext, ::contextReplaced)
      val texture = textures[target.generation] ?: return@withComposeContext false
      val drew = present(scope, context, texture, slot, target.generation, destination)
      if (drew) textures.releaseRetired(except = target.generation)
      drew
    } ?: false
  }

  final override fun close() {
    try {
      closeKeepingRendererThread()
    } finally {
      rendererThread.close()
    }
  }

  final override fun closeKeepingRendererThread() {
    try {
      try {
        completeConsumerAccess()
      } finally {
        try {
          presentationHost.onGpuThread { frameCompletion.abandon() }
        } finally {
          closeTextures()
        }
      }
    } finally {
      rendererThread.run(::closeProducers)
    }
  }
}

/**
 * The textures a host has handed to MapLibre, by [MapRenderTarget.generation]: the [current] one,
 * which MapLibre renders into, and retired ones Compose may still draw.
 *
 * A replaced texture stays until Compose has drawn a newer generation. A resize can race ahead of
 * the draw of the frame before it, and releasing the texture early makes the map flash transparent.
 */
internal class SharedTextures<T : Any>(private val release: (T) -> Unit) {
  private val retired = mutableMapOf<Long, T>()

  /** The generation of [current], or of the last texture replaced while there is none. */
  var generation = 0L
    private set

  /** The texture MapLibre renders into, or null when there is none. */
  var current: T? = null
    private set

  /** Every texture not yet released, [current] first. */
  val all: List<T>
    get() = listOfNotNull(current) + retired.values

  /**
   * The texture of [generation], or null once it is released. Not the texture [retireCurrent] took
   * out of use: its generation names no texture until the next [replaceCurrent].
   */
  operator fun get(generation: Long): T? =
    if (generation == this.generation) current else retired[generation]

  /** Makes [texture] current under the next generation, retiring the previous one. */
  fun replaceCurrent(texture: T?) {
    retireCurrent()
    current = texture
    generation += 1
  }

  /** Retires [current] without replacing it. */
  fun retireCurrent() {
    current?.let { retired[generation] = it }
    current = null
  }

  /** Takes [current] out without retiring it, for the caller to release. */
  fun takeCurrent(): T? = current.also { current = null }

  /** Releases every retired texture except the one of [except], which Compose just drew. */
  fun releaseRetired(except: Long? = null) {
    val iterator = retired.iterator()
    while (iterator.hasNext()) {
      val entry = iterator.next()
      if (entry.key != except) {
        release(entry.value)
        iterator.remove()
      }
    }
  }

  /** Takes every texture out without releasing it, [current] first, for release in stages. */
  fun removeAll(): List<T> = all.also {
    current = null
    retired.clear()
  }

  /**
   * Releases every texture, [current] first. Each stays until its release returns, so after a
   * failure the caller can still reach, and retry, the ones not yet released.
   */
  fun releaseAll() {
    current?.let {
      release(it)
      current = null
    }
    releaseRetired()
  }
}

/**
 * Moves a host to the device Compose draws with now. MapLibre's render session still holds the
 * textures and producer context of the old device, so the first frame on a new device throws
 * [RecoverableFrameException]. Recovery closes that session and retries, and only then is it safe
 * to release them.
 */
internal class DeviceChangeRecovery<K : Any>(private val message: String) {
  private var pending: K? = null

  /**
   * Returns true when the host must now replace everything it made for [previous] with objects for
   * [next]. [previous] is null when the host holds nothing tied to a device.
   *
   * @throws RecoverableFrameException the first time [next] differs from [previous].
   */
  fun changed(previous: K?, next: K): Boolean {
    if (previous == null || previous == next) {
      pending = null
      return false
    }
    if (pending != next) {
      pending = next
      throw RecoverableFrameException(message, null)
    }
    pending = null
    return true
  }
}
