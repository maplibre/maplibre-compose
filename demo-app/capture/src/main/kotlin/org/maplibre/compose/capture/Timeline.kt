package org.maplibre.compose.capture

import androidx.compose.ui.unit.DpSize
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.cosh
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sinh
import kotlin.math.sqrt
import kotlin.math.tan
import kotlin.math.tanh
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.spatialk.geojson.Position

/** How a value moves from the previous keyframe to the keyframe that names the easing. */
enum class Easing(val scriptName: String) {
  Linear("linear"),
  EaseIn("ease-in"),
  EaseOut("ease-out"),
  EaseInOut("ease-in-out"),

  /**
   * A curve through the neighboring keyframes, so the value passes this keyframe without stopping.
   */
  Smooth("smooth"),

  /** Camera only: zooms out and back in along the shortest visual path, like `flyTo`. */
  Fly("fly");

  /** Maps linear progress in 0..1 to eased progress. [Smooth] and [Fly] ease in and out. */
  fun progress(t: Double): Double =
    when (this) {
      Linear,
      Smooth -> t
      EaseIn -> t * t * t
      EaseOut -> 1 - (1 - t).pow(3)
      EaseInOut,
      Fly -> if (t < 0.5) 4 * t * t * t else 1 - (-2 * t + 2).pow(3) / 2
    }

  companion object {
    fun parse(name: String): Easing =
      requireNotNull(entries.firstOrNull { it.scriptName == name }) {
        "Unknown easing '$name'; easings: ${entries.joinToString { it.scriptName }}"
      }
  }
}

/** A value at a time in seconds from the start of the shot, reached with [easing]. */
data class Keyframe<T>(val at: Double, val value: T, val easing: Easing = Easing.EaseInOut)

/** Values that change over a shot. A track with one keyframe holds that value. */
class Track<T>(keyframes: List<Keyframe<T>>) {
  val keyframes = keyframes.sortedBy { it.at }

  init {
    require(this.keyframes.isNotEmpty()) { "A track needs at least one keyframe" }
  }

  /** The keyframe pair around [time], and the eased progress between them. */
  internal inline fun <R> sample(
    time: Double,
    hold: (Keyframe<T>) -> R,
    between: (index: Int, progress: Double) -> R,
  ): R {
    val next = keyframes.indexOfFirst { it.at > time }
    if (next == 0) return hold(keyframes.first())
    if (next < 0) return hold(keyframes.last())
    val from = keyframes[next - 1]
    val to = keyframes[next]
    val linear = ((time - from.at) / (to.at - from.at)).coerceIn(0.0, 1.0)
    return between(next, to.easing.progress(linear))
  }

  /** The value of the last keyframe at or before [time]. */
  fun step(time: Double): T = keyframes.lastOrNull { it.at <= time }?.value ?: keyframes[0].value
}

fun Track<Double>.interpolate(time: Double): Double =
  sample(time, { it.value }) { index, progress -> component(index, progress) { it } }

/**
 * Interpolates one component between keyframes `index - 1` and `index`. A [Easing.Smooth] segment
 * follows a cubic Hermite curve with tangents from the neighboring keyframes.
 */
private fun <T> Track<T>.component(
  index: Int,
  progress: Double,
  value: (T) -> Double,
): Double {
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

/**
 * A camera position as numbers that interpolate well: Web Mercator `x` and `y` in 0..1 of the
 * world, zoom, bearing, and pitch. Construct with [cameraTrack], which unwraps longitude and
 * bearing so that each move takes the short way around.
 */
data class CameraPoint(
  val x: Double,
  val y: Double,
  val zoom: Double,
  val bearing: Double,
  val pitch: Double,
) {
  fun toCameraPosition(): CameraPosition {
    val wrappedX = x - kotlin.math.floor(x)
    val longitude = wrappedX * 360 - 180
    val latitude = atan(sinh(PI * (1 - 2 * y))) * 180 / PI
    return CameraPosition(
      center = Position(longitude = longitude, latitude = latitude),
      zoom = zoom,
      bearing = ((bearing % 360) + 360) % 360,
      pitch = pitch,
    )
  }

  companion object {
    fun of(position: CameraPosition): CameraPoint {
      val latitude = position.center.latitude.coerceIn(-85.05, 85.05) * PI / 180
      return CameraPoint(
        x = (position.center.longitude + 180) / 360,
        y = (1 - ln(tan(latitude) + 1 / kotlin.math.cos(latitude)) / PI) / 2,
        zoom = position.zoom,
        bearing = position.bearing,
        pitch = position.pitch,
      )
    }
  }
}

/** A [Track] of camera points from [keyframes], unwrapped so each move takes the short way. */
fun cameraTrack(keyframes: List<Keyframe<CameraPosition>>): Track<CameraPoint> {
  var previous: CameraPoint? = null
  return Track(
    keyframes
      .sortedBy { it.at }
      .map { keyframe ->
        var point = CameraPoint.of(keyframe.value)
        previous?.let { last ->
          point = point.copy(x = point.x + Math.round(last.x - point.x).toDouble())
          point =
            point.copy(
              bearing = point.bearing + 360.0 * Math.round((last.bearing - point.bearing) / 360),
            )
        }
        previous = point
        Keyframe(keyframe.at, point, keyframe.easing)
      },
  )
}

/** The camera at [time] for a map of [size]; [size] sets how far a [Easing.Fly] move zooms out. */
fun Track<CameraPoint>.camera(time: Double, size: DpSize): CameraPosition =
  sample(time, { it.value.toCameraPosition() }) { index, progress ->
    val to = keyframes[index]
    if (to.easing == Easing.Fly) {
      fly(keyframes[index - 1].value, to.value, progress, size).toCameraPosition()
    } else {
      CameraPoint(
          x = component(index, progress) { it.x },
          y = component(index, progress) { it.y },
          zoom = component(index, progress) { it.zoom },
          bearing = component(index, progress) { it.bearing },
          pitch = component(index, progress) { it.pitch },
        )
        .toCameraPosition()
    }
  }

/**
 * The point at [progress] along the van Wijk and Nuij optimal path from [from] to [to], the curve
 * MapLibre's `flyTo` follows. Bearing and pitch interpolate linearly.
 */
private fun fly(from: CameraPoint, to: CameraPoint, progress: Double, size: DpSize): CameraPoint {
  val rho = 1.42
  val rho2 = rho * rho
  // Visible span in world units at each end: the larger viewport side over a 512 dp world tile.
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
  )
}
