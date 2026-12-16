package org.maplibre.compose.interaction.internal

import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.isAltPressed
import androidx.compose.ui.input.pointer.isBackPressed
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isForwardPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.isTertiaryPressed
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import kotlin.math.log2
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import org.maplibre.compose.camera.internal.CameraInputToken
import org.maplibre.compose.interaction.ClickEvent
import org.maplibre.compose.interaction.GestureAnchor
import org.maplibre.compose.interaction.GestureOptions
import org.maplibre.compose.interaction.HapticNotchTrigger
import org.maplibre.compose.interaction.KeyModifier
import org.maplibre.compose.interaction.MapInteractions
import org.maplibre.compose.interaction.PointerButton
import org.maplibre.compose.interaction.UnspecifiedHapticNotchTrigger
import org.maplibre.compose.map.internal.toScreenPoint
import org.maplibre.nativeffi.CameraAxis
import org.maplibre.nativeffi.CameraNotchSource
import org.maplibre.nativeffi.GestureConfirmTap
import org.maplibre.nativeffi.GestureDelta
import org.maplibre.nativeffi.GestureDeltaEnd
import org.maplibre.nativeffi.GestureDragAction
import org.maplibre.nativeffi.GestureEvent
import org.maplibre.nativeffi.GestureInput
import org.maplibre.nativeffi.GestureMode
import org.maplibre.nativeffi.GesturePointer
import org.maplibre.nativeffi.GesturePointerDown
import org.maplibre.nativeffi.GesturePointerFlag
import org.maplibre.nativeffi.GestureResult
import org.maplibre.nativeffi.PointerKind
import org.maplibre.nativeffi.RuntimeEventCameraNotch
import org.maplibre.nativeffi.ScreenPoint

/**
 * Passes one input node's events to [target]'s gesture recognizer, which recognizes them and moves
 * the camera as the map's camera settings allow. Main thread only.
 *
 * The recognizer takes points in logical pixels and times on one clock that only goes forward. The
 * taps that it reports go to click handlers. Scrolling, keys, and rotary input have no recognizer
 * input of their own, so they become deltas.
 */
