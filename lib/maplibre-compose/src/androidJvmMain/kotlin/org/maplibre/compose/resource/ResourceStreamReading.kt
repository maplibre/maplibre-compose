package org.maplibre.compose.resource

import java.io.FileNotFoundException
import java.net.URI
import java.net.URISyntaxException
import org.maplibre.compose.internal.rethrowIfFatal

/**
 * Runs [read] and turns a non-fatal failure into an [MlnFfiResourceReadException]. A
 * [FileNotFoundException], or an error that [isNotFound] accepts, is
 * [MlnFfiResourceReadFailure.NotFound].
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
        error is FileNotFoundException || isNotFound(error) -> MlnFfiResourceReadFailure.NotFound
        error is URISyntaxException -> MlnFfiResourceReadFailure.InvalidUrl
        else -> MlnFfiResourceReadFailure.Unreadable
      }
    throw MlnFfiResourceReadException(failure, error)
  }

/** Reads every byte of this URI through the URL handler of its scheme. */
internal fun URI.readUrlBytes(): ByteArray = toURL().openStream().use { it.readBytes() }
