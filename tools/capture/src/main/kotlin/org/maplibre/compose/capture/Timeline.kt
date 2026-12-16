package org.maplibre.compose.capture

import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.cosh
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sinh
import kotlin.math.sqrt
import kotlin.math.tan
import kotlin.math.tanh
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.spatialk.geojson.Position

/** How a value moves from the previous keyframe to the keyframe that names the easing. */
enum class Easing {
  Linear,
  EaseIn,
  EaseOut,
  EaseInOut,

  /**
   * Cubic Hermite curve using tangents from neighboring keyframes, so a run of [Smooth] keyframes
   * passes through intermediate points without stopping.
   */
  Smooth,

  /** Camera only: van Wijk and Nuij optimal zoom/pan curve, like MapLibre's `flyTo`. */
  Fly;

  /** Maps linear progress in 0..1 to eased progress. */
  fun progress(t: Double): Double =
    when (this) {
      Linear,
      Smooth -> t
      EaseIn -> t * t * t
      EaseOut -> 1.0 - (1.0 - t).pow(3)
      EaseInOut,
      Fly -> if (t < 0.5) 4.0 * t * t * t else 1.0 - (-2.0 * t + 2.0).pow(3) / 2.0
    }
}

/** A value at [at] seconds from the start of a shot, reached with [easing]. */
data class Keyframe<T>(val at: Double, val value: T, val easing: Easing = Easing.EaseInOut) {
  init {
    require(at.isFinite() && at >= 0.0) { "Keyframe time must be finite and non-negative, got $at" }
  }
}

/** Values that change over time. A track with one keyframe holds that value. */
class Track<T>(keyframes: List<Keyframe<T>>) {
  val keyframes: List<Keyframe<T>> = keyframes.sortedBy { it.at }

  init {
    require(this.keyframes.isNotEmpty()) { "A track needs at least one keyframe" }
    for (i in 1 until this.keyframes.size) {
      require(this.keyframes[i].at > this.keyframes[i - 1].at) {
        "Duplicate keyframe time ${this.keyframes[i].at} s"
      }
    }
  }

  internal inline fun <R> sample(
    time: Double,
    hold: (Keyframe<T>) -> R,
    between: (index: Int, progress: Double) -> R,
  ): R {
    val next = keyframes.indexOfFirst { it.at > time }
    if (next == 0) return hold(keyframes.first())
    if (next < 0) return hold(keyframes.last())
    val from = keyframes[next - 1]
    if (time == from.at) return hold(from)
    val to = keyframes[next]
    val linear = ((time - from.at) / (to.at - from.at)).coerceIn(0.0, 1.0)
    return between(next, to.easing.progress(linear))
  }

  /**
   * Interpolates one component between keyframes `index - 1` and `index`. A [Easing.Smooth] segment
   * follows a cubic Hermite curve with tangents from the neighboring keyframes.
   */
  internal fun component(index: Int, progress: Double, value: (T) -> Double): Double {
    val from = keyframes[index - 1]
    val to = keyframes[index]
    val a = value(from.value)
    val b = value(to.value)
    if (to.easing != Easing.Smooth) return a + (b - a) * progress
    val span = to.at - from.at
    fun slope(i: Int): Double {
      val before = keyframes.getOrNull(i - 1)
      val after = keyframes.getOrNull(i + 1)
      if (before == null || after == null) return 0.0
      return (value(after.value) - value(before.value)) / (after.at - before.at)
    }
    val m0 = slope(index - 1) * span
    val m1 = slope(index) * span
    val t = progress
    val t2 = t * t
    val t3 = t2 * t
    return (2 * t3 - 3 * t2 + 1) * a +
      (t3 - 2 * t2 + t) * m0 +
      (-2 * t3 + 3 * t2) * b +
      (t3 - t2) * m1
  }
}

/** A keyframed scalar value over a shot, evaluated with `track(timeSeconds)`. */
class NumberTrack internal constructor(private val track: Track<Double>) {
  operator fun invoke(time: Double): Double =
    track.sample(time, { it.value }) { index, progress -> track.component(index, progress) { it } }
}

/**
 * A camera position in coordinates that interpolate cleanly: Web Mercator `x` and `y` in `0..1` of
 * the world, zoom, bearing, and pitch.
 */
