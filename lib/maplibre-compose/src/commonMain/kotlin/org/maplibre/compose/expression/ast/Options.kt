package org.maplibre.compose.expression.ast

/** A [CallArgument] representing a JSON object whose values are expressions. */
internal data class Options(val entries: Map<String, Expression<*>>) : CallArgument
