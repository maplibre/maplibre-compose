package org.maplibre.compose.capture

import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.readText
import kotlin.system.exitProcess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.demoapp.DemoLaunch
import org.maplibre.compose.demoapp.demoMapRuntime

private const val Usage =
  """Usage:
  capture SCRIPT.json [--shot NAME]... [--preview] [--stills-only | --no-stills]
                      [--fps N] [--density N] [--out DIR]
  capture --demo ID [--camera ZOOM/LAT/LON[/BEARING[/PITCH]]] [--size WxH] [--density N]
          [--style NAME] [--dark] [--projection globe|flat|style]
          [--parameter NAME=VALUE]... [--at SECONDS] [--out FILE.png]

The first form renders a script's shots to MP4 and its stills to PNG. The second renders one
still of a demo. demo-app/capture/README.md describes the script format."""

fun main(args: Array<String>) {
  val exit =
    try {
      val arguments = Arguments(args.toList())
      if (arguments.flag("help") || args.isEmpty()) {
        println(Usage)
        0
      } else {
        runBlocking(Dispatchers.Main) { run(arguments) }
        0
      }
    } catch (error: IllegalArgumentException) {
      System.err.println("capture: ${error.message}")
      2
    }
  // The map runtime keeps non-daemon threads alive.
  exitProcess(exit)
}

private suspend fun run(arguments: Arguments) {
  val runtime = demoMapRuntime()
  if (arguments.value("demo") != null) renderDemoStill(arguments, runtime)
  else renderScript(arguments, runtime)
}

private suspend fun renderScript(
  arguments: Arguments,
  runtime: org.maplibre.compose.map.MapRuntime,
) {
  val scriptFile =
    Path(requireNotNull(arguments.positional.singleOrNull()) { "Expected one script" })
  val script = parseCaptureScript(scriptFile.readText())
  val preview = arguments.flag("preview")
  val output =
    script.output.copy(
      fps =
        arguments.value("fps")?.toInt()
          ?: if (preview) minOf(script.output.fps, 15) else script.output.fps,
      density = arguments.value("density")?.toFloat() ?: if (preview) 1f else script.output.density,
    )
  val selected = arguments.values("shot")
  val unknown = selected - script.shots.map { it.name }.toSet()
  require(unknown.isEmpty()) {
    "Unknown shot ${unknown.joinToString()}; shots: ${script.shots.joinToString { it.name }}"
  }
  val shots = if (selected.isEmpty()) script.shots else script.shots.filter { it.name in selected }
  val selection =
    RenderSelection(video = !arguments.flag("stills-only"), stills = !arguments.flag("no-stills"))
  val directory =
    arguments.value("out")?.let(::Path)
      ?: Path("build", "capture", scriptFile.nameWithoutExtension + if (preview) "-preview" else "")
  val renderer = CaptureRenderer(runtime, output, directory)
  val videos = shots.mapNotNull { renderer.render(it, selection) }
  if (videos.size > 1 && shots.size == script.shots.size) {
    val joined = directory.resolve("${scriptFile.nameWithoutExtension}.mp4")
    concatenateVideos(videos, joined)
    println("Wrote ${joined.normalize()}")
  }
}

private suspend fun renderDemoStill(
  arguments: Arguments,
  runtime: org.maplibre.compose.map.MapRuntime,
) {
  val demo = findDemo(arguments.value("demo")!!)
  val shot =
    Shot(
      name = demo.id,
      demo = demo,
      style = arguments.value("style")?.let(::findStyle),
      dark = arguments.flag("dark"),
      projection =
        arguments.value("projection")?.let(::findProjection)
          ?: org.maplibre.compose.demoapp.MapProjectionMode.Globe,
      duration = 0.0,
      camera =
        cameraTrack(
          listOf(
            Keyframe(
              0.0,
              arguments.value("camera")?.let(DemoLaunch::parseCamera)
                ?: (demo.destination as? org.maplibre.compose.demoapp.DemoDestination.ExactCamera)
                  ?.position
                ?: throw IllegalArgumentException(
                  "Demo '${demo.id}' has no exact starting camera; pass --camera",
                ),
            ),
          ),
        ),
      parameters =
        arguments.values("parameter").associate { assignment ->
          val name = assignment.substringBefore('=')
          val value = assignment.substringAfter('=', missingDelimiterValue = "")
          require(value.isNotEmpty()) { "Expected --parameter NAME=VALUE, got '$assignment'" }
          findParameter(demo, name) to Track(listOf(Keyframe(0.0, scalar(value))))
        },
      stills = emptyList(),
    )
  val output =
    Output(
      size =
        arguments.value("size")?.let(DemoLaunch::parseExtent) ?: DemoLaunch.parseExtent("1280x800"),
      density = arguments.value("density")?.toFloat() ?: 2f,
      fps = 30,
    )
  val file = arguments.value("out")?.let(::Path) ?: Path("build", "capture", "${demo.id}.png")
  CaptureRenderer(runtime, output, file.toAbsolutePath().parent)
    .renderStill(shot, arguments.value("at")?.toDouble() ?: 0.0, file)
}

/** A command-line value as a JSON number or boolean when it reads as one, else a string. */
private fun scalar(value: String): JsonPrimitive =
  value.toDoubleOrNull()?.let(::JsonPrimitive)
    ?: value.toBooleanStrictOrNull()?.let(::JsonPrimitive)
    ?: JsonPrimitive(value)

/** `--name value`, `--name=value`, and `--flag` options, and positional arguments. */
private class Arguments(arguments: List<String>) {
  val positional = mutableListOf<String>()
  private val options = mutableListOf<Pair<String, String?>>()

  init {
    val iterator = arguments.listIterator()
    while (iterator.hasNext()) {
      val argument = iterator.next()
      if (!argument.startsWith("--")) {
        positional += argument
        continue
      }
      val name = argument.removePrefix("--").substringBefore('=')
      require(name in Flags || name in Values) { "Unknown option --$name\n\n$Usage" }
      val inline = argument.substringAfter('=', missingDelimiterValue = "").ifEmpty { null }
      val value =
        when {
          inline != null -> inline
          name in Flags -> null
          iterator.hasNext() -> iterator.next()
          else -> throw IllegalArgumentException("--$name needs a value")
        }
      options += name to value
    }
  }

  fun flag(name: String): Boolean = options.any { it.first == name }

  fun value(name: String): String? = values(name).lastOrNull()

  fun values(name: String): List<String> =
    options.filter { it.first == name }.mapNotNull { it.second }

  companion object {
    val Flags = setOf("help", "preview", "stills-only", "no-stills", "dark")
    val Values =
      setOf(
        "shot",
        "fps",
        "density",
        "out",
        "demo",
        "camera",
        "size",
        "style",
        "projection",
        "parameter",
        "at",
      )
  }
}
