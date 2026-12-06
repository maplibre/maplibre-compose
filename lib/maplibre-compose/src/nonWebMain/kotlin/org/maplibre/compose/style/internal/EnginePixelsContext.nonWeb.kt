package org.maplibre.compose.style.internal

import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers

internal actual val enginePixelsContext: CoroutineContext = Dispatchers.Default
