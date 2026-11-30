package org.maplibre.compose.interaction.internal

import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.isSpecified
import kotlin.math.hypot
import kotlin.math.log2
import kotlinx.coroutines.CoroutineScope
import org.maplibre.compose.camera.internal.GestureInputTarget
import org.maplibre.compose.interaction.MapInteractions
import org.maplibre.compose.util.toScreenPoint
import org.maplibre.nativeffi.GestureDelta
import org.maplibre.nativeffi.GestureInput
import org.maplibre.nativeffi.GesturePointer
import org.maplibre.nativeffi.GesturePointerDown
import org.maplibre.nativeffi.PointerKind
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
        position = this.target.viewportCenter(),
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
        position = anchor?.toScreenPoint() ?: this.target.viewportCenter(),
        zoom = log2(factor),
      ),
    )
  }

  /**
   * The recognizer glides only on a pointer's release, at the speed of its last moves, so this
   * releases a pointer that moved [FlingDistance] at [velocity], after a pan that undoes that move.
   */
  // TODO: send the release as one input once the FFI's gesture recognizer takes a velocity.
  actual fun fling(velocity: DpOffset) {
    velocity.requireFinite()
    val target = this.target
    val speed = hypot(velocity.x.value.toDouble(), velocity.y.value.toDouble())
    if (speed == 0.0 || !target.isGestureReady) return
    // A pointer that moves farther than this is a drag, not a tap.
    val durationMs = FlingDistance / speed * 1000.0
    // Slower releases than this don't glide with any momentum that compose offers.
    if (durationMs > MaxFlingMs) return
    val token = target.acquireGesture()
    if (!token.acceptsCommands) return
    try {
      target.observeInput()
      val dx = velocity.x.value * durationMs / 1000.0
      val dy = velocity.y.value * durationMs / 1000.0
      val start = target.gestureTime()
      val end = start + durationMs
      val center = target.viewportCenter()
      val moved = ScreenPoint(center.x + dx, center.y + dy)
      target.handleGesture(
        GestureInput.Delta(GestureDelta(position = center, pan = ScreenPoint(-dx, -dy))),
        start,
      )
      val down = GesturePointerDown(FlingPointer, PointerKind.MOUSE, center)
      target.handleGesture(GestureInput.PointerDown(down), start)
      target.handleGesture(GestureInput.PointerMove(GesturePointer(FlingPointer, moved)), end)
      target
        .handleGesture(GestureInput.PointerUp(GesturePointer(FlingPointer, moved)), end)
        ?.let(ticker::schedule)
    } finally {
      token.complete()
    }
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

  private fun send(delta: GestureDelta) {
    val target = this.target
    if (!target.isGestureReady) return
    val token = target.acquireGesture()
    if (!token.acceptsCommands) return
    try {
      target.observeInput()
      target.handleGesture(GestureInput.Delta(delta), target.gestureTime())?.let(ticker::schedule)
    } finally {
      token.complete()
    }
  }

  private companion object {
    /** In logical pixels, past the recognizer's 3 that a tap may move. */
    const val FlingDistance = 4.0

    /** The time the slowest fling takes to move [FlingDistance], at 40 logical pixels a second. */
    const val MaxFlingMs = 100.0

    /** A pointer id that compose's pointers never take. */
    const val FlingPointer = UInt.MAX_VALUE
  }
}

private fun DpOffset.requireFinite() {
  require(isSpecified && x.value.isFinite() && y.value.isFinite()) {
    "Input coordinates must be finite"
  }
}
