package org.maplibre.compose.interaction.internal

import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import kotlin.math.log2
import kotlinx.coroutines.CoroutineScope
import org.maplibre.compose.camera.internal.CameraInputToken
import org.maplibre.compose.interaction.CameraAction
import org.maplibre.compose.interaction.FocusAction
import org.maplibre.compose.interaction.InputAction
import org.maplibre.compose.interaction.KeyAction
import org.maplibre.compose.interaction.KeyModifier
import org.maplibre.compose.interaction.PointerButton
import org.maplibre.compose.util.toScreenPoint
import org.maplibre.nativeffi.GestureAxis
import org.maplibre.nativeffi.GestureDelta
import org.maplibre.nativeffi.GestureDeltaEnd
import org.maplibre.nativeffi.GestureDragAction
import org.maplibre.nativeffi.GestureEvent
import org.maplibre.nativeffi.GestureInput
import org.maplibre.nativeffi.GesturePointer
import org.maplibre.nativeffi.GesturePointerDown
import org.maplibre.nativeffi.GesturePointerFlag
import org.maplibre.nativeffi.GestureResult
import org.maplibre.nativeffi.PointerKind
import org.maplibre.nativeffi.ScreenPoint

/**
 * Translates one input node's events for [target]'s gesture recognizer, which recognizes them and
 * moves the camera. Main thread only.
 *
 * The recognizer takes points in logical pixels and times on one clock that only goes forward. Taps
 * that it reports go to click handlers first; a tap that none consumed zooms as its binding says,
 * with a discrete delta that the recognizer eases.
 */
