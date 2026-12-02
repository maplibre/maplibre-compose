package org.maplibre.compose.resource

import org.maplibre.nativeffi.HttpHeaderRule
import org.maplibre.nativeffi.HttpHeaderTransformRules
import org.maplibre.nativeffi.RuntimeHandle
import org.maplibre.nativeffi.setHttpHeaderTransform

internal actual fun RuntimeHandle.installHttpHeaderRules(rules: List<HttpHeaderRule>) {
  discarding.setHttpHeaderTransform(HttpHeaderTransformRules(rules = rules))
}

internal actual fun RuntimeHandle.installHttpHeaderCallback(config: MapResourceConfig) {
  // The browser FFI binding supports declarative header rules (MapRequestRules) and asynchronous
  // URL transform callbacks, but not synchronous per-request HTTP header callbacks.
}
