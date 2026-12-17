package org.maplibre.compose.capture

import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlin.time.Duration
import org.jetbrains.skia.Canvas as SkiaCanvas
import org.maplibre.compose.MaplibreComposable
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.StyleOptions

/** Frame size in dp, pixel [density], frame rate, and H.264 [crf] quality. */
data class OutputSpec(
  val size: DpSize = DpSize(1280.dp, 720.dp),
  val density: Float = 2f,
  val fps: Int = 30,
  val crf: Int = 12,
) {
  init {
    require(size.width.value.isFinite() && size.width > 0.dp) {
      "Output width must be positive, got ${size.width}"
    }
    require(size.height.value.isFinite() && size.height > 0.dp) {
      "Output height must be positive, got ${size.height}"
    }
    require(density.isFinite() && density > 0f) { "Density must be positive, got $density" }
    require(fps > 0) { "FPS must be positive, got $fps" }
    require(crf in 0..51) { "CRF must be in 0..51, got $crf" }
  }
}

/** A still PNG captured at [at] seconds into a shot, optionally overriding size or density. */
data class Still(
  val name: String,
  val at: Double = 0.0,
  val size: DpSize? = null,
  val density: Float? = null,
) {
  init {
    require(name.isNotBlank()) { "Still name must not be blank" }
    require(at.isFinite() && at >= 0.0) { "Still time must be finite and non-negative, got $at" }
    if (size != null) {
      require(size.width.value.isFinite() && size.width > 0.dp) {
        "Still width must be positive, got ${size.width}"
      }
      require(size.height.value.isFinite() && size.height > 0.dp) {
        "Still height must be positive, got ${size.height}"
      }
    }
    if (density != null) {
      require(density.isFinite() && density > 0f) { "Still density must be positive, got $density" }
    }
  }
}

/** How a reel transitions from the previous shot into a shot. */
sealed interface Transition {
  /** Hard cut with no overlap; joined without re-encoding when every shot uses [Cut]. */
  data object Cut : Transition

  /** Cross-dissolve over [duration]. */
  data class Dissolve(val duration: Duration) : Transition {
    init {
      require(duration > Duration.ZERO) { "Dissolve duration must be positive, got $duration" }
    }
  }
}

/**
 * One self-contained map capture: a [baseStyle], [styleOptions], declarative MapLibre Compose
 * [content], and a [camera] track.
 *
 * A shot with positive [duration] renders `<name>.mp4` as well as its [stills]; a shot with zero
 * [duration] renders only its [stills].
 */
class Shot(
  val name: String,
  val description: String = "",
  val baseStyle: BaseStyle,
  val camera: CameraTrack,
  val duration: Duration = Duration.ZERO,
  val stills: List<Still> = emptyList(),
  val transition: Transition = Transition.Cut,
  val transparent: Boolean = false,
  val prepare: suspend () -> Unit = {},
  val prepareStyle: (suspend () -> BaseStyle)? = null,
  val styleOptions: (time: Double) -> StyleOptions = { StyleOptions() },
  val overlay:
    ((canvas: SkiaCanvas, width: Int, height: Int, density: Float, time: Double) -> Unit)? =
    null,
  val content: @Composable @MaplibreComposable (time: Double) -> Unit = {},
) {
  init {
    require(name.isNotBlank()) { "Shot name must not be blank" }
    require(duration >= Duration.ZERO) { "Shot duration must be non-negative, got $duration" }
  }
}

/** A named collection of shots rendered together and concatenated into `<name>.mp4`. */
data class Reel(
  val name: String,
  val description: String = "",
  val output: OutputSpec = OutputSpec(),
  val shots: List<Shot>,
) {
  init {
    require(name.isNotBlank()) { "Reel name must not be blank" }
    require(shots.isNotEmpty()) { "Reel '$name' needs at least one shot" }
    val shotNames = shots.map { it.name }
    require(shotNames.toSet().size == shotNames.size) {
      "Shot names in reel '$name' must be unique"
    }
    val stillNames = shots.flatMap { it.stills }.map { it.name }
    require(stillNames.toSet().size == stillNames.size) {
      "Still names in reel '$name' must be unique"
    }
  }
}