internal class NativeGestureInput(
  private val target: NativeGestureTarget,
  private val scope: CoroutineScope,
  private val focusRequester: FocusRequester,
  private val focus: InputFocus,
  private val boxZoom: BoxZoomPreview,
  private val options: () -> InputConfiguration,
  captureClickPath: (TapFamily) -> ClickPath?,
  hasClickHandlers: (TapFamily) -> Boolean,
  private val onHaptic: (HapticFeedbackType) -> Unit,
) {
  private val taps = TapDispatcher(scope, captureClickPath, hasClickHandlers, options)
  private val ticker = GestureTicker(target, scope, ::answer)
  private var configured: Pair<CameraSettings, TapDragBinding>? = null

  /** The camera authority of the pointers and deltas in progress. */
  private var token: CameraInputToken? = null

  /** The pointers that the recognizer holds, by Compose pointer. */
  private val pressed = mutableMapOf<PointerId, Pressed>()

  /** The sample each recognizer pointer went down with, kept for the taps its lift reports. */
  private val downs = mutableMapOf<UInt, GesturePointerSample>()

  /**
   * A pointer that the recognizer holds. A pointer without [drags] only taps, so it never moves.
   */
  private class Pressed(
    val id: UInt,
    val kind: PointerKind,
    val downPosition: Offset,
    val drags: Boolean,
  ) {
    /** The moves that wait for the gesture to pass the touch slop. */
    val waiting = mutableListOf<Move>()
  }

  private var nextPointerId = 1u

  private val keys = NativeKeyInput()

  init {
    target.onGestureCancelled = ::cancelInput
  }

  private fun cancelInput() {
    cancelPointers()
    cancelPinch()
  }

  fun configure(value: InputConfiguration) {
    val next = value.camera.settings to value.bindings.tapDrag
    if (configured == next) return
    configured = next
    target.setGestureOptions(next.first.toGestureOptions(next.second))
  }

  fun cancel() {
    cancelInput()
    cancelKeys()
    ticker.cancel()
    if (target.onGestureCancelled == ::cancelInput) target.onGestureCancelled = null
  }

  private fun time(ageMillis: Long = 0L): Double = target.gestureTime(ageMillis.toDouble())

  /**
   * How far the recognizer's clock is ahead of the held pointers' event times. Set when a gesture's
   * first pointer goes down, so the gesture's samples keep the spacing of their event times, which
   * its release speed is measured from.
   */
  private var uptimeOffset: Double? = null

  private fun eventTime(uptimeMillis: Long): Double {
    val offset = uptimeOffset ?: (target.gestureNow() - uptimeMillis).also { uptimeOffset = it }
    return uptimeMillis + offset
  }

  // region recognizer

  private fun handle(input: GestureInput, timeMs: Double): GestureResult? {
    val result = target.handleGesture(input, timeMs) ?: return null
    follow(result)
    return result
  }

  /** Answers the result's events, and ticks the recognizer when the result asks. */
  private fun follow(result: GestureResult) {
    answer(result)
    ticker.schedule(result)
  }

  private fun answer(result: GestureResult) {
    if (result.boxZoomActive) {
      boxZoom.start(result.boxZoom.min.toDp(), result.boxZoom.max.toDp())
    } else {
      boxZoom.clear()
    }
    deliver(result.events)
  }

  private fun deliver(events: List<GestureEvent>) {
    for ((index, event) in events.withIndex()) {
      when (event) {
        is GestureEvent.Tap -> {
          // The second tap of a double tap is a double click, not a click.
          val next = events.getOrNull(index + 1)
          if (next is GestureEvent.DoubleTap && next.value.id == event.value.id) continue
          val sample = downs[event.value.id] ?: continue
          val family =
            if (PointerButton.Secondary in sample.buttons) TapFamily.SecondaryClick
            else TapFamily.Tap
          emitTap(family, sample.at(event.value.position))
        }
        is GestureEvent.DoubleTap ->
          downs[event.value.id]?.let { emitTap(TapFamily.DoubleTap, it.at(event.value.position)) }
        is GestureEvent.LongPress ->
          downs[event.value.id]?.let { emitTap(TapFamily.LongPress, it.at(event.value.position)) }
        is GestureEvent.TwoFingerTap ->
          downs.values.firstOrNull()?.let {
            emitTap(TapFamily.TwoFingerTap, it.at(event.value.position))
          }
        is GestureEvent.Notch ->
          if (event.value.axis == GestureAxis.BEARING) {
            options().camera.settings.rotate.haptics.getOrNull(event.value.kind.toInt())?.let {
              onHaptic(it.type)
            }
          }
        else -> Unit
      }
    }
  }

  private fun GesturePointerSample.at(point: ScreenPoint): GesturePointerSample {
    val offset = point.toDp()
    return copy(screenOffset = offset, position = target.positionFromScreenLocation(offset))
  }

  /**
   * Delivers a tap to the click handlers, and zooms as its binding says if none consumed it and no
   * newer input came first.
   */
  private fun emitTap(family: TapFamily, sample: GesturePointerSample) {
    val options = options()
    if (!family.matches(options, sample)) return
    accept()
    val binding = family.binding(options)
    val action = binding.select(sample, options.camera.settings)
    val generation = target.observeInput()
    taps.dispatch(family, sample) camera@{
      val direction =
        when (action) {
          CameraAction.ZoomIn -> 1.0
          CameraAction.ZoomOut -> -1.0
          else -> return@camera
        }
      if (target.inputGeneration != generation) return@camera
      delta(
        GestureDelta(
          hasAnchor = true,
          anchor = sample.screenOffset.toScreenPoint(),
          discrete = true,
          zoom = direction * binding.zoomStepLevels,
        ),
      )
    }
  }

  /** Sends a delta that isn't a pointer's, as one complete input. */
  private fun delta(delta: GestureDelta, timeMs: Double = time()): Boolean {
    if (!target.isGestureReady) return false
    target.observeInput()
    val held = token
    val owner = held?.takeIf { it.acceptsCommands } ?: target.acquireGesture()
    if (!owner.acceptsCommands) return false
    val handled = handle(GestureInput.Delta(delta), timeMs)?.handled == true
    if (held !== owner) owner.complete()
    return handled
  }

  // endregion

  // region pointers

  /** Translates the pointer events of this node until it leaves the composition. */
  suspend fun PointerInputScope.recognize(scrollConverter: ScrollConverter) {
    try {
      awaitPointerEventScope {
        while (true) {
          val event = awaitPointerEvent()
          when {
            event.type == PointerEventType.Scroll ->
              onScroll(event, this, scrollConverter(event, this, size))
            isPlatformTransform(event.type) -> onPlatformTransform(event, this)
            else -> onPointers(event, this, viewConfiguration.touchSlop)
          }
        }
      }
    } finally {
      cancelPointers()
      cancelPinch()
    }
  }

  /**
   * Whether the held pointers' moves reach the recognizer. A touch gesture's moves wait until one
   * of its pointers passes the touch slop, so a child or parent that claims the drag first, as a
   * Compose drag does past the same slop, takes it before the map moves.
   */
  private var moving = false

  private fun onPointers(
    event: PointerEvent,
    density: androidx.compose.ui.unit.Density,
    touchSlop: Float,
  ) {
    // A pointer that something else claimed before the gesture moved the map leaves without a tap.
    if (!moving && event.changes.any { it.id in pressed && it.isConsumed }) {
      cancelPointers()
      return
    }

    // The samples that the event batched for the held pointers that moved, in time order across
    // pointers, so the recognizer measures each release's speed from them.
    val moves =
      event.changes
        .filter {
          pressed[it.id]?.drags == true &&
            it.pressed &&
            !it.isConsumed &&
            (it.positionChanged() || it.historical.isNotEmpty())
        }
        .flatMap { change ->
          change.historical.map { Move(change, it.position, it.uptimeMillis) } +
            Move(change, change.position, change.uptimeMillis)
        }
    if (!moving) {
      for (move in moves) checkNotNull(pressed[move.change.id]).waiting += move
      val passed =
        pressed.values.any { held ->
          held.kind == PointerKind.MOUSE ||
            held.waiting.any { (it.position - held.downPosition).getDistance() > touchSlop }
        }
      if (passed) {
        moving = true
        accept()
        val waiting = pressed.values.flatMap { it.waiting }
        pressed.values.forEach { it.waiting.clear() }
        send(waiting, density)
      }
    } else {
      send(moves, density)
    }

    for (change in event.changes) {
      when {
        change.changedToDownIgnoreConsumed() && !change.isConsumed -> onDown(event, change, density)
        // Compose cancels a gesture, as when a parent takes the pointers, with releases that are
        // already consumed.
        change.changedToUpIgnoreConsumed() && change.id in pressed -> {
          val held = checkNotNull(pressed.remove(change.id))
          val pointer = GesturePointer(held.id, change.position.toPoint(density))
          val input =
            if (change.isConsumed) GestureInput.PointerCancel(pointer)
            else GestureInput.PointerUp(pointer)
          if (handle(input, eventTime(change.uptimeMillis))?.handled == true) change.consume()
          downs.remove(held.id)
          if (pressed.isEmpty()) endPointers()
        }
      }
    }
  }

  private class Move(val change: PointerInputChange, val position: Offset, val uptime: Long)

  private fun send(moves: List<Move>, density: androidx.compose.ui.unit.Density) {
    for (move in moves.sortedBy { it.uptime }) {
      val id = pressed[move.change.id]?.id ?: continue
      val input = GestureInput.PointerMove(GesturePointer(id, move.position.toPoint(density)))
      if (handle(input, eventTime(move.uptime))?.handled == true) move.change.consume()
    }
  }

  private fun onDown(
    event: PointerEvent,
    change: PointerInputChange,
    density: androidx.compose.ui.unit.Density,
  ) {
    if (!target.isGestureReady) return
    val options = options()
    val sample = event.gestureSample(target, density, change.position, setOf(change.type))
    val dragAction =
      when (options.bindings.drag.select(sample, options.camera.settings)) {
        CameraAction.Pan -> GestureDragAction.PAN
        CameraAction.RotatePitch -> GestureDragAction.ROTATE
        CameraAction.FitBounds -> GestureDragAction.BOX_ZOOM
        // A pointer with no drag still taps, if a tap binding wants it.
        else -> if (hasTapDemand(sample)) null else return
      }
    target.observeInput()
    // A press takes the camera from programmatic movement before the drag starts.
    val token = token ?: target.acquireGesture().also { token = it }
    if (!token.acceptsCommands) return
    if (pressed.isEmpty()) uptimeOffset = null
    val id = nextPointerId++
    val kind = change.type.toKind()
    pressed[change.id] = Pressed(id, kind, change.position, drags = dragAction != null)
    downs[id] = sample
    // Touches pinch, twist, and tilt together, and a held second tap zooms.
    val flags =
      if (kind == PointerKind.TOUCH) {
        GesturePointerFlag.ALLOW_PINCH or GesturePointerFlag.ALLOW_TAP_DRAG
      } else {
        GesturePointerFlag.NONE
      }
    val down =
      GesturePointerDown(
        id,
        kind,
        sample.screenOffset.toScreenPoint(),
        dragAction ?: GestureDragAction.NONE,
        flags,
      )
    handle(GestureInput.PointerDown(down), eventTime(change.uptimeMillis))
  }

  /** The map recognized a drag or a tap: it takes focus, and engages for keys. */
  private fun accept() {
    runCatching { focusRequester.requestFocus() }
    focus.engage(byKey = false)
  }

  private fun hasTapDemand(sample: GesturePointerSample): Boolean {
    val options = options()
    return TapFamily.entries.any { family ->
      family.matches(options, sample) &&
        (taps.hasHandlers(family) ||
          family.binding(options).select(sample, options.camera.settings).let {
            it != null && it != InputAction.None
          })
    }
  }

  /** Ends the held pointers without a tap or a glide, as when the camera is taken from them. */
  private fun cancelPointers() {
    if (pressed.isEmpty()) return
    val now = time()
    val held = pressed.values.toList()
    pressed.clear()
    for (pointer in held) {
      target.handleGesture(GestureInput.PointerCancel(GesturePointer(pointer.id)), now)
      downs.remove(pointer.id)
    }
    boxZoom.clear()
    endPointers()
  }

  private fun endPointers() {
    moving = false
    token?.complete()
    token = null
  }

  // endregion

  // region platform transforms

  /** Whether a pinch that the platform recognized is in progress. */
  private var pinching = false

  /**
   * A trackpad pinch that the platform recognized zooms around its position as continuous deltas,
   * which glide on when it ends. A trackpad pan comes with the platform's own inertia, so its
   * deltas end when they idle.
   */
  private fun onPlatformTransform(event: PointerEvent, density: androidx.compose.ui.unit.Density) {
    val change = event.changes.firstOrNull() ?: return
    if (change.isConsumed) {
      cancelPinch()
      return
    }
    val options = options()
    val position = change.position.toPoint(density)
    val handled =
      when (event.type) {
        PointerEventType.ScaleStart -> {
          if (!target.isGestureReady || !options.camera.settings.zoom.enabled) return
          val token = target.acquireGesture()
          if (!token.acceptsCommands) return
          pinchToken?.complete()
          pinchToken = token
          pinching = true
          accept()
          true
        }
        PointerEventType.ScaleChange -> {
          val scale = change.scaleFactor.toDouble()
          pinching &&
            scale.isFinite() &&
            scale > 0.0 &&
            pinch(
              GestureInput.Delta(
                GestureDelta(hasAnchor = true, anchor = position, zoom = log2(scale)),
              ),
            )
        }
        PointerEventType.ScaleEnd -> {
          if (!pinching) return
          pinching = false
          pinch(GestureInput.DeltaEnd(GestureDeltaEnd())).also { endPinch() }
        }
        PointerEventType.PanMove -> {
          // Platform pans report a scroll delta (positive = scroll down/right, like a wheel);
          // the camera pans in drag convention (content follows the fingers).
          val pan = (-change.panOffset) / density.density
          if (!pan.x.isFinite() || !pan.y.isFinite()) return
          delta(
            GestureDelta(
              hasAnchor = true,
              anchor = position,
              pan = ScreenPoint(pan.x.toDouble(), pan.y.toDouble()),
            ),
          )
        }
        else -> false
      }
    if (handled) event.changes.forEach { it.consume() }
  }

  private var pinchToken: CameraInputToken? = null

  private fun pinch(input: GestureInput): Boolean {
    target.observeInput()
    return handle(input, time())?.handled == true
  }

  /** Ends a platform pinch that something else took, without a glide. */
  private fun cancelPinch() {
    if (!pinching) return
    pinching = false
    target.handleGesture(GestureInput.DeltaCancel, time())
    endPinch()
  }

  private fun endPinch() {
    pinchToken?.complete()
    pinchToken = null
  }

  // endregion

  // region scroll, keys, and rotary

  private fun onScroll(
    event: PointerEvent,
    density: androidx.compose.ui.unit.Density,
    delta: androidx.compose.ui.geometry.Offset,
  ) {
    if (event.changes.any { it.isConsumed }) return
    val normalized = normalizeScroll(delta, density) ?: return
    val options = options()
    val sample = event.gestureSample(null, density)
    val position = sample.screenOffset.toScreenPoint()
    val gesture =
      when (options.bindings.scroll.select(sample, options.camera.settings)) {
        CameraAction.Pan ->
          GestureDelta(
            hasAnchor = true,
            anchor = position,
            pan = ScreenPoint(normalized.x.value.toDouble(), normalized.y.value.toDouble()),
          )
        CameraAction.Zoom -> {
          if (normalized.y.value == 0f) return
          GestureDelta(
            hasAnchor = true,
            anchor = position,
            zoom = normalized.y.value * options.bindings.scroll.zoomPerDp,
          )
        }
        else -> return
      }
    if (delta(gesture)) event.changes.forEach { it.consume() }
  }

  fun onRotary(notches: Float): Boolean {
    if (notches == 0f || !notches.isFinite()) return false
    val levels = -notches * options().bindings.rotary.zoomStepLevels
    return delta(GestureDelta(hasAnchor = true, anchor = center(), discrete = true, zoom = levels))
  }

  fun onKey(event: KeyEvent): Boolean {
    val modifiers = buildSet {
      if (event.isShiftPressed) add(KeyModifier.Shift)
      if (event.isCtrlPressed) add(KeyModifier.Ctrl)
      if (event.isAltPressed) add(KeyModifier.Alt)
      if (event.isMetaPressed) add(KeyModifier.Meta)
    }
    return keys.onSample(event.key, event.type, modifiers)
  }

  fun cancelKeys() {
    focus.claimedKeys.keys.toList().forEach { focus.claimedKeys[it] = null }
  }

  /** The center of the map, around which keys and rotary input zoom and turn. */
  private fun center(): ScreenPoint = target.viewportCenter()

  /**
   * Each press of a camera key, and each of its repeats, sends one step as a discrete delta, which
   * the recognizer eases; a quick run of them merges into one ease that speeds up.
   */
  private inner class NativeKeyInput {
    fun onSample(
      key: androidx.compose.ui.input.key.Key,
      type: KeyEventType,
      modifiers: Set<KeyModifier>,
    ): Boolean {
      // Releases close an existing claim even if its binding was removed while the key was held.
      if (type == KeyEventType.KeyUp) {
        if (key !in focus.claimedKeys) return false
        focus.claimedKeys.remove(key)
        return true
      }
      if (type != KeyEventType.KeyDown) return false
      val previous = focus.claimedKeys[key]
      if (key in focus.claimedKeys && previous == null) return true
      val settings = options()
      if (!settings.hasCameraKeys) return false
      val action: KeyAction =
        previous
          ?: settings.bindings.keys.select(key, modifiers, settings.camera.settings)
          ?: return false
      val consumed =
        when (action) {
          FocusAction.Engage -> focus.engage(byKey = true) || previous != null
          FocusAction.Disengage -> focus.disengage() || previous != null
          FocusAction.Back -> (focus.consumesBack && focus.disengage()) || previous != null
          else -> action.isCamera && focus.isEngaged
        }
      if (!consumed) return false
      if (previous == null) focus.claimedKeys[key] = action
      target.observeInput()
      if (action.isCamera) step(action, settings.bindings.keys)
      return true
    }

    private fun step(action: KeyAction, keys: KeyBinding) {
      val pan = keys.panStep.value.toDouble()
      val delta =
        when (action) {
          CameraAction.PanLeft -> GestureDelta(pan = ScreenPoint(pan, 0.0))
          CameraAction.PanRight -> GestureDelta(pan = ScreenPoint(-pan, 0.0))
          CameraAction.PanUp -> GestureDelta(pan = ScreenPoint(0.0, pan))
          CameraAction.PanDown -> GestureDelta(pan = ScreenPoint(0.0, -pan))
          CameraAction.ZoomIn -> GestureDelta(zoom = keys.zoomStepLevels)
          CameraAction.ZoomOut -> GestureDelta(zoom = -keys.zoomStepLevels)
          CameraAction.RotateLeft -> GestureDelta(bearing = -keys.bearingStepDegrees)
          CameraAction.RotateRight -> GestureDelta(bearing = keys.bearingStepDegrees)
          CameraAction.PitchUp -> GestureDelta(pitch = keys.pitchStepDegrees)
          CameraAction.PitchDown -> GestureDelta(pitch = -keys.pitchStepDegrees)
          else -> return
        }
      delta(delta.copy(hasAnchor = true, anchor = center(), discrete = true))
    }
  }

  // endregion

  private fun androidx.compose.ui.geometry.Offset.toPoint(
    density: androidx.compose.ui.unit.Density,
  ): ScreenPoint = ScreenPoint(x / density.density.toDouble(), y / density.density.toDouble())

  private fun ScreenPoint.toDp(): DpOffset = DpOffset(x.toFloat().dp, y.toFloat().dp)
}

private fun PointerType.toKind(): PointerKind =
  when (this) {
    PointerType.Mouse -> PointerKind.MOUSE
    PointerType.Stylus,
    PointerType.Eraser -> PointerKind.PEN
    else -> PointerKind.TOUCH
  }
