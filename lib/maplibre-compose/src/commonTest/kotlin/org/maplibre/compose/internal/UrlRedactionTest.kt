package org.maplibre.compose.internal

import kotlin.test.Test
import kotlin.test.assertEquals

class UrlRedactionTest {

  @Test
  fun a_url_keeps_only_its_scheme_and_host() {
    assertEquals(
      "https://tiles.example.com/…",
      redactUrl("https://tiles.example.com/14/8185/5448.pbf?key=secret"),
    )
    assertEquals("https://example.com:8080", redactUrl("https://user:secret@example.com:8080"))
    assertEquals("https://example.com/…", redactUrl("https://example.com?access_token=secret"))
    assertEquals("file:///…", redactUrl("file:///home/user/tiles/14/8185/5448.pbf"))
    assertEquals("asset:…", redactUrl("asset:style.json"))
    assertEquals("…", redactUrl("style.json"))
  }

  @Test
  fun text_keeps_everything_but_the_urls() {
    assertEquals(
      "loading style failed: https://example.com/… returned 401.",
      "loading style failed: https://example.com/style.json?key=secret returned 401."
        .withRedactedUrls(),
    )
    assertEquals(
      "The resource `https://tiles.example.com/…` not found (code 4)",
      "The resource `https://tiles.example.com/14/8185/5448.pbf` not found (code 4)"
        .withRedactedUrls(),
    )
    assertEquals(
      "(see https://example.com/…)",
      "(see https://example.com/a/b?c=d)".withRedactedUrls(),
    )
    assertEquals(
      "Request https://example.com/… failed",
      "Request https://user:sec'ret@example.com/14/8185/5448.pbf failed".withRedactedUrls(),
    )
    assertEquals("'https://example.com/…'", "'https://example.com/a?b=c'".withRedactedUrls())
    assertEquals("no URL: 14/8185/5448", "no URL: 14/8185/5448".withRedactedUrls())
  }
}
