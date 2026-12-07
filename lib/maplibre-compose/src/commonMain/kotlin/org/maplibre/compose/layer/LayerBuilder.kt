package org.maplibre.compose.layer

import kotlinx.library.watchdog.ExemptionReason
import kotlinx.library.watchdog.IntentionallyOpen
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.value.BooleanValue
import org.maplibre.compose.interaction.FeatureInteractionsBuilder
import org.maplibre.compose.interaction.internal.FeatureInteractions

/** Marks builders in the layer configuration DSL. */
@DslMarker
@Target(AnnotationTarget.CLASS, AnnotationTarget.TYPE)
public annotation class MapLayerDsl

/**
 * Common configuration properties shared by every typed layer builder.
 *
 * Omitted properties keep their defaults, and reading a property returns its current value.
 */
@MapLayerDsl
@IntentionallyOpen(
  reason = ExemptionReason.API_DESIGN,
  description = "Shared base builder for built-in and plugin layer builders.",
)
public abstract class LayerBuilder protected constructor() {
  /**
   * The minimum zoom level for the layer. At zoom levels less than this, the layer will be hidden.
   * A value in the range of `[0..24]`.
   */
  public var minZoom: Float = 0.0f

  /**
   * The maximum zoom level for the layer. At zoom levels equal to or greater than this, the layer
   * will be hidden. A value in the range of `[0..24]`.
   */
  public var maxZoom: Float = 24.0f

  /** Whether the layer should be displayed. */
  public var visible: Boolean = true
}

/** Common configuration properties shared by vector-source layer builders. */
@MapLayerDsl
public abstract class VectorLayerBuilder internal constructor() : LayerBuilder() {
  /**
   * An expression specifying conditions on source features. Only features that match the filter are
   * displayed. Zoom expressions in filters are only evaluated at integer zoom levels. The
   * expression may use feature properties. The
   * [feature state][org.maplibre.compose.expression.dsl.Feature.state] expression is not supported.
   */
  public var filter: Expression<BooleanValue>? = null

  internal var featureInteractions: FeatureInteractions = FeatureInteractions()

  /**
   * Sets this layer's click handlers and hit padding. Calling this again replaces the previous
   * declaration; see [FeatureInteractionsBuilder].
   */
  public fun interactions(block: FeatureInteractionsBuilder.() -> Unit) {
    featureInteractions = FeatureInteractionsBuilder().apply(block).build()
  }
}
