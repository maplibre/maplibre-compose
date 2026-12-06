package org.maplibre.compose.internal

/**
 * [url] shortened to its scheme and host, such as `https://tiles.example.com/…`.
 *
 * A URL's user info, path, and query can hold access tokens, and a tile URL's path holds the tile's
 * position, which reveals the area the user is viewing. Log messages, error text, and `toString`
 * results print this form instead of the URL.
 */
internal fun redactUrl(url: String): String {
  val separator = url.indexOf("://")
  if (separator < 0) {
    // An opaque URI such as `asset:style.json`, or text that isn't a URL.
    val colon = url.indexOf(':')
    return if (colon > 0 && url.substring(0, colon).isUrlScheme()) {
      "${url.substring(0, colon)}:…"
    } else {
      "…"
    }
  }
  val scheme = url.substring(0, separator)
  if (!scheme.isUrlScheme()) return "…"
  val authorityStart = separator + 3
  val authorityEnd =
    url.indexOfAny(charArrayOf('/', '?', '#'), authorityStart).takeIf { it >= 0 } ?: url.length
  val host = url.substring(authorityStart, authorityEnd).substringAfterLast('@')
  return if (authorityEnd < url.length) "$scheme://$host/…" else "$scheme://$host"
}

/**
 * This text with each URL in it shortened by [redactUrl]. Applied to text that MapLibre Native
 * writes, which can quote a URL.
 */
internal fun String.withRedactedUrls(): String =
  UrlInText.replace(this) { match ->
    // Punctuation that ends a sentence, or closes a quote or bracket, after the URL stays in the
    // text.
    val url = match.value.trimEnd('.', ',', ';', ':', '!', '?', ')', ']', '\'')
    redactUrl(url) + match.value.substring(url.length)
  }

/**
 * A scheme, `://`, and the characters up to whitespace, a double quote, a backtick, or an angle
 * bracket. A URL may hold an apostrophe, so a single quote doesn't end it.
 */
private val UrlInText = Regex("""[A-Za-z][A-Za-z0-9+.\-]*://[^\s"`<>]*""")

/** A letter followed by letters, digits, `+`, `-`, or `.`, as RFC 3986 defines a scheme. */
private fun String.isUrlScheme(): Boolean =
  isNotEmpty() &&
    this[0].let { it in 'a'..'z' || it in 'A'..'Z' } &&
    all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "+-." }
