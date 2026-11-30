@file:JsModule("@maplibre/maplibre-gl-style-spec")

package org.maplibre.compose.gljs

import kotlin.js.JsAny

/** The pinned style-spec evaluator, shared with GL JS rather than a second expression language. */
internal external fun createPropertyExpression(
  value: JsAny,
  rootKey: String,
  specification: JsAny,
): JsAny

/** Compiles a layer filter, as GL JS does for each layer it queries. */
internal external fun featureFilter(
  filter: JsAny,
  rootKey: String,
  globalState: JsAny?,
): JsAny
