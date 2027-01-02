package org.maplibre.compose.logging

/**
 * One diagnostic message from the library or the MapLibre engine.
 *
 * @property level The severity of the message.
 * @property source The component that reported the message.
 * @property message The text of the message. Each URL in it is shortened to its scheme and host,
 *   such as `https://tiles.example.com/…`, because the rest of a URL can hold an access token or a
 *   tile's position.
 * @property throwable The exception that the message concerns, when there is one.
 */
public class MapLogRecord
internal constructor(
  public val level: MapLogLevel,
  public val source: MapLogSource,
  public val message: String,
  public val throwable: Throwable? = null,
) {
  override fun toString(): String =
    "MapLogRecord(level=$level, source=$source, message=$message, throwable=$throwable)"
}
