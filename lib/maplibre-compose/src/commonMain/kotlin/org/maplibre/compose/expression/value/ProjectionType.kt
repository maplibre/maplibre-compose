package org.maplibre.compose.expression.value

import androidx.compose.runtime.Immutable
import kotlin.jvm.JvmInline
import org.maplibre.compose.ExperimentalMaplibreComposeApi

/**
 * A named map projection. See [Projection][org.maplibre.compose.style.Projection].
 *
 * Values may be added in minor releases; use an `else` branch when matching.
 */
@Immutable
@JvmInline
public value class ProjectionType internal constructor(override val value: String) :
  EnumValue, ProjectionValue {
  public companion object : EnumType<ProjectionType> {
    /** The Web Mercator projection. */
    public val Mercator: ProjectionType = ProjectionType("mercator")

    /** A globe projection at every zoom level. */
    @ExperimentalMaplibreComposeApi
    public val VerticalPerspective: ProjectionType = ProjectionType("vertical-perspective")

    /** [VerticalPerspective] below zoom 11, interpolating to [Mercator] by zoom 12. */
    @ExperimentalMaplibreComposeApi public val Globe: ProjectionType = ProjectionType("globe")

    /** The built-in identity projection, passing longitude and latitude through unchanged. */
    @ExperimentalMaplibreComposeApi public val Identity: ProjectionType = ProjectionType("identity")

    /**
     * Creates a reference to a registered custom projection by its namespaced [name], such as
     * `"EPSG:3413"` or `"org.maplibre.planar"`.
     *
     * @throws IllegalArgumentException if [name] is blank or does not contain `:` or `.`.
     */
    @ExperimentalMaplibreComposeApi
    public fun custom(name: String): ProjectionType {
      require(name.isNotBlank() && (':' in name || '.' in name)) {
        "Custom projection name must be namespaced with ':' or '.', was '$name'"
      }
      return ProjectionType(name)
    }

    @OptIn(ExperimentalMaplibreComposeApi::class)
    public override val entries: List<ProjectionType> =
      listOf(Mercator, VerticalPerspective, Globe, Identity)
  }
}
