package org.maplibre.compose.map.internal

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import org.maplibre.compose.map.LocalDesktopMapPresentationHost
import org.maplibre.compose.map.MapPresentationOwnerToken
import org.maplibre.compose.map.MapState
import org.maplibre.compose.map.mapHostFactory

/** Gives Compose value-based keys reference-identity semantics for physical host resources. */
internal class ReferenceIdentityKey(private val value: Any) {
  override fun equals(other: Any?): Boolean = other is ReferenceIdentityKey && value === other.value

  override fun hashCode(): Int = System.identityHashCode(value)
}

private object NoDesktopMapPresentationHost

@Composable
@ReadOnlyComposable
internal actual fun mapPresentationHostIdentity(): Any =
  (LocalMapHostFactory.current ?: LocalDesktopMapPresentationHost.current)?.let(
    ::ReferenceIdentityKey,
  ) ?: NoDesktopMapPresentationHost

@Composable
internal actual fun rememberComposeMapPresentation(
  state: MapState,
  presentationOwner: MapPresentationOwnerToken,
  options: MapViewOptions,
): ComposeMapPresentation? {
  val hostFactory =
    LocalMapHostFactory.current
      ?: LocalDesktopMapPresentationHost.current?.mapHostFactory
      ?: return null
  return rememberEngineComposeMapPresentation(
    hostFactory = hostFactory,
    state = state,
    presentationOwner = presentationOwner,
    options = options,
  )
}
