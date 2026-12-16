package org.maplibre.compose.extraplugins

import org.maplibre.compose.ExperimentalMaplibreComposeApi
import org.maplibre.compose.expression.value.ProjectionType

/**
 * NSIDC Sea Ice Polar Stereographic North (`EPSG:3413`) projection.
 *
 * Requires [ExtraPlugins] to be registered on the runtime.
 */
@ExperimentalMaplibreComposeApi
public val ProjectionType.Companion.Epsg3413: ProjectionType
  get() = ProjectionType.custom("EPSG:3413")

/**
 * Equirectangular / Plate Carrée (`EPSG:4326`) projection.
 *
 * Requires [ExtraPlugins] to be registered on the runtime.
 */
@ExperimentalMaplibreComposeApi
public val ProjectionType.Companion.Epsg4326: ProjectionType
  get() = ProjectionType.custom("EPSG:4326")
