package org.maplibre.compose.network.internal

import org.maplibre.compose.network.MapResourceRequest
import org.maplibre.nativeffi.HttpHeaderRule
import org.maplibre.nativeffi.HttpHeaderTransform
import org.maplibre.nativeffi.RuntimeHandle
import org.maplibre.nativeffi.setHeader
import org.maplibre.nativeffi.setHttpHeaderTransform

internal actual fun RuntimeHandle.installHttpHeaderRules(rules: List<HttpHeaderRule>) {
  discarding.setHttpHeaderTransform(HttpHeaderTransform(rules = rules))
}

internal actual fun RuntimeHandle.installHttpHeaderCallback(config: MapResourceConfig) {
  discarding.setHttpHeaderTransform(
    HttpHeaderTransform(
      callback = { kind, url, response ->
        val mapRequest = MapResourceRequest(url, kind.toCommon())
        config.interceptor.headersOrNone(mapRequest).forEach { (name, value) ->
          response.setHeader(name, value)
        }
      },
    ),
  )
}
