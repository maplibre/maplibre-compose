package org.maplibre.compose.interaction.internal

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.maplibre.compose.interaction.ClickHandler
import org.maplibre.compose.interaction.ClickTiming
import org.maplibre.compose.interaction.FeatureClickHandler

internal data class InteractionCallbacks(
  val click: ClickHandler? = null,
  val unhandledClick: ClickHandler? = null,
  val doubleClick: ClickHandler? = null,
  val unhandledDoubleClick: ClickHandler? = null,
  val longClick: ClickHandler? = null,
  val unhandledLongClick: ClickHandler? = null,
  val features: List<FeatureInteractionRow> = emptyList(),
)

internal data class FeatureInteractions(
  val hitPadding: Dp = 0.dp,
  val onClick: FeatureClickHandler? = null,
  val onDoubleClick: FeatureClickHandler? = null,
  val onLongClick: FeatureClickHandler? = null,
  val clickTiming: ClickTiming = ClickTiming.Instant,
) {
  /** Whether a tap that hits this row is a click at once, with no wait for a second tap. */
  val clicksInstantly: Boolean
    get() = onClick != null && onDoubleClick == null && clickTiming == ClickTiming.Instant
}

internal data class FeatureInteractionRow(
  val layerIds: Set<String>,
  val interactions: FeatureInteractions,
)
