package org.maplibre.compose.util

import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers

internal actual val enginePixelsContext: CoroutineContext = Dispatchers.Default
