package org.maplibre.compose.network.internal

import java.net.URI
import java.nio.file.NoSuchFileException

internal actual suspend fun readPlatformResourceBytes(url: String): ByteArray =
  // A jar whose backing file is missing arrives as `NoSuchFileException` rather than
  // `FileNotFoundException`.
  readResourceOrClassify(isNotFound = { it is NoSuchFileException }) { URI(url).readUrlBytes() }
