package org.maplibre.compose.network.internal

import org.maplibre.nativeffi.HttpHeaderRule
import org.maplibre.nativeffi.HttpHeaderTransformRules
import org.maplibre.nativeffi.RuntimeHandle
import org.maplibre.nativeffi.setHttpHeaderTransform

internal actual fun RuntimeHandle.installHttpHeaderRules(rules: List<HttpHeaderRule>) {
  discarding.setHttpHeaderTransform(HttpHeaderTransformRules(rules = rules))
}

internal actual fun RuntimeHandle.installHttpHeaderCallback(config: MapResourceConfig) {
  // The browser binding has no per-request header callback, so MapRequestInterceptor.headers is
  // never called.
}
