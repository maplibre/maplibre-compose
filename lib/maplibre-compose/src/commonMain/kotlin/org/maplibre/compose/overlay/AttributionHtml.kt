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
import org.maplibre.compose.overlay.internal.decodeNamedHtmlEntity

/**
 * Parses a MapLibre source attribution HTML string into an [AnnotatedString].
 *
 * Supports hyperlinks (`<a>` with `http`, `https`, or `mailto` URLs), common inline formatting tags
 * (`b`, `strong`, `i`, `em`, `cite`, `dfn`, `var`, `u`, `ins`, `s`, `del`, `strike`, `code`, `tt`,
 * `kbd`, `samp`, `small`, `sup`, `sub`), `<br>` line breaks, and HTML character references (numeric
 * and HTML 4 named entities). Content inside `script`, `style`, `head`, and `template` tags is
 * skipped; other tags are stripped while keeping their text.
 *
 * Runs of HTML ASCII whitespace (` `, `\t`, `\n`, `\r`, `\u000C`) collapse into a single space,
 * with leading and trailing ASCII whitespace trimmed. Non-breaking spaces (`&nbsp;`, `&#160;`,
 * `\u00A0`) and other Unicode space characters are preserved.
 *
 * @param html Attribution HTML from [org.maplibre.compose.source.Source.attributionHtml] or
 *   [org.maplibre.compose.style.MapStyleState.attributions].
 * @param linkStyles Optional styling applied to parsed hyperlinks.
 */
public fun parseAttributionHtml(
  html: String,
  linkStyles: TextLinkStyles? = AttributionDefaults.LinkStyles,
): AnnotatedString {
  if (html.isEmpty()) return AnnotatedString("")
  return AttributionHtmlParser(html, linkStyles).parse()
}

