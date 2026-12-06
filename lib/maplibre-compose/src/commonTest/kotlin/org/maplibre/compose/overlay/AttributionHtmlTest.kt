package org.maplibre.compose.overlay

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.em
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AttributionHtmlTest {
  @Test
  fun preservesNonBreakingAndOtherUnicodeSpaces() {
    assertEquals(
      "©\u00A0OpenStreetMap contributors",
      parseAttributionHtml(
          "<a href='https://www.osm.org/copyright'>©&nbsp;OpenStreetMap contributors</a>",
        )
        .text,
    )
    assertEquals(
      "©\u00A0OpenStreetMap",
      parseAttributionHtml("©&#160;OpenStreetMap").text,
    )
    assertEquals(
      "©\u00A0OpenStreetMap",
      parseAttributionHtml("©&#xA0;OpenStreetMap").text,
    )
    assertEquals(
      "©\u00A0OpenStreetMap",
      parseAttributionHtml("©\u00A0OpenStreetMap").text,
    )
    assertEquals("a \u00A0 b", parseAttributionHtml("a &nbsp; b").text)
    assertEquals("1\u2009000", parseAttributionHtml("1&thinsp;000").text)
    assertEquals("1\u202F000", parseAttributionHtml("1\u202F000").text)
    assertEquals("東京\u3000都", parseAttributionHtml("東京\u3000都").text)
  }

  @Test
  fun collapsesHtmlAsciiWhitespaceAndTrimsEnds() {
    assertEquals(
      "a b c d e",
      parseAttributionHtml("  a \t b\n\nc\r\n d\u000C e  ").text,
    )
    assertEquals("", parseAttributionHtml("   \t\n  ").text)
  }

  @Test
  fun parsesLinksAndExcludesSurroundingWhitespaceFromLinkRange() {
    val styles = TextLinkStyles(style = SpanStyle(textDecoration = TextDecoration.Underline))
    val result =
      parseAttributionHtml(
        html =
          """&copy; <a href="https://www.openstreetmap.org/copyright"> OpenStreetMap </a> contributors <a href="https://empty.example">   </a>""",
        linkStyles = styles,
      )

    assertEquals("© OpenStreetMap contributors", result.text)
    val links = result.urlLinks()
    assertEquals(1, links.size)
    assertEquals("https://www.openstreetmap.org/copyright", links[0].url)
    assertEquals("OpenStreetMap", result.text.substring(links[0].start, links[0].end))
    assertEquals(styles, links[0].styles)
  }

  @Test
  fun decodesEntityReferencesInTextAndHrefAttributes() {
    val result =
      parseAttributionHtml(
        """<a href="https://example.com/?a=1&amp;b=2&c=3">Q&amp;A &mdash; &eacute; &lt;b&gt; &#x1F30D; &unknown;</a>""",
      )

    assertEquals("Q&A — é <b> 🌍 &unknown;", result.text)
    assertEquals(listOf("https://example.com/?a=1&b=2&c=3"), result.urlLinks().map { it.url })
  }

  @Test
  fun allowlistsSafeUrlSchemesAndDropsUnsafeLinks() {
    val html =
      """
      <a href="https://example.com">https</a>
      <a href="HTTP://example.com/path">http</a>
      <a href="mailto:maps@example.com">mail</a>
      <a href="javascript:alert(1)">js</a>
      <a href="&#106;avascript:alert(1)">encoded-js</a>
      <a href="data:text/html,hi">data</a>
      <a href="/relative">rel</a>
      <a href="">empty</a>
      <a>missing</a>
      """
        .trimIndent()

    val result = parseAttributionHtml(html)
    assertEquals("https http mail js encoded-js data rel empty missing", result.text)
    assertEquals(
      listOf("https://example.com", "HTTP://example.com/path", "mailto:maps@example.com"),
      result.urlLinks().map { it.url },
    )
  }

  @Test
  fun parsesInlineFormattingTags() {
    val result =
      parseAttributionHtml(
        "<b>bold</b> <em>italic</em> <u>under</u> <s>strike</s> <code>mono</code> <small>sm</small> <sup>2</sup><sub>1</sub>",
      )

    assertEquals("bold italic under strike mono sm 21", result.text)
    assertSpan(result, "bold", SpanStyle(fontWeight = FontWeight.Bold))
    assertSpan(result, "italic", SpanStyle(fontStyle = FontStyle.Italic))
    assertSpan(result, "under", SpanStyle(textDecoration = TextDecoration.Underline))
    assertSpan(result, "strike", SpanStyle(textDecoration = TextDecoration.LineThrough))
    assertSpan(result, "mono", SpanStyle(fontFamily = FontFamily.Monospace))
    assertSpan(result, "sm", SpanStyle(fontSize = 0.8.em))
    assertSpan(result, "2", SpanStyle(baselineShift = BaselineShift.Superscript, fontSize = 0.8.em))
    assertSpan(result, "1", SpanStyle(baselineShift = BaselineShift.Subscript, fontSize = 0.8.em))

    val nested = parseAttributionHtml("<sup>x<sub>y</sub></sup>")
    assertEquals("xy", nested.text)
    assertEquals(
      listOf(BaselineShift.Superscript, BaselineShift.Subscript),
      nested.spanStyles.map { it.item.baselineShift },
    )
  }

  @Test
  fun handlesLineBreaksAndBlockBoundaries() {
    assertEquals("Line 1\nLine 2", parseAttributionHtml("<br>Line 1<br>Line 2<br/>").text)
    assertEquals(
      "© OSM © MapTiler",
      parseAttributionHtml("<p>© OSM</p><p>© MapTiler</p>").text,
    )
  }

  @Test
  fun handlesMalformedHtmlCommentsAndSkippedElements() {
    val result =
      parseAttributionHtml(
        "<!-- comment --><script>if (a < b) { alert('x'); }</script><style>.a{color:red}</style>" +
          "zoom < 5 & <b>unclosed <i>tags</b> still work</a> <info@example.com> <a href=https://example.com/a>unquoted</a>",
      )

    assertEquals(
      "zoom < 5 & unclosed tags still work <info@example.com> unquoted",
      result.text,
    )
    assertEquals(listOf("https://example.com/a"), result.urlLinks().map { it.url })

    val repeatedUnclosed = parseAttributionHtml("<a ".repeat(20_000))
    assertEquals("<a ".repeat(20_000).trimEnd(), repeatedUnclosed.text)

    val unclosedQuote =
      parseAttributionHtml("""<a title="broken <a href='https://example.com'>Credit</a>""")
    assertEquals("""<a title="broken Credit""", unclosedQuote.text)
    assertEquals(listOf("https://example.com"), unclosedQuote.urlLinks().map { it.url })
  }

  private data class ParsedLink(
    val url: String,
    val start: Int,
    val end: Int,
    val styles: TextLinkStyles?,
  )

  private fun AnnotatedString.urlLinks(): List<ParsedLink> =
    getLinkAnnotations(0, length).mapNotNull { range ->
      val item = range.item as? LinkAnnotation.Url ?: return@mapNotNull null
      ParsedLink(item.url, range.start, range.end, item.styles)
    }

  private fun assertSpan(result: AnnotatedString, substring: String, expected: SpanStyle) {
    val start = result.text.indexOf(substring)
    val end = start + substring.length
    assertTrue(
      result.spanStyles.any { it.start == start && it.end == end && it.item == expected },
      "Expected $expected on [$start, $end) (\"$substring\"), got ${result.spanStyles}",
    )
  }
}
