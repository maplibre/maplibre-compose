package org.maplibre.compose.sources

import org.maplibre.compose.style.MlnFfiStyleBinding

/**
 * Reads whether subsequent tile requests omit persistent storage writes for this source.
 *
 * Changing this value does not clear tiles already cached or reload tiles already in memory.
 * Sources that do not fetch tiles retain the value as metadata only. This query is available on
 * Android, iOS, and desktop. It is not available in the browser, where the map keeps its cache in
 * memory and never writes to persistent storage.
 *
 * @return the value, or null if this handle has expired.
 */
public suspend fun SourceHandle.isVolatile(): Boolean? {
  val binding = implementation.style as MlnFfiStyleBinding
  return implementation.read {
    binding.sourceVolatile(id)
  }
}

/**
 * Submits a change to the source's native storage policy and returns without waiting for native
 * work. A rejected write is logged. An expired handle does nothing and logs a warning. See
 * [SourceHandle.isVolatile].
 */
public fun MutableSourceHandle.setVolatile(value: Boolean) {
  implementation.definitionOperation {
    (implementation.style as MlnFfiStyleBinding).setSourceVolatile(id, value)
  }
}
