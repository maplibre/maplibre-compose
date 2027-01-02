package org.maplibre.compose.demoapp.demos.imageeffects

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.maplibre.compose.MaplibreComposable
import org.maplibre.compose.layer.Layer
import org.maplibre.compose.layer.LayerProperties

// The image-process plugin (org.maplibre.image-process, registered by ExtraPlugins) reads three
// members that the typed layer builders don't cover, so this demo declares them on the generic
// Layer: a layer's destination target, an image-process layer's source target, and its operations.
// Offscreen targets themselves are declared at the style root; see ImageEffectsStyle.

/** Draws this layer into the offscreen [target] instead of onto the map. */
internal fun LayerProperties.drawInto(target: String) {
  root("org.maplibre.mlnrs:destination-target", JsonPrimitive(target))
}

/** Names the vector tile layer that a generic [Layer] reads from its source. */
internal fun LayerProperties.sourceLayer(name: String) {
  root("source-layer", JsonPrimitive(name))
}

/** Hides the layer below [zoom]. */
internal fun LayerProperties.minZoom(zoom: Number) {
  root("minzoom", JsonPrimitive(zoom))
}

/**
 * An `org.maplibre.mlnrs.plugin.image-process` layer: it reads [sourceTarget], or starts from a
 * gradient when [sourceTarget] is null, runs [operations] on the image in order, and draws the
 * result onto the map in its place, or into [destinationTarget].
 */
@Composable
@MaplibreComposable
internal fun ImageEffectLayer(
  id: String,
  sourceTarget: String? = null,
  destinationTarget: String? = null,
  minZoom: Number? = null,
  operations: ImageOperations.() -> Unit,
) {
  val ops = ImageOperations().apply(operations).build()
  Layer(id = id, type = "org.maplibre.mlnrs.plugin.image-process") {
    if (sourceTarget != null)
      root("org.maplibre.mlnrs.plugin:source-target", JsonPrimitive(sourceTarget))
    if (destinationTarget != null) drawInto(destinationTarget)
    if (minZoom != null) minZoom(minZoom)
    root("org.maplibre.mlnrs.plugin:operations", ops)
  }
}

/**
 * Builds the `org.maplibre.mlnrs.plugin:operations` list of an image-process layer. Sizes and
 * offsets are in logical pixels; coverage and factors are in 0–1. Parameters that take a
 * [JsonElement] accept a MapLibre expression such as [zoomCurve].
 */
internal class ImageOperations {
  private val operations = mutableListOf<JsonObject>()

  private fun add(type: String, params: JsonObjectBuilder.() -> Unit = {}) {
    operations += buildJsonObject {
      put("type", type)
      params()
    }
  }

  fun build(): JsonArray = JsonArray(operations.toList())

  /** Gaussian blur with standard deviation [size]. */
  fun blur(size: Number) = blur(JsonPrimitive(size))

  fun blur(size: JsonElement) = add("blur") { put("size", size) }

  /** Grows shapes by [size]. */
  fun dilate(size: Number) = dilate(JsonPrimitive(size))

  fun dilate(size: JsonElement) = add("dilate") { put("size", size) }

  /** Shrinks shapes by [size]. */
  fun erode(size: JsonElement) = add("erode") { put("size", size) }

  /** Keeps the coverage beyond a blur of [size]: a highlight along inner edges. */
  fun highPass(size: JsonElement) = add("high-pass") { put("size", size) }

  /** A 3×3, 5×5, or 7×7 row-major convolution. */
  fun convolve(kernel: List<Number>) =
    add("convolve") { putJsonArray("kernel") { kernel.forEach { add(JsonPrimitive(it)) } } }

  /** Shifts the image by an `[x, y]` offset. */
  fun offset(translate: JsonElement) = add("offset") { put("translate", translate) }

  /** Replaces each pixel's coverage with its brightness. */
  fun luminance() = add("luminance")

  /** Inverts coverage. */
  fun invert() = add("invert")

