package org.maplibre.compose.expression.internal

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.ExpressionNode
import org.maplibre.compose.expression.compile
import org.maplibre.compose.expression.value.ExpressionValue
import org.maplibre.compose.expression.visit

/** The value of a layer property that maps names to expressions. */
internal data class MapLiteral(val entries: Map<String, Expression<*>>) :
  ExpressionNode<ExpressionValue> {
  override fun compile(context: ExpressionContext): JsonElement =
    JsonObject(entries.mapValues { (_, value) -> value.compile(context) })

  override fun visit(block: (Expression<*>) -> Unit) {
    block(this)
    entries.values.forEach { it.visit(block) }
  }
}
