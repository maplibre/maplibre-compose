package org.maplibre.compose.map.internal

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

/**
 * Calls [onChange] with whether the composition's lifecycle is at least started, once now and again
 * after each of its lifecycle events, until this leaves the composition or [key] or the lifecycle
 * changes. Calls may repeat the same value.
 */
@Composable
internal fun ObserveLifecycleStarted(key: Any, onChange: (started: Boolean) -> Unit) {
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  val currentOnChange by rememberUpdatedState(onChange)
  DisposableEffect(key, lifecycle) {
    fun report() = currentOnChange(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
    val observer = LifecycleEventObserver { _, _ -> report() }
    lifecycle.addObserver(observer)
    report()
    onDispose { lifecycle.removeObserver(observer) }
  }
}