  /** Makes coverage fully opaque at or above [cutoff] and transparent below it. */
  fun threshold(cutoff: Number) = add("threshold") { put("cutoff", cutoff) }

  /** Tints the covered area [color]. */
  fun color(color: Color) = add("color") { put("color", color.css()) }

  /** Scales coverage by [value]. */
  fun opacity(value: Number) = opacity(JsonPrimitive(value))

  fun opacity(value: JsonElement) = add("opacity") { put("value", value) }

  /** Maps coverage to color through [stops] of `coverage to color`. */
  fun ramp(vararg stops: Pair<Number, Color>) =
    add("ramp") {
      putJsonArray("stops") {
        stops.forEach { (at, color) ->
          add(
            buildJsonArray {
              add(JsonPrimitive(at))
              add(JsonPrimitive(color.css()))
            },
          )
        }
      }
    }

  /**
   * Starts from a linear gradient across the viewport at [angle] degrees, or over [length] logical
   * pixels. A very long gradient is a flat field for noise to perturb.
   */
  fun linearGradient(angle: Number? = null, length: Number? = null) =
    add("gradient") {
      put("kind", "linear")
      if (angle != null) put("angle", angle)
      if (length != null) put("length", length)
    }

  /** Starts from a radial gradient out from the viewport's center. */
  fun radialGradient() = add("gradient") { put("kind", "radial") }

  /** Turns coverage into [count] stripes of relative [width]. */
  fun bands(count: Int, width: Number) =
    add("bands") {
      put("count", count)
      put("width", width)
    }

  /**
   * Perturbs coverage by up to [amount] with noise of feature [size]. [anchor] is `adaptive` to
   * move with the map or `viewport` to stay fixed on screen.
   */
  fun noise(size: Number, amount: Number, anchor: String = "adaptive") =
    add("noise") {
      put("size", size)
      put("amount", amount)
      put("anchor", anchor)
    }

  /** Combines with another [target]'s coverage, for example `subtract` or `multiply`. */
  fun combine(target: String, mode: String) =
    add("combine") {
      put("target", target)
      put("mode", mode)
    }
}

/** `["interpolate", ["linear"], ["zoom"], ...]` over `zoom to value` [stops]. */
internal fun zoomCurve(vararg stops: Pair<Number, Number>): JsonArray =
  curve("zoom", stops.map { (at, value) -> at to JsonPrimitive(value) })

/** `["interpolate", ["linear"], ["pitch"], ...]` over `pitch to value` [stops]. */
internal fun pitchCurve(vararg stops: Pair<Number, Number>): JsonArray =
  curve("pitch", stops.map { (at, value) -> at to JsonPrimitive(value) })

/** `["interpolate", ["linear"], [input], ...]` with expression outputs. */
internal fun curve(input: String, stops: List<Pair<Number, JsonElement>>): JsonArray =
  buildJsonArray {
    add(JsonPrimitive("interpolate"))
    add(buildJsonArray { add(JsonPrimitive("linear")) })
    add(buildJsonArray { add(JsonPrimitive(input)) })
    stops.forEach { (at, value) ->
      add(JsonPrimitive(at))
      add(value)
    }
  }

/** `["literal", [x, y]]`, an offset that an expression can return. */
internal fun vector(x: Number, y: Number): JsonArray = buildJsonArray {
  add(JsonPrimitive("literal"))
  add(
    buildJsonArray {
      add(JsonPrimitive(x))
      add(JsonPrimitive(y))
    },
  )
}

/** `["*", factor, expression]`. */
internal fun times(factor: Number, expression: JsonElement): JsonArray = buildJsonArray {
  add(JsonPrimitive("*"))
  add(JsonPrimitive(factor))
  add(expression)
}

private fun Color.css(): String =
  "rgba(${(red * 255).roundToInt()}, ${(green * 255).roundToInt()}, " +
    "${(blue * 255).roundToInt()}, $alpha)"
