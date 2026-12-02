package org.maplibre.compose.interaction.internal

import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.isSpecified
import kotlin.math.log2
import kotlinx.coroutines.CoroutineScope
import org.maplibre.compose.camera.internal.GestureInputTarget
import org.maplibre.compose.interaction.MapInteractions
import org.maplibre.compose.util.toScreenPoint
import org.maplibre.nativeffi.GestureDelta
import org.maplibre.nativeffi.GestureDeltaEnd
import org.maplibre.nativeffi.GestureFling
import org.maplibre.nativeffi.GestureInput
import org.maplibre.nativeffi.ScreenPoint

/**
 * Passes gestures that a host recognized to the map's gesture recognizer, as continuous deltas, so
 * they apply at once and report as gestures.
 */
internal actual class RecognizedMapInput
actual constructor(
  target: GestureInputTarget,
  captureClickPath: (TapFamily) -> ClickPath?,
  hasClickHandlers: (TapFamily) -> Boolean,
  currentInteractions: () -> MapInteractions,
  scope: CoroutineScope,
) {
  private val target = target as NativeGestureTarget
  // A host's gestures report no taps, box zooms, or notches; ticks only end idle deltas.
  private val ticker = GestureTicker(this.target, scope) {}
  private var clickGeneration = 0L
  private val taps =
    TapDispatcher(
      scope,
      { family ->
        val generation = clickGeneration
        captureClickPath(family)?.let { path ->
          ClickPath({ generation == clickGeneration && path.isValid() }, path.deliver)
        }
      },
      hasClickHandlers,
      // A host that recognizes its own gestures has no Compose bindings; taps take the standard
      // ones.
      { InputConfiguration(currentInteractions(), ResolvedInteractionBindings.standard()) },
    )

  actual fun pan(delta: DpOffset) {
    delta.requireFinite()
    if (delta == DpOffset.Zero) return
    send(
      GestureDelta(
        hasAnchor = true,
        anchor = this.target.viewportCenter(),
        pan = ScreenPoint(delta.x.value.toDouble(), delta.y.value.toDouble()),
      ),
    )
  }

  actual fun scale(factor: Double, anchor: DpOffset?) {
    require(factor.isFinite() && factor > 0.0) { "Scale must be finite and positive" }
    anchor?.requireFinite()
    if (factor == 1.0) return
    send(
      GestureDelta(
        hasAnchor = true,
        anchor = anchor?.toScreenPoint() ?: this.target.viewportCenter(),
        zoom = log2(factor),
      ),
    )
  }

  /** Ends the host's deltas at [velocity], or glides on its own if none are under way. */
  actual fun fling(velocity: DpOffset) {
    velocity.requireFinite()
    if (velocity == DpOffset.Zero) return
    val fling =
      GestureFling(
        hasAnchor = true,
        anchor = target.viewportCenter(),
        pan = ScreenPoint(velocity.x.value.toDouble(), velocity.y.value.toDouble()),
      )
    send(GestureInput.DeltaEnd(GestureDeltaEnd(hasFling = true, fling = fling)))
  }

  actual fun click(offset: DpOffset) {
    offset.requireFinite()
    target.observeInput()
    taps.dispatch(
      TapFamily.Tap,
      GesturePointerSample(
        0L,
        offset,
        target.positionFromScreenLocation(offset),
        setOf(PointerType.Touch),
        emptySet(),
        emptySet(),
      ),
    ) {}
  }

  actual fun cancel() {
    clickGeneration++
    ticker.cancel()
  }

  private fun send(delta: GestureDelta) = send(GestureInput.Delta(delta))

  private fun send(input: GestureInput) {
    val target = this.target
    if (!target.isGestureReady) return
    val token = target.acquireGesture()
    if (!token.acceptsCommands) return
    try {
      target.observeInput()
      target.handleGesture(input, target.gestureTime())?.let(ticker::schedule)
    } finally {
      token.complete()
    }
  }
}

private fun DpOffset.requireFinite() {
  require(isSpecified && x.value.isFinite() && y.value.isFinite()) {
    "Input coordinates must be finite"
  }
}
