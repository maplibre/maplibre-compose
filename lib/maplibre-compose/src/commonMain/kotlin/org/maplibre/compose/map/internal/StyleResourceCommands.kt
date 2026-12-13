package org.maplibre.compose.map.internal

import org.maplibre.compose.logging.internal.MapLog
import org.maplibre.compose.source.MutableSourceHandle
import org.maplibre.compose.source.Source
import org.maplibre.compose.style.MapStyleState
import org.maplibre.compose.style.ResolvedStyleImage
import org.maplibre.compose.style.StyleHandleException
import org.maplibre.compose.style.StyleImageHandle
import org.maplibre.compose.style.StyleImageHandleImpl
import org.maplibre.compose.style.internal.StyleBinding
import org.maplibre.compose.style.internal.StyleCommand
import org.maplibre.compose.style.internal.StyleImageDefinition
import org.maplibre.compose.style.internal.StyleMutationException
import org.maplibre.compose.style.internal.StyleSnapshot
import org.maplibre.compose.style.internal.reportRejectedStyleWrite

/**
 * Main-confined ownership of imperative resources. Structural mutations submit inline onto the
 * engine's FIFO queue and settle in main-thread completion callbacks, so cancelled callers leave
 * Kotlin state aligned with the engine without locks.
 */
internal class StyleResourceCommands(private val style: MapStyleState) {
  private val ownedSources = mutableSetOf<String>()
  private val addingSources = mutableMapOf<String, Any>()
  private val explicitImages = mutableSetOf<String>()

  fun clear() {
    ownedSources.clear()
    addingSources.clear()
    explicitImages.clear()
  }

  fun isExplicitImage(id: String): Boolean = id in explicitImages

  fun requireNoConflicts(snapshot: StyleSnapshot) {
    snapshot.sources
      .firstOrNull { it.id in ownedSources || it.id in addingSources }
      ?.let { error("Source ID '${it.id}' is owned by an imperative addition") }
    snapshot.images
      .firstOrNull { isExplicitImage(it.id) }
      ?.let { error("Image ID '${it.id}' is owned by an imperative addition") }
  }

  /** Submits the addition and returns its handle once the engine has added it. */
  suspend fun add(source: Source): MutableSourceHandle? {
    requireSourceWritable(source.id)
    val binding = readyBinding("add source '${source.id}'") ?: return null
    check(source.id !in binding.contents.sources && source.id !in addingSources) {
      "Source ID '${source.id}' already exists in style"
    }
    val definition = source.definition
    val reservation = Any()
    addingSources[source.id] = reservation
    var addedToken: Any? = null
    val command = binding.addSource(definition)
    command.invokeOnCompletion { error ->
      if (addingSources[source.id] === reservation) addingSources.remove(source.id)
      if (error == null && style.isCurrentLoadedStyle(binding) && binding.isLoaded) {
        ownedSources += source.id
        addedToken = binding.contents.addSource(definition).token
        style.publish(binding)
      }
    }
    try {
      command.await()
    } catch (error: StyleMutationException) {
      throw StyleHandleException("Could not add source '${source.id}': ${error.message}", error)
    }
    val token = addedToken ?: return null
    if (!style.isStyleLive(binding) || binding.contents.sourceToken(source.id) !== token) {
      return null
    }
    return style.sourceHandle(source.id)?.asMutable
  }

  /**
   * Removes [id] from [binding] once the engine accepts removal, invoking [onRemoved] on success.
   */
  suspend fun removeSource(
    id: String,
    binding: StyleBinding,
    identity: Any,
    onRemoved: () -> Unit,
  ) {
    requireSourceWritable(id)
    if (!style.owner.isCurrent(binding) || binding.contents.sourceToken(id) !== identity) return
    val previousEntry = binding.contents.removeSource(id)
    val command = binding.removeSource(id)
    command.invokeOnCompletion { error ->
      if (error == null) onRemoved()
      if (!style.isCurrentLoadedStyle(binding)) return@invokeOnCompletion
      if (error == null) {
        ownedSources.remove(id)
      } else if (previousEntry != null) {
        binding.contents.restoreSource(id, previousEntry)
      }
      style.publish(binding)
    }
    try {
      command.await()
    } catch (error: StyleMutationException) {
      throw StyleHandleException("Could not remove source '$id': ${error.message}", error)
    }
  }

  fun set(images: Map<String, ResolvedStyleImage>) {
    images.keys.forEach(::requireImageWritable)
    val binding = readyBinding("set style images") ?: return
    images.forEach { (id, image) ->
      writeImage(binding, id, StyleImageDefinition(id, image.image, image.sdf, image.stretch))
    }
  }

  fun removeImage(id: String) {
    requireImageWritable(id)
    val binding = readyBinding("remove image '$id'") ?: return
    writeImage(binding, id, null)
  }

  /**
   * Removes [id] from [binding] once the engine accepts removal, invoking [onRemoved] on success.
   */
  suspend fun removeImage(
    id: String,
    binding: StyleBinding,
    identity: Any,
    onRemoved: () -> Unit,
  ) {
    requireImageWritable(id)
    if (!style.owner.isCurrent(binding) || !binding.isCurrentImage(id, identity)) return
    val command = writeImage(binding, id, definition = null, reportRejection = false)
    command.invokeOnCompletion { error -> if (error == null) onRemoved() }
    try {
      command.await()
    } catch (error: StyleMutationException) {
      throw StyleHandleException("Could not remove image '$id': ${error.message}", error)
    }
  }

  suspend fun image(id: String): StyleImageHandle? {
    style.owner.requireOpen()
    val binding = style.readyLoadedStyle() ?: return null
    val identity = style.readHandle(binding) { binding.lookupImageToken(id) } ?: return null
    return if (style.owner.isCurrent(binding)) StyleImageHandleImpl(id, style, binding, identity)
    else null
  }

  /** Missing images can be supplied before the style is ready. */
  fun supply(binding: StyleBinding, id: String, image: ResolvedStyleImage) {
    if (
      !style.isCurrentLoadedStyle(binding) ||
        !binding.isLoaded ||
        !style.isImageWritable(id) ||
        isExplicitImage(id)
    ) {
      return
    }
    val definition = StyleImageDefinition(id, image.image, image.sdf, image.stretch)
    binding.setImage(definition).invokeOnCompletion { error ->
      if (error is StyleMutationException) reportRejectedStyleWrite("Image '$id'", null, error)
    }
  }

  private fun writeImage(
    binding: StyleBinding,
    id: String,
    definition: StyleImageDefinition?,
    reportRejection: Boolean = true,
  ): StyleCommand {
    if (definition != null) explicitImages.add(id) else explicitImages.remove(id)
    val command = if (definition == null) binding.removeImage(id) else binding.setImage(definition)
    command.invokeOnCompletion { error ->
      if (error is StyleMutationException && reportRejection) {
        reportRejectedStyleWrite("Image '$id'", null, error)
      }
    }
    return command
  }

  private fun readyBinding(target: String): StyleBinding? {
    style.owner.requireOpen()
    val binding = style.readyLoadedStyle()
    if (binding == null) MapLog.w { "Skipped the command to $target: no style is ready" }
    return binding
  }

  private fun requireSourceWritable(id: String) {
    require(id.isNotBlank()) { "Source ID must not be blank" }
    style.requireSourceWritable(id)
  }

  private fun requireImageWritable(id: String) {
    require(id.isNotBlank()) { "Image ID must not be blank" }
    style.requireImageWritable(id)
  }
}