data class CameraPoint(
  val x: Double,
  val y: Double,
  val zoom: Double,
  val bearing: Double,
  val pitch: Double,
  val focusX: Double = 0.5,
  val focusY: Double = 0.5,
  val exact: CameraPosition? = null,
) {
  fun toCameraPosition(): CameraPosition {
    val wrappedX = x - floor(x)
    val longitude = wrappedX * 360.0 - 180.0
    val latitude = atan(sinh(PI * (1.0 - 2.0 * y))) * 180.0 / PI
    return CameraPosition(
      center = Position(longitude = longitude, latitude = latitude),
      zoom = zoom,
      bearing = ((bearing % 360.0) + 360.0) % 360.0,
      pitch = pitch,
      focus =
        TransformOrigin(
          pivotFractionX = focusX.coerceIn(0.0, 1.0).toFloat(),
          pivotFractionY = focusY.coerceIn(0.0, 1.0).toFloat(),
        ),
    )
  }

  companion object {
    fun of(position: CameraPosition): CameraPoint {
      val latitude = position.center.latitude.coerceIn(-85.05, 85.05) * PI / 180.0
      return CameraPoint(
        x = (position.center.longitude + 180.0) / 360.0,
        y = (1.0 - ln(tan(latitude) + 1.0 / cos(latitude)) / PI) / 2.0,
        zoom = position.zoom,
        bearing = position.bearing,
        pitch = position.pitch,
        focusX = position.focus.pivotFractionX.toDouble(),
        focusY = position.focus.pivotFractionY.toDouble(),
        exact = position,
      )
    }
  }
}

/** A keyframed camera path unwrapped so each move takes the short way around. */
class CameraTrack internal constructor(private val track: Track<CameraPoint>) {
  /** Evaluates the camera at [time] seconds for a viewport of [size]. */
  operator fun invoke(time: Double, size: DpSize): CameraPosition =
    track.sample(time, { it.value.exact ?: it.value.toCameraPosition() }) { index, progress ->
      val to = track.keyframes[index]
      if (to.easing == Easing.Fly) {
        fly(track.keyframes[index - 1].value, to.value, progress, size).toCameraPosition()
      } else {
        CameraPoint(
            x = track.component(index, progress) { it.x },
            y = track.component(index, progress) { it.y },
            zoom = track.component(index, progress) { it.zoom },
            bearing = track.component(index, progress) { it.bearing },
            pitch = track.component(index, progress) { it.pitch },
            focusX = track.component(index, progress) { it.focusX },
            focusY = track.component(index, progress) { it.focusY },
          )
          .toCameraPosition()
      }
    }
}

/** Builds a [CameraTrack], unwrapping longitude and bearing across keyframes. */
fun cameraTrack(keyframes: List<Keyframe<CameraPosition>>): CameraTrack {
  var previous: CameraPoint? = null
  return CameraTrack(
    Track(
      keyframes
        .sortedBy { it.at }
        .map { keyframe ->
          var point = CameraPoint.of(keyframe.value)
          previous?.let { last ->
            point = point.copy(x = point.x + (last.x - point.x).roundToLong().toDouble())
            point =
              point.copy(
                bearing =
                  point.bearing + 360.0 * ((last.bearing - point.bearing) / 360.0).roundToLong(),
              )
          }
          previous = point
          Keyframe(keyframe.at, point, keyframe.easing)
        },
    ),
  )
}

/** DSL builder for a [CameraTrack]. */
class CameraTrackBuilder {
  private val keyframes = mutableListOf<Keyframe<CameraPosition>>()

  fun at(seconds: Double, camera: CameraPosition, easing: Easing = Easing.EaseInOut) {
    keyframes += Keyframe(seconds, camera, easing)
  }

  fun at(seconds: Double, cameraHash: String, easing: Easing = Easing.EaseInOut) {
    at(seconds, parseCamera(cameraHash), easing)
  }

  internal fun build(): CameraTrack = cameraTrack(keyframes)
}

fun cameraTrack(block: CameraTrackBuilder.() -> Unit): CameraTrack =
  CameraTrackBuilder().apply(block).build()

/** A stationary [CameraTrack] holding this position. */
fun CameraPosition.asTrack(): CameraTrack = cameraTrack(listOf(Keyframe(0.0, this)))

