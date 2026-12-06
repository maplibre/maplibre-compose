package org.maplibre.compose.expression.internal

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.expression.Expression
import org.maplibre.compose.expression.ExpressionNode
import org.maplibre.compose.expression.compile
import org.maplibre.compose.expression.dsl.const
import org.maplibre.compose.expression.value.ImageValue
import org.maplibre.compose.expression.visit

/**
 * Native's location indicator reads images with `asConstant()`: even `["image", name]` aborts
 * rendering. Resolve managed images normally, then expose only a constant image name.
 */
internal data class ConstantImageExpression(val expression: Expression<ImageValue?>?) :
  ExpressionNode<ImageValue?> {
  // Image IDs do not change the expression's structure. Probe without registering resources so
  // unsupported expressions can be omitted and reported only after the layer is committed.
  val isSupported: Boolean
    get() = constant(expression?.compile(ProbeContext) ?: JsonNull) != null

  override fun compile(context: ExpressionContext): JsonElement =
    constant(expression?.compile(context) ?: JsonNull) ?: JsonNull

  override fun visit(block: (Expression<*>) -> Unit) {
    block(this)
    expression?.visit(block)
  }

  private fun constant(compiled: JsonElement): JsonElement? =
    when {
      compiled is JsonNull || compiled.isJsonString() -> compiled
      compiled is JsonArray &&
        compiled.size == 2 &&
        compiled[0] == ImageOperator &&
        compiled[1].isJsonString() -> compiled[1]
      else -> null
    }

  private fun JsonElement.isJsonString() = this is JsonPrimitive && isString

  private object ProbeContext : ExpressionContext by ExpressionContext.None {
    override val emScale = const(1f)
    override val spScale = const(1f)
    override val dpScale = const(1f)

    override fun resolveBitmap(bitmap: BitmapLiteral): String = ""

    override fun resolvePainter(painter: PainterLiteral): String = ""
  }

  private companion object {
    val ImageOperator = JsonPrimitive("image")
  }
}