private class AttributionHtmlParser(
  private val html: String,
  private val linkStyles: TextLinkStyles?,
) {
  private val builder = AnnotatedString.Builder()
  private val openTags = mutableListOf<OpenTag>()
  private val recordedStyles = mutableListOf<RecordedStyle>()
  private var skipDepth = 0
  private var hasContent = false
  private var pendingSpace = false
  private var pendingNewLine = false

  fun parse(): AnnotatedString {
    val len = html.length
    var pos = 0

    while (pos < len) {
      val lt = html.indexOf('<', pos)
      if (lt == -1) {
        if (skipDepth == 0) writeText(decodeHtmlEntities(html.substring(pos)))
        break
      }
      if (lt > pos && skipDepth == 0) {
        writeText(decodeHtmlEntities(html.substring(pos, lt)))
      }
      pos = parseTagOrLiteral(lt)
    }

    closeTagsDownTo(0)
    for (recorded in recordedStyles) {
      if (recorded.start in 0..<recorded.end) {
        builder.addStyle(recorded.style, recorded.start, recorded.end)
      }
    }
    return builder.toAnnotatedString()
  }

  private fun parseTagOrLiteral(start: Int): Int {
    val len = html.length
    if (start + 1 >= len) {
      if (skipDepth == 0) writeLiteralChar('<')
      return len
    }

    val next = html[start + 1]
    return when {
      next == '!' -> skipCommentOrDeclaration(start)
      next == '?' -> skipUntilGt(start + 2)
      next == '/' -> parseCloseTag(start)
      next.isAsciiLetter() -> parseOpenTag(start)
      else -> {
        if (skipDepth == 0) writeLiteralChar('<')
        start + 1
      }
    }
  }

  private fun skipCommentOrDeclaration(start: Int): Int {
    if (html.startsWith("<!--", start)) {
      val end = html.indexOf("-->", start + 4)
      return if (end == -1) html.length else end + 3
    }
    return skipUntilGt(start + 2)
  }

  private fun skipUntilGt(from: Int): Int {
    val end = html.indexOf('>', from)
    return if (end == -1) html.length else end + 1
  }

  private fun parseCloseTag(start: Int): Int {
    val len = html.length
    val nameStart = start + 2
    if (nameStart >= len || !html[nameStart].isAsciiLetter()) {
      return writeLiteralSlice(start, minOf(nameStart, len))
    }

    var pos = nameStart
    while (pos < len && html[pos].isTagNameChar()) pos++
    val nameEnd = pos

    while (pos < len && html[pos].isHtmlWhitespace()) pos++
    if (pos >= len || html[pos] != '>') {
      return writeLiteralSlice(start, pos)
    }

    onCloseTag(html.substring(nameStart, nameEnd).lowercase())
    return pos + 1
  }

  private fun parseOpenTag(start: Int): Int {
    val len = html.length
    val nameStart = start + 1
    var pos = nameStart
    while (pos < len && html[pos].isTagNameChar()) pos++
    val nameEnd = pos

    // Reject constructs like `<info@example.com>` that are not followed by tag syntax.
    if (pos >= len || (!html[pos].isHtmlWhitespace() && html[pos] != '>' && html[pos] != '/')) {
      return writeLiteralSlice(start, pos)
    }

    val tagName = html.substring(nameStart, nameEnd).lowercase()
    var href: String? = null
    var selfClosing = false

    while (pos < len) {
      while (pos < len && html[pos].isHtmlWhitespace()) pos++
      if (pos >= len) {
        return writeLiteralSlice(start, len)
      }

      val c = html[pos]
      if (c == '>') {
        pos++
        break
      }
      if (c == '<') {
        return writeLiteralSlice(start, pos)
      }
      if (c == '/') {
        if (pos + 1 < len && html[pos + 1] == '>') {
          selfClosing = true
          pos += 2
          break
        }
        pos++
        continue
      }

      val attrNameStart = pos
      while (
        pos < len &&
          !html[pos].isHtmlWhitespace() &&
          html[pos] != '=' &&
          html[pos] != '>' &&
          html[pos] != '/' &&
          html[pos] != '<'
      ) {
        pos++
      }
      val attrNameEnd = pos
      if (attrNameEnd == attrNameStart) {
        pos++
        continue
      }
      while (pos < len && html[pos].isHtmlWhitespace()) pos++

      var attrValue: String? = null
      if (pos < len && html[pos] == '=') {
        pos++
        while (pos < len && html[pos].isHtmlWhitespace()) pos++
        if (pos >= len) {
          return writeLiteralSlice(start, len)
        }
        val quote = html[pos]
        if (quote == '"' || quote == '\'') {
          pos++
          val valStart = pos
          val valEnd = html.indexOf(quote, valStart)
          if (valEnd == -1) {
            val nextLt = html.indexOf('<', valStart)
            return writeLiteralSlice(start, if (nextLt == -1) len else nextLt)
          }
          if (tagName == "a" && href == null) {
            attrValue = html.substring(valStart, valEnd)
          }
          pos = valEnd + 1
        } else {
          val valStart = pos
          while (
            pos < len && !html[pos].isHtmlWhitespace() && html[pos] != '>' && html[pos] != '<'
          ) {
            pos++
          }
          if (tagName == "a" && href == null) {
            attrValue = html.substring(valStart, pos)
          }
        }
      }

      if (
        tagName == "a" &&
          href == null &&
          attrValue != null &&
          html.substring(attrNameStart, attrNameEnd).equals("href", ignoreCase = true)
      ) {
        href = decodeHtmlEntities(attrValue)
      }
    }

    if (!selfClosing && (tagName == "script" || tagName == "style")) {
      return findRawCloseTag(pos, tagName)
    }

    onOpenTag(tagName, href, selfClosing)
    return pos
  }

  private fun writeLiteralSlice(start: Int, end: Int): Int {
    if (skipDepth == 0 && end > start) {
      writeText(decodeHtmlEntities(html.substring(start, end)))
    }
    return end
  }

  private fun findRawCloseTag(from: Int, tagName: String): Int {
    val len = html.length
    var pos = from
    while (pos < len) {
      val lt = html.indexOf('<', pos)
      if (lt == -1) return len
      val nameStart = lt + 2
      if (
        lt + 1 < len &&
          html[lt + 1] == '/' &&
          nameStart + tagName.length <= len &&
          html.regionMatches(nameStart, tagName, 0, tagName.length, ignoreCase = true)
      ) {
        var end = nameStart + tagName.length
        while (end < len && html[end].isHtmlWhitespace()) end++
        if (end < len && html[end] == '>') return end + 1
      }
      pos = lt + 1
    }
    return len
  }

  private fun onOpenTag(name: String, href: String?, selfClosing: Boolean) {
    if (name == "head" || name == "template") {
      if (!selfClosing) {
        skipDepth++
        openTags.add(OpenTag(name = name, skipContent = true))
      }
      return
    }

    if (skipDepth > 0) {
      if (!selfClosing && name !in VoidTags) {
        openTags.add(OpenTag(name = name))
      }
      return
    }

    if (name == "br") {
      markLineBreak()
      return
    }

    if (name in BlockTags) {
      markSpaceBoundary()
    }

    if (selfClosing || name in VoidTags) return

    if (name == "a") {
      // HTML forbids nested anchors; close an earlier open anchor first.
      val existingAnchor = openTags.indexOfLast { it.name == "a" }
      if (existingAnchor != -1) closeTagsDownTo(existingAnchor)
      val sanitizedUrl = href?.let(::sanitizeHref)
      openTags.add(OpenTag(name = name, linkUrl = sanitizedUrl))
      return
    }

    val recordedStyle = inlineSpanStyle(name)?.let { RecordedStyle(it).also(recordedStyles::add) }
    openTags.add(OpenTag(name = name, recordedStyle = recordedStyle))
  }

  private fun onCloseTag(name: String) {
    if (name == "br") {
      if (skipDepth == 0) markLineBreak()
      return
    }

    val matchIndex = openTags.indexOfLast { it.name == name }
    if (matchIndex != -1) {
      closeTagsDownTo(matchIndex)
    }

    if (skipDepth == 0 && name in BlockTags) {
      markSpaceBoundary()
    }
  }

  private fun closeTagsDownTo(targetIndex: Int) {
    val end = builder.length
    for (i in openTags.lastIndex downTo targetIndex) {
      val tag = openTags.removeAt(i)
      if (tag.skipContent) {
        skipDepth--
      } else if (tag.start in 0..<end) {
        tag.recordedStyle?.end = end
        tag.linkUrl?.let { builder.addLink(LinkAnnotation.Url(it, linkStyles), tag.start, end) }
      }
    }
  }

  private fun markSpaceBoundary() {
    if (hasContent && !pendingNewLine) {
      pendingSpace = true
    }
  }

  private fun markLineBreak() {
    if (hasContent) {
      pendingNewLine = true
      pendingSpace = false
    }
  }

  private fun writeLiteralChar(c: Char) {
    flushPendingSeparator()
    markOpenTagStarts()
    builder.append(c)
    hasContent = true
  }

  private fun writeText(text: String) {
    val len = text.length
    var pos = 0
    while (pos < len) {
      var wsEnd = pos
      while (wsEnd < len && text[wsEnd].isHtmlWhitespace()) wsEnd++
      if (wsEnd > pos) {
        markSpaceBoundary()
        pos = wsEnd
        if (pos >= len) break
      }

      val wordStart = pos
      while (pos < len && !text[pos].isHtmlWhitespace()) pos++
      flushPendingSeparator()
      markOpenTagStarts()
      builder.append(text, wordStart, pos)
      hasContent = true
    }
  }

  private fun flushPendingSeparator() {
    if (pendingNewLine) {
      builder.append('\n')
      pendingNewLine = false
      pendingSpace = false
    } else if (pendingSpace) {
      builder.append(' ')
      pendingSpace = false
    }
  }

  private fun markOpenTagStarts() {
    val currentLength = builder.length
    for (i in openTags.lastIndex downTo 0) {
      val tag = openTags[i]
      if (tag.start != -1) break
      tag.start = currentLength
      tag.recordedStyle?.start = currentLength
    }
  }

  private class RecordedStyle(val style: SpanStyle, var start: Int = -1, var end: Int = -1)

  private class OpenTag(
    val name: String,
    val recordedStyle: RecordedStyle? = null,
    val linkUrl: String? = null,
    val skipContent: Boolean = false,
    var start: Int = -1,
  )
}

