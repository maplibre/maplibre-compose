package org.maplibre.compose.source

import androidx.compose.runtime.Immutable

/**
 * A feature property whose value MapLibre promotes to each feature's ID, used for feature-state and
 * `id` expression lookups: the style spec's `promoteId` source property.
 *
 * Values may be added in minor releases; use an `else` branch when matching.
 */
@Immutable
public sealed interface PromoteId {
  /**
   * Promotes the feature property named [property] across every source layer.
   *
   * @throws IllegalArgumentException if [property] is blank.
   */
  public data class Property(public val property: String) : PromoteId {
    init {
      require(property.isNotBlank()) { "Promoted property name must not be blank" }
    }
  }

  /**
   * Promotes a different feature property for each source layer.
   *
   * @property properties Maps each source-layer name to the property name promoted in that layer.
   * @throws IllegalArgumentException if [properties] is empty or contains a blank key or value.
   */
  public data class BySourceLayer(public val properties: Map<String, String>) : PromoteId {
    init {
      require(properties.isNotEmpty()) { "PromoteId.BySourceLayer must not be empty" }
      require(properties.all { (layer, prop) -> layer.isNotBlank() && prop.isNotBlank() }) {
        "PromoteId.BySourceLayer source layer and property names must not be blank"
      }
    }
  }
}

/** Keeps [PromoteId] open so callers' `when` requires an `else` branch. */
internal data object UnspecifiedPromoteId : PromoteId
