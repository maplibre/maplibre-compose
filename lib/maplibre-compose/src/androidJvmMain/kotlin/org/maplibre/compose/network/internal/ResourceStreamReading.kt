package org.maplibre.compose.network.internal

import java.io.FileNotFoundException
import java.net.URI
import java.net.URISyntaxException
import org.maplibre.compose.internal.rethrowIfFatal

/**
 * Runs [read] and turns a non-fatal failure into an [ResourceReadException]. A
 * [FileNotFoundException], or an error that [isNotFound] accepts, is
 * [ResourceReadFailure.NotFound].
 */
internal inline fun readResourceOrClassify(
  isNotFound: (Throwable) -> Boolean = { false },
  read: () -> ByteArray,
): ByteArray =
  try {
    read()
  } catch (error: Throwable) {
    rethrowIfFatal(error)
    val failure =
      when {
        error is FileNotFoundException || isNotFound(error) -> ResourceReadFailure.NotFound
        error is URISyntaxException -> ResourceReadFailure.InvalidUrl
        else -> ResourceReadFailure.Unreadable
      }
    throw ResourceReadException(failure, error)
  }

/** Reads every byte of this URI through the URL handler of its scheme. */
internal fun URI.readUrlBytes(): ByteArray = toURL().openStream().use { it.readBytes() }