private val VoidTags =
  setOf(
    "area",
    "base",
    "br",
    "col",
    "embed",
    "hr",
    "img",
    "input",
    "link",
    "meta",
    "param",
    "source",
    "track",
    "wbr",
  )

private val BlockTags =
  setOf(
    "address",
    "article",
    "aside",
    "blockquote",
    "dd",
    "div",
    "dl",
    "dt",
    "figcaption",
    "figure",
    "footer",
    "h1",
    "h2",
    "h3",
    "h4",
    "h5",
    "h6",
    "header",
    "hr",
    "li",
    "main",
    "nav",
    "ol",
    "p",
    "section",
    "td",
    "th",
    "tr",
    "ul",
  )

private fun inlineSpanStyle(tagName: String): SpanStyle? =
  when (tagName) {
    "b",
    "strong" -> SpanStyle(fontWeight = FontWeight.Bold)
    "i",
    "em",
    "cite",
    "dfn",
    "var" -> SpanStyle(fontStyle = FontStyle.Italic)
    "u",
    "ins" -> SpanStyle(textDecoration = TextDecoration.Underline)
    "s",
    "del",
    "strike" -> SpanStyle(textDecoration = TextDecoration.LineThrough)
    "code",
    "tt",
    "kbd",
    "samp" -> SpanStyle(fontFamily = FontFamily.Monospace)
    "small" -> SpanStyle(fontSize = 0.8.em)
    "sup" -> SpanStyle(baselineShift = BaselineShift.Superscript, fontSize = 0.8.em)
    "sub" -> SpanStyle(baselineShift = BaselineShift.Subscript, fontSize = 0.8.em)
    else -> null
  }

