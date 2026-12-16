package org.maplibre.compose.capture

import androidx.compose.ui.unit.DpSize
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.maplibre.compose.demoapp.Demo
import org.maplibre.compose.demoapp.DemoDestination
import org.maplibre.compose.demoapp.DemoLaunch
import org.maplibre.compose.demoapp.DemoParameter
import org.maplibre.compose.demoapp.DemoStyle
import org.maplibre.compose.demoapp.MapProjectionMode
import org.maplibre.compose.demoapp.allDemoStyles
import org.maplibre.compose.demoapp.allDemos

/** A capture script: the shots to render as video and the stills to take from them. */
data class CaptureScript(val output: Output, val shots: List<Shot>)

/** Frame size in dp, pixel [density], and frame rate. */
data class Output(val size: DpSize, val density: Float, val fps: Int)

/**
 * One continuous camera move over one demo. A shot with no duration renders only its [stills].
 *
 * @property style The base style, or null for the demo's preferred style.
 * @property projection The projection setting the demo starts from, as in the demo's settings.
 */
data class Shot(
  val name: String,
  val demo: Demo,
  val style: DemoStyle?,
  val dark: Boolean,
  val projection: MapProjectionMode,
  val duration: Double,
  val camera: Track<CameraPoint>,
  val parameters: Map<DemoParameter, Track<JsonPrimitive>>,
  val stills: List<Still>,
)

/** A full-quality image at [at] seconds into its shot, with an optional size and density. */
data class Still(val name: String, val at: Double, val size: DpSize?, val density: Float?)

/** Reads a script; see `demo-app/capture/README.md` for the format. */
fun parseCaptureScript(text: String): CaptureScript {
  val root = Json.parseToJsonElement(text).jsonObject
  root.requireKeys("description", "size", "density", "fps", "shots")
  val output =
    Output(
      size = root["size"]?.string()?.let(DemoLaunch::parseExtent) ?: DefaultSize,
      density = root["density"]?.number()?.toFloat() ?: 2f,
      fps = root["fps"]?.number()?.toInt() ?: 30,
    )
  val shots = root.getValue("shots").jsonArray.mapIndexed { index, it -> parseShot(index, it) }
  require(shots.map { it.name }.toSet().size == shots.size) { "Shot names must be unique" }
  return CaptureScript(output, shots)
}

private val DefaultSize = DemoLaunch.parseExtent("1280x720")

private fun parseShot(index: Int, element: JsonElement): Shot {
  val shot = element.jsonObject
  val name = shot["name"]?.string() ?: "shot-${index + 1}"
  return context("shot '$name'") {
    shot.requireKeys(
      "name",
      "description",
      "demo",
      "style",
      "dark",
      "projection",
      "duration",
      "camera",
      "parameters",
      "stills",
    )
    val demoId = shot["demo"]?.string() ?: NoDemo.id
    val demo = findDemo(demoId)
    val camera =
      shot["camera"]?.let { parseCamera(it) }
        ?: when (val destination = demo.destination) {
          is DemoDestination.ExactCamera -> cameraTrack(listOf(Keyframe(0.0, destination.position)))
          else -> error("Missing 'camera'; demo '$demoId' has no exact starting camera")
        }
    Shot(
      name = name,
      demo = demo,
      style = shot["style"]?.string()?.let(::findStyle),
      dark = shot["dark"]?.boolean() ?: false,
      projection = shot["projection"]?.string()?.let(::findProjection) ?: MapProjectionMode.Globe,
      duration = shot["duration"]?.number() ?: 0.0,
      camera = camera,
      parameters =
        shot["parameters"]?.jsonObject.orEmpty().entries.associate { (key, value) ->
          findParameter(demo, key) to parseParameterTrack(key, value)
        },
      stills = shot["stills"]?.jsonArray.orEmpty().map { parseStill(name, it) },
    )
  }
}

/** The base style alone, without a demo's layers. */
object NoDemo : Demo {
  override val name = "None"
  override val description = "The base style without a demo's layers."
  override val destination = DemoDestination.None
}

fun findDemo(id: String): Demo =
  requireNotNull((allDemos + NoDemo).firstOrNull { it.id == id }) {
    "Unknown demo '$id'; demos: ${(allDemos + NoDemo).joinToString { it.id }}"
  }

