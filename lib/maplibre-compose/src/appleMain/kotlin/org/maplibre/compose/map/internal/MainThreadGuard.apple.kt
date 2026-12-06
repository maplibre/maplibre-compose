package org.maplibre.compose.map.internal

import platform.Foundation.NSThread

internal actual fun currentThreadIdentity(): Any = NSThread.currentThread
