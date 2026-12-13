package org.maplibre.compose.style

import kotlin.concurrent.Volatile
import org.maplibre.compose.logging.internal.MapLog
import org.maplibre.compose.style.internal.StyleBinding

/**
 * A style image in one loaded style generation. The handle expires when the image is replaced or
 * removed, or when the style reloads. An expired handle reads null and ignores writes, which log a
 * warning.
 */
public sealed interface StyleImageHandle {
  public val id: String
  /** Removal access, or null when composition owns this image. */
  public val asMutable: MutableStyleImageHandle?
}

/** Permission to remove a style image. */
public sealed interface MutableStyleImageHandle : StyleImageHandle {
  /**
   * Removes this image from the loaded style and expires this handle once the engine removes it. An
   * expired handle does nothing and logs a warning.
   *
   * @throws StyleHandleException if the engine rejects the removal.
   * @throws IllegalStateException if the map is closed, composition declares this image, or this
   *   handle has already removed it.
   */
  public suspend fun remove()
}

internal class StyleImageHandleImpl(
  override val id: String,
  private val style: MapStyleState,
  private val binding: StyleBinding,
  private val identity: Any,
) : StyleImageHandle {
  // Set once this handle's removal succeeds; using it afterward is misuse.
  @Volatile private var removed = false

  override val asMutable: MutableStyleImageHandle?
    get() = if (begin() && style.isImageWritable(id)) MutableStyleImageHandleImpl(this) else null

  suspend fun remove() {
    if (!begin()) {
      MapLog.w { "Image '$id' ignored its removal: the handle has expired" }
      return
    }
    style.requireImageWritable(id)
    style.owner.resourceCommands.removeImage(id, binding, identity) { removed = true }
  }

  /**
   * Starts an operation and returns whether this handle is live.
   *
   * @throws IllegalStateException when the map is closed, or when [remove] on this handle has
   *   removed the image.
   */
  private fun begin(): Boolean {
    style.owner.requireOpen()
    check(!removed) { "Image '$id' was removed through this handle" }
    return binding.isCurrentImage(id, identity) && style.isStyleLive(binding)
  }
}

private class MutableStyleImageHandleImpl(private val image: StyleImageHandleImpl) :
  MutableStyleImageHandle, StyleImageHandle by image {
  override suspend fun remove() = image.remove()
}
