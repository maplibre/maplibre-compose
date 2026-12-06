package org.maplibre.compose.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import org.maplibre.compose.logging.MapLogLevel
import org.maplibre.compose.logging.MapLogRecord
import org.maplibre.compose.logging.MapLogger
import org.maplibre.compose.logging.MapLogging
import org.maplibre.compose.network.internal.acceptsOrDeclines
import org.maplibre.compose.network.internal.headersOrNone
import org.maplibre.compose.network.internal.rewrittenUrl

class MapRequestInterceptorTest {

  @Test
  fun a_blank_rewrite_keeps_the_incoming_url() {
    val interceptor = MapRequestInterceptor(rewriteUrl = { "   " })
    assertEquals(Request.url, interceptor.rewrittenUrl(Request))
  }

  @Test
  fun a_null_interceptor_keeps_the_url_and_adds_no_headers() {
    val interceptor: MapRequestInterceptor? = null
    assertEquals(Request.url, interceptor.rewrittenUrl(Request))
    assertEquals(emptyMap(), interceptor.headersOrNone(Request))
  }

  @Test
  fun an_interceptor_exception_keeps_the_original_request() {
    val interceptor =
      MapRequestInterceptor(
        rewriteUrl = { error("token store exploded") },
        headers = { error("token store exploded") },
      )
    assertEquals(Request.url, interceptor.rewrittenUrl(Request))
    assertEquals(emptyMap(), interceptor.headersOrNone(Request))
  }

  @Test
  fun an_interceptor_exception_is_logged_as_a_warning() {
    val records = mutableListOf<MapLogRecord>()
    val previous = MapLogging.logger
    MapLogging.logger = MapLogger { records += it }
    try {
      val interceptor = MapRequestInterceptor(rewriteUrl = { error("token store exploded") })
      assertEquals(Request.url, interceptor.rewrittenUrl(Request))
    } finally {
      MapLogging.logger = previous
    }
    val record = records.single()
    assertEquals(MapLogLevel.Warning, record.level)
    assertEquals("token store exploded", record.throwable?.message)
    // The rest of the URL can hold a token, so the message shows only the scheme and host.
    assertEquals(
      "The request interceptor failed to rewrite the URL of https://tiles.example.com/…",
      record.message,
    )
  }

  @Test
  fun a_provider_exception_logs_a_custom_scheme_url_by_its_scheme_alone() {
    val records = mutableListOf<MapLogRecord>()
    val previous = MapLogging.logger
    MapLogging.logger = MapLogger { records += it }
    try {
      val provider =
        MapResourceProvider(accepts = { error("classifier exploded") }, load = { error("unused") })
      provider.acceptsOrDeclines(
        MapResourceRequest("app:tiles/14/8185/5448.pbf?key=secret", MapResourceKind.Tile),
      )
    } finally {
      MapLogging.logger = previous
    }
    assertEquals("The resource provider failed to classify app:…", records.single().message)
  }

  @Test
  fun to_string_shows_only_the_scheme_and_host_of_the_url() {
    val request =
      MapResourceRequest("https://tiles.example.com/1/2/3.pbf?key=secret", MapResourceKind.Tile)

    assertTrue("https://tiles.example.com/…" in request.toString(), request.toString())
    assertFalse("secret" in request.toString(), request.toString())
    assertFalse("1/2/3" in request.toString(), request.toString())
  }

  @Test
  fun a_fatal_interceptor_error_propagates() {
    val interceptor = MapRequestInterceptor(rewriteUrl = { throw FatalTestError() })
    try {
      interceptor.rewrittenUrl(Request)
      error("expected FatalTestError")
    } catch (_: FatalTestError) {}
  }

  @Test
  fun an_accepts_exception_declines_the_request() {
    val provider =
      MapResourceProvider(accepts = { error("classifier exploded") }, load = { error("unused") })
    assertFalse(provider.acceptsOrDeclines(Request))
  }

  @Test
  fun a_fatal_accepts_error_propagates() {
    val provider =
      MapResourceProvider(accepts = { throw FatalTestError() }, load = { error("unused") })
    try {
      provider.acceptsOrDeclines(Request)
      error("expected FatalTestError")
    } catch (_: FatalTestError) {}
  }

  @Test
  fun a_scheme_provider_accepts_only_that_scheme() = runTest {
    val provider = MapResourceProvider("app") { "body".encodeToByteArray() }
    assertTrue(provider.accepts(MapResourceRequest("app://style.json", MapResourceKind.Style)))
    assertTrue(provider.accepts(MapResourceRequest("APP://style.json", MapResourceKind.Style)))
    assertFalse(
      provider.accepts(
        MapResourceRequest("https://example.test/style.json", MapResourceKind.Style),
      ),
    )
    val load = provider.load(MapResourceLoadRequest("app://style.json", MapResourceKind.Style))
    val bytes = load as MapResourceLoad.Bytes
    assertEquals("body", bytes.bytes.decodeToString())
  }

  private companion object {
    val Request = MapResourceRequest("https://tiles.example.com/style.json", MapResourceKind.Style)
  }
}

private class FatalTestError : Error("heap")
