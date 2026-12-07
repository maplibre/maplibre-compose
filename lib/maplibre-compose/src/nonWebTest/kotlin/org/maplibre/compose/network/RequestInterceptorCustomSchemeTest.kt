package org.maplibre.compose.network

import kotlin.test.Test
import kotlin.test.assertTrue
import org.maplibre.compose.map.internal.BridgeMapFixture
import org.maplibre.compose.map.internal.unusedLoopbackPort
import org.maplibre.compose.network.internal.MapResourceConfig
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.testing.RecordingList
import org.maplibre.compose.testing.runMapTest

class RequestInterceptorCustomSchemeTest {

  @Test
  fun the_engine_fetches_the_rewritten_url_without_reapplying_the_interceptor() = runMapTest {
    val seenUrls = RecordingList<String>()
    val fixture =
      BridgeMapFixture.create(
        resourceConfig =
          MapResourceConfig(
            interceptor =
              MapRequestInterceptor { request ->
                seenUrls += request.url
                // A second application on the rewritten URL would append the marker.
                MapRequestTransform(
                  url =
                    if (request.url.startsWith("custom://")) RewrittenUrl
                    else "${request.url}?again",
                )
              },
          ),
      )
    fixture.use {
      it.session.setBaseStyle(BaseStyle.Uri("custom://style.json"))
      it.awaitUntil("the rewritten load to fail") { it.errors.isNotEmpty() }
    }
    assertTrue(
      seenUrls.toList().any { it.startsWith("custom://") },
      "the interceptor never saw the custom scheme: $seenUrls",
    )
    assertTrue(
      seenUrls.all { it.startsWith("custom://") },
      "the interceptor received an already-rewritten URL: $seenUrls",
    )
  }

  @Test
  fun a_url_the_interceptor_keeps_is_still_sent() = runMapTest {
    val styleUrl = "http://127.0.0.1:${unusedLoopbackPort()}/style.json"
    val seenUrls = RecordingList<String>()
    val fixture =
      BridgeMapFixture.create(
        resourceConfig =
          MapResourceConfig(
            interceptor =
              MapRequestInterceptor { request ->
                seenUrls += request.url
                null
              },
          ),
      )
    fixture.use {
      it.session.setBaseStyle(BaseStyle.Uri(styleUrl))
      it.awaitUntil("the kept URL to be requested and fail") {
        styleUrl in seenUrls.toList() && it.errors.isNotEmpty()
      }
    }
  }

  private companion object {
    const val RewrittenUrl = "https://example.invalid/style.json"
  }
}
