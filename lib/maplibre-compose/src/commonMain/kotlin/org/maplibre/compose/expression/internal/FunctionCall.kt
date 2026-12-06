package org.maplibre.compose.expression.internal

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.expression.CallArgument
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.ExpressionNode
import org.maplibre.compose.expression.compileArgument
import org.maplibre.compose.expression.value.ExpressionValue
import org.maplibre.compose.expression.visitArgument

/** An [Expression] representing a function call. */
internal data class FunctionCall
private constructor(val name: String, val args: List<CallArgument>) :
  ExpressionNode<ExpressionValue> {
  override fun compile(context: ExpressionContext): JsonElement =
    JsonArray(listOf(JsonPrimitive(name)) + args.map { it.compileArgument(context) })

  override fun visit(block: (Expression<*>) -> Unit) {
    block(this)
    args.forEach { it.visitArgument(block) }
  }

  companion object {
    /**
     * Creates a call with a snapshot of [args]. Later changes to the list do not affect the call.
     */
    fun of(name: String, args: List<CallArgument>): FunctionCall = FunctionCall(name, args.toList())
  }
}
