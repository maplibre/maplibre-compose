package org.maplibre.compose.interaction.internal

import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpSize
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.maplibre.compose.camera.internal.CameraInputToken
import org.maplibre.nativeffi.GestureInput
import org.maplibre.nativeffi.GestureNextTick
import org.maplibre.nativeffi.GestureResult
import org.maplibre.nativeffi.ScreenBox
import org.maplibre.nativeffi.RuntimeEventCameraNotch
import org.maplibre.spatialk.geojson.Position

@OptIn(ExperimentalCoroutinesApi::class)
class GestureTickerTest {
  @Test
  fun frame_requests_tick_once_per_frame_until_a_tick_asks_for_none() = runTest {
    val clock = BroadcastFrameClock()
    val target = TickTarget(this) { if (it < 3) frame() else none() }
    val results = mutableListOf<GestureResult>()
    val ticker =
      GestureTicker(target, CoroutineScope(backgroundScope.coroutineContext + clock)) {
        results += it
      }

    // Moves in one frame each ask for the next frame's tick.
    repeat(5) { ticker.schedule(frame()) }
    testScheduler.runCurrent()
    assertEquals(0, target.ticks)

    repeat(5) { frameIndex ->
      clock.sendFrame(frameIndex * 16_000_000L)
      testScheduler.runCurrent()
    }
    assertEquals(3, target.ticks)
    assertEquals(3, results.size)
  }

  @Test
  fun the_latest_request_decides_the_next_tick() = runTest {
    data class Case(val name: String, val requests: List<GestureResult>, val tickAtMs: Double?)

    val cases =
      listOf(
        Case("later time", listOf(at(100.0), at(200.0)), 200.0),
        Case("earlier time", listOf(at(200.0), at(100.0)), 100.0),
        Case("time after none", listOf(at(100.0), none(), at(150.0)), 150.0),
        Case("time after frame", listOf(frame(), at(100.0)), 100.0),
        Case("none after time", listOf(at(100.0), none()), null),
        Case("none after frame", listOf(frame(), none()), null),
      )
    for (case in cases) {
      val clock = BroadcastFrameClock()
      val scope = CoroutineScope(backgroundScope.coroutineContext + clock)
      val start = testScheduler.currentTime.toDouble()
      val target = TickTarget(this, start) { none() }
      val ticker = GestureTicker(target, scope) {}
      for (request in case.requests) {
        ticker.schedule(request.copy(nextTickMs = request.nextTickMs + start))
        testScheduler.runCurrent()
      }
      // Frames and time pass well beyond every request.
      repeat(20) { step ->
        clock.sendFrame((testScheduler.currentTime + step) * 1_000_000L)
        testScheduler.advanceTimeBy(16)
        testScheduler.runCurrent()
      }
      assertEquals(case.tickAtMs?.let { listOf(it) } ?: emptyList(), target.tickTimes, case.name)
      ticker.cancel()
    }
  }

  @Test
  fun cancel_stops_scheduled_ticks() = runTest {
    for (request in listOf(frame(), at(50.0))) {
      val clock = BroadcastFrameClock()
      val target = TickTarget(this, testScheduler.currentTime.toDouble()) { frame() }
      val ticker =
        GestureTicker(target, CoroutineScope(backgroundScope.coroutineContext + clock)) {}
      ticker.schedule(request.copy(nextTickMs = request.nextTickMs + testScheduler.currentTime))
      testScheduler.runCurrent()
      ticker.cancel()
      repeat(10) {
        clock.sendFrame(testScheduler.currentTime * 1_000_000L)
        testScheduler.advanceTimeBy(16)
        testScheduler.runCurrent()
      }
      assertEquals(0, target.ticks, "$request")
    }
  }

  /** A recognizer whose ticks answer with [answer] for the tick's index, on the test's clock. */
  private class TickTarget(
    private val test: TestScope,
    private val origin: Double = 0.0,
    private val answer: (Int) -> GestureResult,
  ) : GestureInputTarget {
    val tickTimes = mutableListOf<Double>()
    val ticks: Int
      get() = tickTimes.size

    override fun gestureNow(): Double = test.testScheduler.currentTime.toDouble()

    override fun gestureTime(ageMillis: Double): Double = gestureNow() - ageMillis

    override fun handleGesture(input: GestureInput, timeMs: Double): GestureResult? {
      if (input != GestureInput.Tick) return null
      tickTimes += timeMs - origin
      return answer(tickTimes.size)
    }

    override val isGestureReady: Boolean = true

    override fun cancelGesture(token: CameraInputToken) = Unit

    override fun positionFromScreenLocation(offset: DpOffset): Position? = null

    override fun acquireGesture(): CameraInputToken = error("Not used by the ticker")

    override var onGestureCancelled: (() -> Unit)? = null


    override var onCameraNotch: ((RuntimeEventCameraNotch) -> Unit)? = null

    override val viewportSize: DpSize = DpSize.Zero

    override fun setGestureSlops(slops: GestureSlops?) = Unit
  }
}

private fun result(nextTick: GestureNextTick, nextTickMs: Double = 0.0) =
  GestureResult(
    handled = false,
    nextTick = nextTick,
    nextTickMs = nextTickMs,
    boxZoomActive = false,
    boxZoom = ScreenBox(),
    events = emptyList(),
    pointerGestureActive = false,
  )

private fun frame() = result(GestureNextTick.FRAME)

private fun none() = result(GestureNextTick.NONE)

private fun at(ms: Double) = result(GestureNextTick.AT, ms)
