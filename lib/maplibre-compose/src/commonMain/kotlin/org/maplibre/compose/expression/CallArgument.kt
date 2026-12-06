package org.maplibre.compose.expression

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.maplibre.compose.expression.internal.ExpressionContext

/**
 * An argument to [call][org.maplibre.compose.expression.dsl.call]: an [Expression], or a value from
 * [verbatim][org.maplibre.compose.expression.dsl.verbatim] or
 * [options][org.maplibre.compose.expression.dsl.options].
 */
public sealed interface CallArgument

/** A [CallArgument] written to the style JSON as-is. */
internal data class Verbatim(val json: JsonElement) : CallArgument

internal fun CallArgument.compileArgument(context: ExpressionContext): JsonElement =
  when (this) {
    is Expression<*> -> compile(context)
    is Options -> JsonObject(entries.mapValues { it.value.compile(context) })
    is Verbatim -> json
  }

internal fun CallArgument.visitArgument(block: (Expression<*>) -> Unit) {
  when (this) {
    is Expression<*> -> visit(block)
    is Options -> entries.values.forEach { it.visit(block) }
    is Verbatim -> {}
  }
}
