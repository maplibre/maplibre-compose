package org.maplibre.compose.style.internal

import org.maplibre.compose.layer.LayerSummary
import org.maplibre.compose.source.Source

/**
 * What a style composition reads from the loaded style it declares content for: the base style's
 * layers and sources, which the content may not redeclare, whether that style is still loaded, and
 * the platform's animator duration scale.
 */
internal class BaseStyleContext(
  val baseLayers: List<LayerSummary> = emptyList(),
  val baseSources: Map<String, Source> = emptyMap(),
  private val loaded: () -> Boolean = { true },
  private val durationScale: () -> Float = { 1f },
) {
  /** False once the loaded style has unloaded; a composition then stops publishing revisions. */
  val isLoaded: Boolean
    get() = loaded()

  /**
   * The scale that every layer transition is multiplied by. A composition reads it as snapshot
   * state where the platform's value is one, so a change republishes the composed layers.
   */
  val animatorDurationScale: Float
    get() = durationScale()
}

/** The context that a style composition against this loaded style reads. */
internal fun StyleBinding.toBaseStyleContext(): BaseStyleContext =
  BaseStyleContext(baseLayers, baseSources, { isLoaded }, { animatorDurationScale })