/** A style by display name, or by the name before its provider, such as `Liberty`. */
fun findStyle(name: String): DemoStyle =
  requireNotNull(
    allDemoStyles.firstOrNull { it.displayName.equals(name, ignoreCase = true) }
      ?: allDemoStyles.singleOrNull {
        it.displayName.substringBefore(" (").equals(name, ignoreCase = true)
      },
  ) {
    "Unknown or ambiguous style '$name'; styles: ${allDemoStyles.joinToString { it.displayName }}"
  }

fun findProjection(name: String): MapProjectionMode =
  requireNotNull(
    MapProjectionMode.entries.firstOrNull { it.name.equals(name, ignoreCase = true) },
  ) {
    "Unknown projection '$name'; projections: ${MapProjectionMode.entries.joinToString { it.name }}"
  }

fun findParameter(demo: Demo, name: String): DemoParameter =
  requireNotNull(demo.parameters.firstOrNull { it.name == name }) {
    val known = demo.parameters.joinToString { it.name }.ifEmpty { "none" }
    "Demo '${demo.id}' has no parameter '$name'; parameters: $known"
  }

private fun parseCamera(element: JsonElement): Track<CameraPoint> =
  if (element is JsonPrimitive) {
    cameraTrack(listOf(Keyframe(0.0, DemoLaunch.parseCamera(element.content))))
  } else {
    cameraTrack(
      element.jsonArray.map { item ->
        val keyframe = item.jsonObject
        keyframe.requireKeys("at", "camera", "easing")
        Keyframe(
          at = requireNotNull(keyframe["at"]?.number()) { "Camera keyframe needs 'at'" },
          value =
            DemoLaunch.parseCamera(
              requireNotNull(keyframe["camera"]?.string()) { "Camera keyframe needs 'camera'" },
            ),
          easing = keyframe["easing"]?.string()?.let(Easing::parse) ?: Easing.EaseInOut,
        )
      },
    )
  }

private fun parseParameterTrack(name: String, element: JsonElement): Track<JsonPrimitive> =
  context("parameter '$name'") {
    if (element is JsonPrimitive) {
      Track(listOf(Keyframe(0.0, element)))
    } else {
      Track(
        element.jsonArray.map { item ->
          val keyframe = item.jsonObject
          keyframe.requireKeys("at", "value", "easing")
          val easing = keyframe["easing"]?.string()?.let(Easing::parse) ?: Easing.EaseInOut
          require(easing != Easing.Fly) { "'fly' easing is for the camera only" }
          Keyframe(
            at = requireNotNull(keyframe["at"]?.number()) { "Keyframe needs 'at'" },
            value = requireNotNull(keyframe["value"]?.jsonPrimitive) { "Keyframe needs 'value'" },
            easing = easing,
          )
        },
      )
    }
  }

private fun parseStill(shot: String, element: JsonElement): Still {
  val still = element.jsonObject
  still.requireKeys("name", "at", "size", "density")
  val at = requireNotNull(still["at"]?.number()) { "Still needs 'at'" }
  return Still(
    name = still["name"]?.string() ?: "$shot-${at}s",
    at = at,
    size = still["size"]?.string()?.let(DemoLaunch::parseExtent),
    density = still["density"]?.number()?.toFloat(),
  )
}

private fun JsonObject.requireKeys(vararg known: String) {
  val unknown = keys - known.toSet()
  require(unknown.isEmpty()) {
    "Unknown key ${unknown.joinToString { "'$it'" }}; expected ${known.joinToString { "'$it'" }}"
  }
}

private fun JsonElement.string(): String =
  jsonPrimitive.takeIf { it.isString }?.content
    ?: throw IllegalArgumentException("Expected a string")

private fun JsonElement.number(): Double =
  requireNotNull(jsonPrimitive.takeUnless { it.isString }?.doubleOrNull) { "Expected a number" }

private fun JsonElement.boolean(): Boolean =
  requireNotNull(jsonPrimitive.booleanOrNull) { "Expected true or false" }

private fun JsonObject?.orEmpty(): Map<String, JsonElement> = this ?: emptyMap()

private fun JsonArray?.orEmpty(): List<JsonElement> = this ?: emptyList()

private inline fun <T> context(label: String, block: () -> T): T =
  try {
    block()
  } catch (error: IllegalArgumentException) {
    throw IllegalArgumentException("In $label: ${error.message}", error)
  } catch (error: IllegalStateException) {
    throw IllegalArgumentException("In $label: ${error.message}", error)
  }
