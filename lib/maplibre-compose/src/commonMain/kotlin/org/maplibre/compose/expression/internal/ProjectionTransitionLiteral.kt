package org.maplibre.compose.expression.internal

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.ExperimentalMaplibreComposeApi
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.value.ProjectionValue
import org.maplibre.compose.style.ProjectionTransition

/** A [Literal] representing a [ProjectionTransition] value. */
@OptIn(ExperimentalMaplibreComposeApi::class)
internal data class ProjectionTransitionLiteral
private constructor(override val value: ProjectionTransition) :
  Literal<ProjectionValue, ProjectionTransition> {
  // Never wrapped: the spec reads a bare `[from, to, progress]` as a projection transition state,
  // while a `literal` array is typed as an array and fails projection validation.
  override fun compile(context: ExpressionContext, inLiteral: Boolean): JsonElement =
    JsonArray(
      listOf(
        JsonPrimitive(value.from.value),
        JsonPrimitive(value.to.value),
        JsonPrimitive(value.progress),
      ),
    )

  override fun visit(block: (Expression<*>) -> Unit): Unit = block(this)

  companion object {
    fun of(value: ProjectionTransition): ProjectionTransitionLiteral =
      ProjectionTransitionLiteral(value)
  }
}
