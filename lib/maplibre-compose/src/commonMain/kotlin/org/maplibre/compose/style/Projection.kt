package org.maplibre.compose.style

import androidx.compose.runtime.Immutable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.expression.value.ProjectionType
import org.maplibre.compose.expression.value.ProjectionValue
import org.maplibre.compose.style.internal.putExpression

/**
 * The style's map projection.
 *
 * The default matches the style spec's `projection` object. The expression may use the zoom level
 * to interpolate between projections.
 *
 * @property type The projection: a [ProjectionType], a [ProjectionTransition], or an expression
 *   that resolves to one of them.
 */
@Immutable
public data class Projection(
  public val type: Expression<ProjectionValue> = const(ProjectionType.Mercator),
) {
  /** Creates a [Projection] using the constant named projection [type]. */
  public constructor(type: ProjectionType) : this(const(type))

  internal fun toJson(): JsonObject = buildJsonObject { putExpression("type", type) }
}

/**
 * A blend between [from] and [to] at [progress], the style spec's `projectionDefinition` literal
 * `["from", "to", progress]`.
 *
 * @property from The starting projection, used when [progress] is `0`.
 * @property to The ending projection, used when [progress] is `1`.
 * @property progress Blend factor in `0..1`.
 */
@Immutable
public data class ProjectionTransition(
  public val from: ProjectionType,
  public val to: ProjectionType,
  public val progress: Float,
) {
  init {
    require(progress.isFinite() && progress in 0f..1f) {
      "Projection transition progress must be in 0..1, was $progress"
    }
  }
}
