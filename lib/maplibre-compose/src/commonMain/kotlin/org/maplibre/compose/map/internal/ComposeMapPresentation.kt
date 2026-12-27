package org.maplibre.compose.map.internal

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Modifier
import org.maplibre.compose.interaction.internal.FeatureClickDispatcher
import org.maplibre.compose.interaction.internal.GestureInputTarget
import org.maplibre.compose.map.MapPresentationOwnerToken
import org.maplibre.compose.map.MapState

/** Identifies the platform presentation host that owns the current UI surface. */
@Composable @ReadOnlyComposable internal expect fun mapPresentationHostIdentity(): Any

/** Creates the presentation before composing its input and surface. Null means it has closed. */
@Composable
internal expect fun rememberComposeMapPresentation(
  state: MapState,
  presentationOwner: MapPresentationOwnerToken,
  options: MapViewOptions,
): ComposeMapPresentation?

internal class ComposeMapPresentation(
  val target: GestureInputTarget,
  val clicks: FeatureClickDispatcher,
  val onEngagedChanged: (Boolean) -> Unit,
  val surface: @Composable (Modifier) -> Unit,
)
