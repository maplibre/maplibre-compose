package org.maplibre.compose.internal

internal actual fun rethrowIfFatal(error: Throwable) {
  if (error is VirtualMachineError) throw error
}