private fun sanitizeHref(raw: String): String? {
  val trimmed = raw.trim { it.isHtmlWhitespace() }
  if (trimmed.isEmpty()) return null
  if (trimmed.any { it < ' ' || it == '\u007F' }) return null
  val colon = trimmed.indexOf(':')
  if (colon <= 0) return null
  return when (trimmed.substring(0, colon).lowercase()) {
    "http",
    "https" ->
      if (trimmed.startsWith("://", startIndex = colon) && trimmed.length > colon + 3) trimmed
      else null
    "mailto" -> if (trimmed.length > colon + 1) trimmed else null
    else -> null
  }
}

private fun decodeHtmlEntities(input: String): String {
  val firstAmp = input.indexOf('&')
  if (firstAmp == -1) return input

  val out = StringBuilder(input.length)
  out.append(input, 0, firstAmp)
  var i = firstAmp
  while (i < input.length) {
    if (input[i] == '&') {
      val next = appendDecodedEntity(input, i, out)
      if (next > i) {
        i = next
        continue
      }
    }
    out.append(input[i])
    i++
  }
  return out.toString()
}

private fun appendDecodedEntity(input: String, start: Int, out: StringBuilder): Int {
  val len = input.length
  if (start + 3 >= len) return start

  if (input[start + 1] == '#') {
    val isHex = input[start + 2] == 'x' || input[start + 2] == 'X'
    val digitsStart = if (isHex) start + 3 else start + 2
    var codePoint = 0
    var pos = digitsStart
    while (pos < len) {
      val c = input[pos]
      val digit =
        if (isHex) {
          when (c) {
            in '0'..'9' -> c - '0'
            in 'a'..'f' -> c - 'a' + 10
            in 'A'..'F' -> c - 'A' + 10
            else -> -1
          }
        } else {
          if (c in '0'..'9') c - '0' else -1
        }
      if (digit == -1) break
      if (codePoint <= 0x10FFFF) {
        codePoint = codePoint * (if (isHex) 16 else 10) + digit
      }
      pos++
    }
    if (pos > digitsStart && pos < len && input[pos] == ';') {
      appendCodePoint(out, codePoint)
      return pos + 1
    }
    return start
  }

  var pos = start + 1
  val maxEnd = minOf(len, start + 17)
  while (pos < maxEnd && input[pos].isAsciiAlphanumeric()) pos++
  if (pos > start + 1 && pos < len && input[pos] == ';') {
    val decoded = decodeNamedHtmlEntity(input.substring(start + 1, pos))
    if (decoded != null) {
      out.append(decoded)
      return pos + 1
    }
  }
  return start
}

private fun appendCodePoint(out: StringBuilder, codePoint: Int) {
  when {
    codePoint <= 0 || codePoint > 0x10FFFF || codePoint in 0xD800..0xDFFF -> out.append('\uFFFD')
    codePoint <= 0xFFFF -> out.append(codePoint.toChar())
    else -> {
      val offset = codePoint - 0x10000
      out.append((0xD800 + (offset ushr 10)).toChar())
      out.append((0xDC00 + (offset and 0x3FF)).toChar())
    }
  }
}

private fun Char.isHtmlWhitespace(): Boolean =
  this == ' ' || this == '\t' || this == '\n' || this == '\r' || this == '\u000C'

private fun Char.isAsciiLetter(): Boolean = this in 'a'..'z' || this in 'A'..'Z'

private fun Char.isAsciiAlphanumeric(): Boolean = isAsciiLetter() || this in '0'..'9'

private fun Char.isTagNameChar(): Boolean = isAsciiAlphanumeric() || this == '-'