internal class EngineGestureInput(
  private val target: GestureInputTarget,
  private val scope: CoroutineScope,
  private val focusRequester: FocusRequester,
  private val focus: InputFocus,
  private val boxZoom: BoxZoomPreview,
  private val gestureOptions: () -> GestureOptions,
  private val interactions: () -> MapInteractions,
  captureClickPath: (TapFamily) -> ClickPath?,
  private val confirmInstantClick: suspend (ClickEvent) -> ClickPath?,
  private val onHaptic: (HapticFeedbackType) -> Unit,
) {
  private val taps = TapDispatcher(scope, captureClickPath) { interactions().callbacks }
  private val ticker = GestureTicker(target, scope, ::answer)

  /** The camera authority of the pointers in progress. */
  private var token: CameraInputToken? = null

  /** The recognizer's pointer ids of the pointers that it holds, by Compose pointer. */
  private val pressed = mutableMapOf<PointerId, UInt>()

  /**
   * The click metadata each recognizer pointer went down with, kept for the taps its lift reports.
   */
  private val downs = mutableMapOf<UInt, ClickEvent>()

  /** Taps that the recognizer reported and may still confirm as single taps, by pointer. */
  private val unconfirmedTaps = mutableMapOf<UInt, UnconfirmedTap>()

  private class UnconfirmedTap(val event: ClickEvent, var instantPath: ClickPath? = null)

  private var nextPointerId = 1u

  /** The held keys' modes that the recognizer last got. */
  private var modes = GestureMode.NONE

  private val keys = KeyInput()

  init {
    target.onGestureCancelled = ::cancelInput
    target.onCameraNotch = ::playNotch
  }

  /** Plays the feedback of the haptic notch that a gesture or its glide reached. */
  private fun playNotch(event: RuntimeEventCameraNotch) {
    val gestures = gestureOptions()
    val notches =
      when (event.axis) {
        CameraAxis.ZOOM -> gestures.zoom.haptics
        CameraAxis.BEARING -> gestures.rotate.haptics
        CameraAxis.PITCH -> gestures.pitch.haptics
        else -> emptyList()
      }
    val notch = notches.getOrNull(event.kind.toInt()) ?: return
    val plays =
      when (notch.trigger) {
        HapticNotchTrigger.Active -> event.source == CameraNotchSource.ACTIVE
        HapticNotchTrigger.ActiveAndMomentum -> true
        UnspecifiedHapticNotchTrigger -> false
      }
    if (plays) onHaptic(notch.type)
  }

  private fun cancelInput() {
    cancelPointers()
    cancelPinch()
  }

  fun cancel() {
    cancelInput()
    cancelKeys()
    ticker.cancel()
    unconfirmedTaps.clear()
    target.setGestureSlops(null)
    if (target.onGestureCancelled == ::cancelInput) target.onGestureCancelled = null
    if (target.onCameraNotch == ::playNotch) target.onCameraNotch = null
  }

  private fun time(): Double = target.gestureTime()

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
    answer(result)
    ticker.schedule(result)
    return result
  }

  private fun answer(result: GestureResult) {
    if (result.boxZoomActive) {
      boxZoom.update(result.boxZoom.min.toDp(), result.boxZoom.max.toDp())
    } else {
      boxZoom.clear()
    }
    deliver(result.events)
  }

  /**
   * A single tap that the recognizer confirmed is a click, a double tap is a double click, and a
   * long press is a long click.
   */
  private fun deliver(events: List<GestureEvent>) {
    for (event in events) {
      when (event) {
        is GestureEvent.Tap ->
          downs[event.value.id]?.let { down ->
            val id = event.value.id
            val tap = UnconfirmedTap(down.at(event.value.position))
            unconfirmedTaps[id] = tap
            // Secondary clicks never pair into a double tap; confirm them immediately.
            if (PointerButton.Secondary in tap.event.buttons) {
              handle(GestureInput.ConfirmTap(GestureConfirmTap(id)), time())
            } else {
              // An instant click doesn't wait for a second tap. The answer can take a feature
              // query; the recognizer ignores a confirmation that comes after the second press.
              scope.launch(start = CoroutineStart.UNDISPATCHED) {
                val path = confirmInstantClick(tap.event) ?: return@launch
                if (unconfirmedTaps[id] === tap) {
                  tap.instantPath = path
                  try {
                    handle(GestureInput.ConfirmTap(GestureConfirmTap(id)), time())
                  } finally {
                    tap.instantPath = null
                  }
                }
              }
            }
          }
        is GestureEvent.SingleTap ->
          unconfirmedTaps.remove(event.value.id)?.let { tap ->
            emitTap(
              if (PointerButton.Secondary in tap.event.buttons) TapFamily.SecondaryClick
              else TapFamily.Tap,
              tap.event,
              tap.instantPath,
            )
          }
        is GestureEvent.DoubleTap -> {
          // The first tap won't be confirmed as a single tap.
          unconfirmedTaps.clear()
          downs[event.value.id]?.let { emitTap(TapFamily.DoubleTap, it.at(event.value.position)) }
        }
        is GestureEvent.LongPress ->
          downs[event.value.id]?.let { emitTap(TapFamily.LongPress, it.at(event.value.position)) }
        else -> Unit
      }
    }
  }

  private fun ClickEvent.at(point: ScreenPoint): ClickEvent {
    val offset = point.toDp()
    return ClickEvent(
      uptimeMillis,
      offset,
      target.positionFromScreenLocation(offset),
      pointerTypes,
      buttons,
      modifierKeys,
    )
  }

  /** Delivers a tap that the recognizer reported to the click handlers. */
  private fun emitTap(family: TapFamily, event: ClickEvent, preCapturedPath: ClickPath? = null) {
    accept()
    taps.dispatch(family, event, preCapturedPath)
  }

  /**
   * Sends a delta that isn't a pointer's. It joins held pointers or a platform pinch, as the
   * recognizer does, and is otherwise one complete input.
   */
  private fun delta(delta: GestureDelta, timeMs: Double = time()): Boolean {
    if (!target.isGestureReady) return false
    val held = token ?: pinchToken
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
    // Compose's detectors take pointers at its touch slop, so the map takes them no sooner.
    target.setGestureSlops(GestureSlops(touch = (viewConfiguration.touchSlop / density).toDouble()))
    try {
      awaitPointerEventScope {
        while (true) {
          val event = awaitPointerEvent()
          when {
            event.type == PointerEventType.Scroll ->
              onScroll(event, this, scrollConverter(event, this, size))
            isPlatformTransform(event.type) -> onPlatformTransform(event, this)
            else -> onPointers(event, this)
          }
        }
      }
    } finally {
      cancelPointers()
      cancelPinch()
    }
  }

  /**
   * Whether the recognizer took the held pointers' gesture: it passed its slop and moves the
   * camera. Until then the map consumes none of their moves, so a child or parent that claims the
   * pointers first, as a Compose drag or transform does past the same slop, takes them before the
   * map moves.
   */
  private var claimed = false

  private fun onPointers(event: PointerEvent, density: Density) {
    // A pointer that something else claimed before the map did leaves without a tap.
    if (!claimed && event.changes.any { it.id in pressed && it.isConsumed }) {
      cancelPointers()
      return
    }
    sendModes(event)

    // The samples that the event batched for the held pointers that moved, in time order across
    // pointers, so the recognizer measures each release's speed from them.
    val moves =
      event.changes
        .filter {
          it.id in pressed &&
            it.pressed &&
            !it.isConsumed &&
            (it.positionChanged() || it.historical.isNotEmpty())
        }
        .flatMap { change ->
          change.historical.map { Move(change, it.position, it.uptimeMillis) } +
            Move(change, change.position, change.uptimeMillis)
        }
    send(moves, density)

    for (change in event.changes) {
      when {
        change.changedToDownIgnoreConsumed() && !change.isConsumed -> onDown(event, change, density)
        // Compose cancels a gesture, as when a parent takes the pointers, with releases that are
        // already consumed.
        change.changedToUpIgnoreConsumed() && change.id in pressed -> {
          val id = checkNotNull(pressed.remove(change.id))
          val pointer = GesturePointer(id, change.position.toPoint(density))
          val input =
            if (change.isConsumed) GestureInput.PointerCancel(pointer)
            else GestureInput.PointerUp(pointer)
          if (handle(input, eventTime(change.uptimeMillis))?.handled == true) change.consume()
          downs.remove(id)
          if (pressed.isEmpty()) endPointers()
        }
      }
    }
  }

  /** Held Ctrl turns a drag into rotating, and held Shift into a box zoom or a zoom-out tap. */
  private fun sendModes(event: PointerEvent) {
    val keys = event.keyboardModifiers
    var next = GestureMode.NONE
    if (keys.isCtrlPressed) next = next or GestureMode.ROTATE
    if (keys.isShiftPressed) next = next or GestureMode.BOX_ZOOM or GestureMode.ZOOM_OUT
    if (next == modes) return
    modes = next
    val timeMs = if (pressed.isEmpty()) time() else eventTime(event.changes.first().uptimeMillis)
    handle(GestureInput.Modes(next), timeMs)
  }

  private class Move(val change: PointerInputChange, val position: Offset, val uptime: Long)

  private fun send(moves: List<Move>, density: Density) {
    for (move in moves.sortedBy { it.uptime }) {
      val id = pressed[move.change.id] ?: continue
      val input = GestureInput.PointerMove(GesturePointer(id, move.position.toPoint(density)))
      val result = handle(input, eventTime(move.uptime)) ?: continue
      if (result.pointerGestureActive && !claimed) {
        claimed = true
        // A tap followed by this gesture, such as a quick zoom, won't be confirmed as a single tap.
        unconfirmedTaps.clear()
        accept()
      }
      if (claimed && result.handled) move.change.consume()
    }
  }

  private fun onDown(event: PointerEvent, change: PointerInputChange, density: Density) {
    if (!target.isGestureReady) return
    // A press takes the camera from programmatic movement.
    val token = token ?: target.acquireGesture().also { token = it }
    if (!token.acceptsCommands) return
    if (pressed.isEmpty()) uptimeOffset = null
    val id = nextPointerId++
    val kind = change.type.toKind()
    val click = event.toClickEvent(target, density, change.position, setOf(change.type))
    pressed[change.id] = id
    downs[id] = click
    val down =
      GesturePointerDown(
        id,
        kind,
        click.screenOffset.toScreenPoint(),
        dragAction(kind, event.buttons),
        // Touches pinch, twist, and tilt together, and a held second tap zooms.
        if (kind == PointerKind.TOUCH) {
          GesturePointerFlag.ALLOW_PINCH or GesturePointerFlag.ALLOW_TAP_DRAG
        } else {
          GesturePointerFlag.NONE
        },
      )
    handle(GestureInput.PointerDown(down), eventTime(change.uptimeMillis))
  }

  /** A mouse's main button pans and its secondary button rotates. Touches and pens pan. */
  private fun dragAction(kind: PointerKind, buttons: PointerButtons): GestureDragAction =
    when {
      kind != PointerKind.MOUSE || buttons.isPrimaryPressed -> GestureDragAction.PAN
      buttons.isSecondaryPressed -> GestureDragAction.ROTATE
      else -> GestureDragAction.NONE
    }

  /** The map recognized a drag or a tap: it takes focus, and engages for keys. */
  private fun accept() {
    val _ = runCatching { focusRequester.requestFocus() }
    focus.engage(byKey = false)
  }

  /** Ends the held pointers without a tap or a glide, as when the camera is taken from them. */
  private fun cancelPointers() {
    if (pressed.isEmpty()) return
    val now = time()
    val held = pressed.values.toList()
    pressed.clear()
    for (id in held) {
      // Through handle, so a tap that this press could have paired with is still confirmed.
      handle(GestureInput.PointerCancel(GesturePointer(id)), now)
      downs.remove(id)
    }
    boxZoom.clear()
    endPointers()
  }

  private fun endPointers() {
    claimed = false
    token?.complete()
    token = null
  }

  // endregion

  // region platform transforms

  /** Whether a pinch that the platform recognized is in progress. */
  private var pinching = false

  /** Whether that pinch zooms around its position, as the options said when it started. */
  private var pinchAnchored = false

  /**
   * A trackpad pinch that the platform recognized zooms around its position as continuous deltas,
   * which glide on when it ends. A trackpad pan comes with the platform's own inertia, so its
   * deltas end when they idle.
   */
  private fun onPlatformTransform(event: PointerEvent, density: Density) {
    val change = event.changes.firstOrNull() ?: return
    if (change.isConsumed) {
      cancelPinch()
      return
    }
    val position = change.position.toPoint(density)
    val handled =
      when (event.type) {
        PointerEventType.ScaleStart -> {
          val gestures = gestureOptions()
          if (!target.isGestureReady || !gestures.zoom.enabled || !gestures.pinch.zoomEnabled) {
            return
          }
          val token = target.acquireGesture()
          if (!token.acceptsCommands) return
          pinchToken?.complete()
          pinchToken = token
          pinching = true
          pinchAnchored = gestures.pinch.zoomAnchor == GestureAnchor.FocalPoint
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
                GestureDelta(
                  hasAnchor = pinchAnchored,
                  anchor = position,
                  zoom = log2(scale),
                ),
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

  private fun pinch(input: GestureInput): Boolean = handle(input, time())?.handled == true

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

  /** A wheel zooms around the pointer or the camera center, as the scroll options say. */
  private fun onScroll(event: PointerEvent, density: Density, delta: Offset) {
    if (event.changes.any { it.isConsumed }) return
    val normalized = normalizeScroll(delta, density) ?: return
    if (normalized.y.value == 0f) return
    val change = event.changes.firstOrNull() ?: return
    val zoom =
      GestureDelta(
        hasAnchor = gestureOptions().scroll.anchor == GestureAnchor.FocalPoint,
        anchor = change.position.toPoint(density),
        zoom = normalized.y.value * ScrollZoomPerDp,
      )
    if (delta(zoom)) event.changes.forEach { it.consume() }
  }

  fun onRotary(notches: Float): Boolean {
    if (notches == 0f || !notches.isFinite()) return false
    val levels = -notches * RotaryZoomStepLevels
    return delta(GestureDelta(discrete = true, zoom = levels))
  }

  fun onKey(event: KeyEvent): Boolean =
    keys.onSample(
      event.key,
      event.type,
      typed = event.utf16CodePoint,
      shift = event.isShiftPressed,
      other = event.isCtrlPressed || event.isAltPressed || event.isMetaPressed,
    )

  fun cancelKeys() {
    focus.claimedKeys.entries.forEach { it.setValue(null) }
  }

  /**
   * Arrows pan, and with Shift turn and tilt; the keys that type `+` and `-` zoom. Enter engages
   * the map for keys, and Escape or Back disengages it. Each press of a camera key, and each of its
   * repeats, sends one step as a discrete delta, which the recognizer eases; a quick run of them
   * merges into one ease that speeds up.
   */
  private inner class KeyInput {
    fun onSample(
      key: Key,
      type: KeyEventType,
      typed: Int,
      shift: Boolean,
      other: Boolean,
    ): Boolean {
      // Releases close an existing claim.
      if (type == KeyEventType.KeyUp) {
        if (key !in focus.claimedKeys) return false
        focus.claimedKeys.remove(key)
        return true
      }
      if (type != KeyEventType.KeyDown) return false
      val previous = focus.claimedKeys[key]
      if (key in focus.claimedKeys && previous == null) return true
      val action = previous ?: action(key, typed, shift, other) ?: return false
      // A camera key that the recognizer doesn't use, as when its movement is off, stays unclaimed.
      val consumed =
        when (action) {
          KeyAction.Engage -> focus.engage(byKey = true) || previous != null
          KeyAction.Disengage -> focus.disengage() || previous != null
          KeyAction.Back -> (focus.consumesBack && focus.disengage()) || previous != null
          else -> (focus.isEngaged && step(action)) || previous != null
        }
      if (!consumed) return false
      if (previous == null) focus.claimedKeys[key] = action
      return true
    }

    private fun action(key: Key, typed: Int, shift: Boolean, other: Boolean): KeyAction? {
      if (other) return null
      return when (key) {
        Key.DirectionLeft -> if (shift) KeyAction.RotateLeft else KeyAction.PanLeft
        Key.DirectionRight -> if (shift) KeyAction.RotateRight else KeyAction.PanRight
        Key.DirectionUp -> if (shift) KeyAction.PitchUp else KeyAction.PanUp
        Key.DirectionDown -> if (shift) KeyAction.PitchDown else KeyAction.PanDown
        Key.Enter,
        Key.NumPadEnter,
        Key.DirectionCenter -> KeyAction.Engage.takeIf { !shift }
        Key.Escape -> KeyAction.Disengage
        Key.Back -> KeyAction.Back
        else -> zoomKeyAction(key, typed, shift)
      }
    }

    /** Sends [action]'s step and returns whether the recognizer used it. */
    private fun step(action: KeyAction): Boolean {
      val pan = KeyPanStep
      val delta =
        when (action) {
          KeyAction.PanLeft -> GestureDelta(pan = ScreenPoint(pan, 0.0))
          KeyAction.PanRight -> GestureDelta(pan = ScreenPoint(-pan, 0.0))
          KeyAction.PanUp -> GestureDelta(pan = ScreenPoint(0.0, pan))
          KeyAction.PanDown -> GestureDelta(pan = ScreenPoint(0.0, -pan))
          KeyAction.ZoomIn -> GestureDelta(zoom = 1.0)
          KeyAction.ZoomOut -> GestureDelta(zoom = -1.0)
          KeyAction.RotateLeft -> GestureDelta(bearing = -KeyBearingStep)
          KeyAction.RotateRight -> GestureDelta(bearing = KeyBearingStep)
          KeyAction.PitchUp -> GestureDelta(pitch = KeyPitchStep)
          KeyAction.PitchDown -> GestureDelta(pitch = -KeyPitchStep)
          KeyAction.Engage,
          KeyAction.Disengage,
          KeyAction.Back -> return false
        }
      return delta(delta.copy(discrete = true))
    }
  }

  // endregion

  private fun Offset.toPoint(density: Density): ScreenPoint =
    ScreenPoint(x / density.density.toDouble(), y / density.density.toDouble())

  private fun ScreenPoint.toDp(): DpOffset = DpOffset(x.toFloat().dp, y.toFloat().dp)
}

/**
 * Returns the zoom step of a key press, or null when the key doesn't zoom.
 *
 * Each keyboard layout puts `+` and `-` on different keys, and a [Key] is a position on the
 * keyboard on some platforms and the layout's own key on others. So [typed], the event's
 * `utf16CodePoint`, decides: `+` zooms in and `-` zooms out, on the main keys and the numpad. `=`
 * without Shift also zooms in, for the layouts that type `+` with Shift on that key. An event that
 * reports no character goes by its [key].
 */
internal fun zoomKeyAction(key: Key, typed: Int, shift: Boolean): KeyAction? {
  // The browser reports a key that types nothing as its legacy key code, and Insert's is `-`.
  if (key == Key.Insert) return null
  return when (typed) {
    '+'.code -> KeyAction.ZoomIn
    '='.code -> KeyAction.ZoomIn.takeIf { !shift }
    '-'.code -> KeyAction.ZoomOut
    0,
    AwtCharUndefined ->
      when (key) {
        Key.Plus,
        Key.Equals -> KeyAction.ZoomIn
        Key.Minus -> KeyAction.ZoomOut.takeIf { !shift }
        else -> null
      }
    else -> null
  }
}

private fun isPlatformTransform(type: PointerEventType): Boolean =
  type == PointerEventType.ScaleStart ||
    type == PointerEventType.ScaleChange ||
    type == PointerEventType.ScaleEnd ||
    type == PointerEventType.PanStart ||
    type == PointerEventType.PanMove ||
    type == PointerEventType.PanEnd

private fun PointerEvent.toClickEvent(
  target: GestureInputTarget?,
  density: Density,
  offset: Offset,
  types: Set<PointerType>,
): ClickEvent {
  val location = DpOffset((offset.x / density.density).dp, (offset.y / density.density).dp)
  return ClickEvent(
    uptimeMillis = changes.maxOfOrNull { it.uptimeMillis } ?: 0L,
    screenOffset = location,
    position = target?.positionFromScreenLocation(location),
    pointerTypes = types,
    buttons =
      buildSet {
        if (buttons.isPrimaryPressed) add(PointerButton.Primary)
        if (buttons.isSecondaryPressed) add(PointerButton.Secondary)
        if (buttons.isTertiaryPressed) add(PointerButton.Tertiary)
        if (buttons.isBackPressed) add(PointerButton.Back)
        if (buttons.isForwardPressed) add(PointerButton.Forward)
      },
    modifierKeys =
      buildSet {
        if (keyboardModifiers.isShiftPressed) add(KeyModifier.Shift)
        if (keyboardModifiers.isCtrlPressed) add(KeyModifier.Ctrl)
        if (keyboardModifiers.isAltPressed) add(KeyModifier.Alt)
        if (keyboardModifiers.isMetaPressed) add(KeyModifier.Meta)
      },
  )
}

/** The character of an AWT key event that types nothing, `KeyEvent.CHAR_UNDEFINED`. */
private const val AwtCharUndefined = 0xFFFF

/** Zoom levels per dp of wheel scrolling. */
private const val ScrollZoomPerDp = 1.0 / 300.0

/** Zoom levels per rotary detent. */
private const val RotaryZoomStepLevels = 0.15

/** Logical pixels per arrow key press. */
private const val KeyPanStep = 100.0

/** Degrees per Shift+arrow press. */
private const val KeyBearingStep = 15.0
private const val KeyPitchStep = 10.0

internal fun PointerType.toKind(): PointerKind =
  when (this) {
    PointerType.Mouse -> PointerKind.MOUSE
    PointerType.Stylus,
    PointerType.Eraser -> PointerKind.PEN
    else -> PointerKind.TOUCH
  }