/** DSL builder for a [NumberTrack]. */
class NumberTrackBuilder {
  private val keyframes = mutableListOf<Keyframe<Double>>()

  fun at(seconds: Double, value: Double, easing: Easing = Easing.EaseInOut) {
    require(easing != Easing.Fly) { "Easing.Fly is for camera tracks only" }
    require(value.isFinite()) { "Keyframe value must be finite, got $value" }
    keyframes += Keyframe(seconds, value, easing)
  }

  internal fun build(): NumberTrack = NumberTrack(Track(keyframes))
}

fun numberTrack(block: NumberTrackBuilder.() -> Unit): NumberTrack =
  NumberTrackBuilder().apply(block).build()

fun numberTrack(
  vararg points: Pair<Double, Double>,
  easing: Easing = Easing.EaseInOut,
): NumberTrack = numberTrack {
  for ((at, value) in points) at(at, value, easing)
}

/**
 * Parses `zoom/latitude/longitude[/bearing[/pitch]]`, the MapLibre GL JS map hash format (with or
 * without a leading `#`).
 */
fun parseCamera(value: String): CameraPosition {
  val parts = value.removePrefix("#").split('/')
  require(parts.size in 3..5) {
    "Expected camera zoom/latitude/longitude[/bearing[/pitch]], got '$value'"
  }
  val numbers = parts.map { part ->
    val parsed = part.toDoubleOrNull()
    require(parsed != null && parsed.isFinite()) { "Invalid camera value '$part' in '$value'" }
    parsed
  }
  return CameraPosition(
    zoom = numbers[0],
    center = Position(latitude = numbers[1], longitude = numbers[2]),
    bearing = numbers.getOrElse(3) { 0.0 },
    pitch = numbers.getOrElse(4) { 0.0 },
  )
}

/** Parses `WIDTHxHEIGHT` in dp. */
fun parseSize(value: String): DpSize {
  val parts = value.lowercase().split('x')
  require(parts.size == 2) { "Expected size WIDTHxHEIGHT, got '$value'" }
  val (width, height) =
    parts.map { part ->
      requireNotNull(part.toIntOrNull()) { "Invalid size value '$part' in '$value'" }
    }
  require(width > 0 && height > 0) { "Size must be positive, got '$value'" }
  return DpSize(width.dp, height.dp)
}

/**
 * The point at [progress] along the van Wijk and Nuij optimal path from [from] to [to], the curve
 * MapLibre's `flyTo` follows. Bearing and pitch interpolate linearly.
 */
private fun fly(from: CameraPoint, to: CameraPoint, progress: Double, size: DpSize): CameraPoint {
  val rho = 1.42
  val rho2 = rho * rho
  val span = max(size.width.value, size.height.value) / 512.0
  val w0 = span / 2.0.pow(from.zoom)
  val w1 = span / 2.0.pow(to.zoom)
  val dx = to.x - from.x
  val dy = to.y - from.y
  val u1 = sqrt(dx * dx + dy * dy)

  val width: Double
  val along: Double
  if (u1 < 1e-12) {
    val total = abs(ln(w1 / w0)) / rho
    val direction = if (w1 < w0) -1.0 else 1.0
    width = w0 * exp(direction * rho * total * progress)
    along = progress
  } else {
    fun r(i: Int): Double {
      val wi = if (i == 0) w0 else w1
      val b =
        (w1 * w1 - w0 * w0 + (if (i == 0) 1 else -1) * rho2 * rho2 * u1 * u1) / (2 * wi * rho2 * u1)
      return ln(sqrt(b * b + 1) - b)
    }
    val r0 = r(0)
    val total = (r(1) - r0) / rho
    val s = total * progress
    width = w0 * cosh(r0) / cosh(r0 + rho * s)
    along = (w0 * (cosh(r0) * tanh(r0 + rho * s) - sinh(r0)) / rho2 / u1).coerceIn(0.0, 1.0)
  }
  return CameraPoint(
    x = from.x + dx * along,
    y = from.y + dy * along,
    zoom = from.zoom + log2(w0 / width),
    bearing = from.bearing + (to.bearing - from.bearing) * progress,
    pitch = from.pitch + (to.pitch - from.pitch) * progress,
    focusX = from.focusX + (to.focusX - from.focusX) * progress,
    focusY = from.focusY + (to.focusY - from.focusY) * progress,
  )
}
