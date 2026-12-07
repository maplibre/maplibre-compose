package org.maplibre.compose.network

import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import org.maplibre.compose.map.internal.BridgeMapFixture
import org.maplibre.compose.network.internal.MapResourceConfig
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.testing.RecordingList
import org.maplibre.compose.testing.runMapTest

class DesktopRequestInterceptorTest {

  /** A request as the server received it. */
  private data class Received(val pathAndQuery: String, val header: String?, val userAgent: String?)

  @Test
  fun native_sends_the_url_and_headers_that_the_interceptor_produces() = runMapTest {
    val received = RecordingList<Received>()
    val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    server.createContext("/") { exchange ->
      received +=
        Received(
          exchange.requestURI.rawPath + "?" + exchange.requestURI.rawQuery,
          exchange.requestHeaders.getFirst(HeaderName),
          exchange.requestHeaders.getFirst("User-Agent"),
        )
      val body = EmptyStyle.encodeToByteArray()
      exchange.responseHeaders.add("Content-Type", "application/json")
      exchange.sendResponseHeaders(200, body.size.toLong())
      exchange.responseBody.use { it.write(body) }
    }
    server.start()
    try {
      val origin = "http://127.0.0.1:${server.address.port}"
      val styleUrl = "$origin/style.json?v=1"
      val interceptor = MapRequestInterceptor { request ->
        if (request.kind == MapResourceKind.Style && request.url.startsWith("$origin/style.json")) {
          MapRequestTransform(
            url = "${request.url}&key=a%20b",
            headers = mapOf(HeaderName to "yes", "User-Agent" to "InterceptorTest/1.0"),
          )
        } else {
          null
        }
      }
      val fixture =
        BridgeMapFixture.create(resourceConfig = MapResourceConfig(interceptor = interceptor))
      fixture.use {
        it.session.setBaseStyle(BaseStyle.Uri(styleUrl))
        it.awaitUntil("the style request to reach the server") { received.isNotEmpty() }
      }

      assertEquals(
        Received("/style.json?v=1&key=a%20b", "yes", "InterceptorTest/1.0"),
        received.first(),
      )
    } finally {
      server.stop(0)
    }
  }

  private companion object {
    const val HeaderName = "X-Interceptor-Test"
    const val EmptyStyle = """{"version":8,"sources":{},"layers":[]}"""
  }
}
