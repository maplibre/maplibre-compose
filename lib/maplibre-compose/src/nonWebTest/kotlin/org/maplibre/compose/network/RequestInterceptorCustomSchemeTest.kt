package org.maplibre.compose.network

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertTrue
import org.maplibre.compose.map.internal.BridgeMapFixture
import org.maplibre.compose.map.internal.unusedLoopbackPort
import org.maplibre.compose.network.internal.MapResourceConfig
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.testing.RecordingList
import org.maplibre.compose.testing.runMapTest

class RequestInterceptorCustomSchemeTest {

  @Test
  fun the_engine_fetches_the_rewritten_url_and_asks_it_for_headers() = runMapTest {
    val rewritten = RecordingList<String>()
    val headerUrls = RecordingList<String>()
    val fixture =
      BridgeMapFixture.create(
        resourceConfig =
          MapResourceConfig(
            interceptor =
              MapRequestInterceptor(
                rewriteUrl = { request ->
                  rewritten += request.url
                  // A second application would append the marker to the rewritten URL.
                  if (request.url.startsWith("custom://")) RewrittenUrl else "${request.url}?again"
                },
                headers = { request ->
                  headerUrls += request.url
                  emptyMap()
                },
              ),
          ),
      )
    fixture.use {
      it.session.setBaseStyle(BaseStyle.Uri("custom://style.json"))
      it.awaitUntil("the rewritten load to fail") { it.errors.isNotEmpty() }
    }
    assertTrue(
      rewritten.toList().any { it.startsWith("custom://") },
      "the interceptor never saw the custom scheme: $rewritten",
    )
    assertTrue(
      rewritten.all { it.startsWith("custom://") },
      "a hook received an already-rewritten URL: $rewritten",
    )
    assertContains(headerUrls.toList(), RewrittenUrl)
    assertTrue(
      headerUrls.none { it.endsWith("?again") },
      "the rewrite was applied twice: $headerUrls",
    )
  }

  @Test
  fun a_url_the_interceptor_keeps_is_still_sent() = runMapTest {
    val styleUrl = "http://127.0.0.1:${unusedLoopbackPort()}/style.json"
    val headerUrls = RecordingList<String>()
    val fixture =
      BridgeMapFixture.create(
        resourceConfig =
          MapResourceConfig(
            interceptor =
              MapRequestInterceptor(
                rewriteUrl = { null },
                headers = { request ->
                  headerUrls += request.url
                  emptyMap()
                },
              ),
          ),
      )
    fixture.use {
      it.session.setBaseStyle(BaseStyle.Uri(styleUrl))
      // Native asks for headers only for a request it sends, after the URL transform answered.
      it.awaitUntil("the kept URL to be sent") { styleUrl in headerUrls.toList() }
    }
  }

  private companion object {
    const val RewrittenUrl = "https://example.invalid/style.json"
  }
}
