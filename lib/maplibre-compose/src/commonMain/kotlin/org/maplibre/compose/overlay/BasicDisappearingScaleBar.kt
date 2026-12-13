package org.maplibre.compose.overlay

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * An animated scale bar that appears when the [zoom] level of the map changes, and then disappears
 * after [visibilityDuration].
 *
 * The Material 3 module provides a themed version.
 *
 * @param metersPerDp how many meters are displayed in one device independent pixel (dp), i.e. the
 *   scale. See
 *   [Viewport.metersPerDpAtCenter][org.maplibre.compose.camera.Viewport.metersPerDpAtCenter]. It is
 *   called while drawing. Read map state inside it rather than capturing a value.
 * @param zoom zoom level of the map. It is observed as snapshot state. Read map state inside it
 *   rather than capturing a value.
 * @param modifier the [Modifier] to be applied to this layout node
 * @param measures which measures to show on the scale bar. The default follows the system settings,
 *   or otherwise the user's locale.
 * @param color scale bar and text color.
 * @param haloColor halo for better visibility when displayed on top of the map
 * @param haloWidth scale bar and text halo width
 * @param barWidth scale bar width
 * @param textStyle Text style. The font size determines the scale bar height.
 * @param alignment horizontal alignment of the scale bar and text
 * @param visibilityDuration how long it should be visible after the zoom changed
 * @param enterTransition EnterTransition(s) used for the appearing animation
 * @param exitTransition ExitTransition(s) used for the disappearing animation
 */
@Composable
public fun BasicDisappearingScaleBar(
  metersPerDp: () -> Double,
  zoom: () -> Double,
  modifier: Modifier = Modifier,
  measures: ScaleBarMeasures = ScaleBarDefaults.measures(),
  color: Color = ScaleBarDefaults.ContentColor,
  haloColor: Color = ScaleBarDefaults.HaloColor,
  haloWidth: Dp = ScaleBarDefaults.HaloWidth,
  barWidth: Dp = ScaleBarDefaults.BarWidth,
  textStyle: TextStyle = ScaleBarDefaults.ContentTextStyle,
  alignment: Alignment.Horizontal = Alignment.Start,
  visibilityDuration: Duration = 3.seconds,
  enterTransition: EnterTransition = fadeIn(),
  exitTransition: ExitTransition = fadeOut(),
) {
  val visible = remember { MutableTransitionState(true) }
  val currentVisibilityDuration by rememberUpdatedState(visibilityDuration)
  // Keyed on nothing: a new zoom lambda must not restart the timer and show the bar.
  val currentZoom by rememberUpdatedState(zoom)

  LaunchedEffect(Unit) {
    runDisappearingTimer(
      value = { currentZoom() },
      visibilityDuration = { currentVisibilityDuration },
    ) { show ->
      if (visible.targetState != show) visible.targetState = show
    }
  }

  AnimatedVisibility(
    visibleState = visible,
    modifier = modifier,
    enter = enterTransition,
    exit = exitTransition,
  ) {
    BasicScaleBar(
      metersPerDp = metersPerDp,
      measures = measures,
      haloColor = haloColor,
      haloWidth = haloWidth,
      color = color,
      barWidth = barWidth,
      textStyle = textStyle,
      alignment = alignment,
    )
  }
}

/**
 * Shows content whenever [value] changes and hides it after [visibilityDuration] of quiet,
 * coalescing extending deadlines without cancelling the active timer on every frame.
 */
internal suspend fun <T> runDisappearingTimer(
  value: () -> T,
  visibilityDuration: () -> Duration,
  timeSource: TimeSource.WithComparableMarks = TimeSource.Monotonic,
  onVisibilityChange: (Boolean) -> Unit,
) = coroutineScope {
  var targetDeadline: ComparableTimeMark? = null
  var hideJob: Job? = null

  fun scheduleHide(initialDeadline: ComparableTimeMark) {
    var job: Job? = null
    job =
      launch(start = CoroutineStart.LAZY) {
        var activeDeadline = initialDeadline
        while (true) {
          val remaining = activeDeadline - timeSource.markNow()
          if (remaining > Duration.ZERO) delay(remaining)
          val latest = targetDeadline
          if (latest != null && latest > activeDeadline) {
            activeDeadline = latest
          } else {
            break
          }
        }
        if (hideJob === job) {
          targetDeadline = null
          hideJob = null
          onVisibilityChange(false)
        }
      }
    hideJob = job
    job.start()
  }

  snapshotFlow { value() }
    .collect {
      onVisibilityChange(true)
      val duration = visibilityDuration()
      if (duration == Duration.INFINITE) {
        hideJob?.cancel()
        hideJob = null
        targetDeadline = null
      } else {
        val nextDeadline = timeSource.markNow() + duration
        val previous = targetDeadline
        targetDeadline = nextDeadline
        if (hideJob == null) {
          scheduleHide(nextDeadline)
        } else if (previous != null && nextDeadline < previous) {
          hideJob?.cancel()
          scheduleHide(nextDeadline)
        }
      }
    }
}
