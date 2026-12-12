package org.maplibre.compose.source

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState

/**
 * Returns the `mbtiles:` URL of the MBTiles file at [uri], for the `tiles` list of a
 * [VectorTileSource] or a [RasterTileSource].
 *
 * The file must be on the file system. A `file:` URI that names a file on the file system converts
 * directly. A URI that names a packaged resource, such as an Android asset or a jar entry in a
 * packaged desktop application, is copied into the application's cache directory. Every call reads
 * the resource, and a later call reuses the copy while the content is unchanged.
 *
 * `Res.getUri` from Compose Resources returns one of these URIs.
 *
 * This function is not available in the browser, which has no file system to read an MBTiles file
 * from.
 *
 * @throws IllegalArgumentException when [uri] is not a URI that this platform reads.
 */
public suspend fun mbtilesUrl(uri: String): String = mbtilesUrlForPath(localMbtilesPath(uri))

/**
 * Returns the `mbtiles:` URL of the MBTiles file at [uri] once [mbtilesUrl] has produced it, and
 * null before that.
 *
 * The state is null while the first call copies a packaged resource out of the application package,
 * and returns to null when [uri] changes. Declare the source once the value is available.
 */
@Composable
public fun rememberMbtilesUrl(uri: String): State<String?> =
  produceState<String?>(initialValue = null, uri) {
    value = null
    value = mbtilesUrl(uri)
  }

/**
 * The absolute file system path of the MBTiles file at [uri], copied out of the package if needed.
 */
internal expect suspend fun localMbtilesPath(uri: String): String

/**
 * Percent-encodes [path] after the `mbtiles://` prefix. MapLibre Native percent-decodes the rest of
 * the URL to a path, so `/` stays as is and every other reserved character is encoded.
 */
internal fun mbtilesUrlForPath(path: String): String =
  "mbtiles://" + path.split('/').joinToString("/") { buildString { appendPercentEncoded(it) } }

private const val HexDigits = "0123456789ABCDEF"
private const val UnreservedPunctuation = "-._~"

/**
 * Appends [text], percent-encoding every UTF-8 byte except letters, digits, `-`, `.`, `_`, and `~`.
 */
private fun StringBuilder.appendPercentEncoded(text: String) {
  for (byte in text.encodeToByteArray()) {
    val value = byte.toInt() and 0xFF
    val char = value.toChar()
    if (char in 'A'..'Z' || char in 'a'..'z' || char in '0'..'9' || char in UnreservedPunctuation) {
      append(char)
    } else {
      append('%')
      append(HexDigits[value ushr 4])
      append(HexDigits[value and 0x0F])
    }
  }
}
