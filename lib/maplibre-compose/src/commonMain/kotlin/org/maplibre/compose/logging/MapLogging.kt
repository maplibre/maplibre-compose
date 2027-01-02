package org.maplibre.compose.logging

import kotlin.concurrent.Volatile
import org.maplibre.compose.DelicateMaplibreComposeApi

/** Process-wide logging configuration for every map runtime. */
public object MapLogging {
  /**
   * Writes each record to the platform log: logcat, NSLog, standard error, or the browser console.
   */
  public val platformLogger: MapLogger = platformMapLogger()

  /**
   * The sink for every record. Null drops every record. Defaults to [platformLogger].
   *
   * The logger can run on any thread. See [MapLogger] for what an implementation may do.
   */
  @Volatile @set:DelicateMaplibreComposeApi public var logger: MapLogger? = platformLogger
}

internal expect fun platformMapLogger(): MapLogger

internal const val MapLogTag: String = "maplibre-compose"

/** The platform log line: the tag and the message. */
internal fun MapLogRecord.toPlatformLine(): String = "$MapLogTag: $message"
