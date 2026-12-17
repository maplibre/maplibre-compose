@file:OptIn(org.maplibre.compose.ExperimentalMaplibreComposeApi::class)

package org.maplibre.compose.capture

import java.nio.file.Path
import java.util.concurrent.Executors
import kotlin.io.path.Path
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.system.exitProcess
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.maplibre.compose.capture.plugin.DemoMapPlugin
import org.maplibre.compose.capture.shots.allReels
import org.maplibre.compose.expression.value.ProjectionType
import org.maplibre.compose.extraplugins.ExtraPlugins
import org.maplibre.compose.location.LocationPuckPlugin
import org.maplibre.compose.map.createMapRuntime
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.style.Projection
import org.maplibre.compose.style.StyleOptions

private const val Usage =
  """Usage:
  capture --list
  capture REEL_OR_SHOT [--shot NAME]... [--preview] [--stills-only | --no-stills]
                       [--size WxH] [--fps N] [--density N] [--out DIR]
  capture --style URL_OR_FILE --camera ZOOM/LAT/LON[/BEARING[/PITCH]]
          [--projection globe|flat|style] [--size WxH] [--density N]
          [--transparent] [--out FILE.png]

The first form lists the Kotlin reels and shots in tools/capture.
The second renders a reel or single shot to MP4 and PNG stills.
The third renders one still of any MapLibre style URL, local JSON file, or named preset.
See tools/capture/README.md for details."""

internal sealed interface Command {
  data object Help : Command

  data object ListCatalog : Command

  data class RenderReel(
    val reel: Reel,
    val selectedShots: List<Shot>,
    val output: OutputSpec,
    val selection: RenderSelection,
    val preview: Boolean,
    val directory: Path,
  ) : Command

  data class RenderStyleStill(
    val shot: Shot,
    val output: OutputSpec,
    val file: Path,
  ) : Command
}

internal val StylePresets: Map<String, BaseStyle> =
  linkedMapOf(
    "liberty" to BaseStyle.Uri("https://tiles.openfreemap.org/styles/liberty"),
    "bright" to BaseStyle.Uri("https://tiles.openfreemap.org/styles/bright"),
    "positron" to BaseStyle.Uri("https://tiles.openfreemap.org/styles/positron"),
    "dark-matter" to BaseStyle.Uri("https://tiles.openfreemap.org/styles/dark"),
    "fiord" to BaseStyle.Uri("https://tiles.openfreemap.org/styles/fiord"),
    "americana" to BaseStyle.Uri("https://americanamap.org/style.json"),
    "gouache" to BaseStyle.Uri("https://code.sargunv.dev/gouache/style.json"),
  )

fun main(args: Array<String>) {
  val exit =
    try {
      val reels = allReels()
      when (val command = parseCommand(args.toList(), reels)) {
        Command.Help -> {
          println(Usage)
          0
        }
        Command.ListCatalog -> {
          printCatalog(reels)
          0
        }
        is Command.RenderReel -> {
          runWithRuntime { runtime ->
            val renderer =
              CaptureRenderer(
                runtime,
                command.output,
                command.directory,
                fastEncode = command.preview,
              )
            val clips =
              command.selectedShots.mapNotNull { shot ->
                renderer.render(shot, command.selection)?.let { video ->
                  VideoClip(video, shot.duration, shot.transition)
                }
              }
            if (clips.size > 1 && command.selectedShots.size == command.reel.shots.size) {
              val joined = command.directory.resolve("${command.reel.name}.mp4")
              joinVideos(
                clips,
                joined,
                fps = command.output.fps,
                fast = command.preview,
                crf = command.output.crf,
              )
              println("Wrote ${joined.normalize()}")
            }
          }
          0
        }
        is Command.RenderStyleStill -> {
          runWithRuntime { runtime ->
            CaptureRenderer(runtime, command.output, command.file.toAbsolutePath().parent)
              .renderStill(command.shot, time = 0.0, file = command.file)
          }
          0
        }
      }
    } catch (error: IllegalArgumentException) {
      System.err.println("capture: ${error.message}")
      2
    } catch (error: Throwable) {
      System.err.println("capture: ${error.message ?: error::class.simpleName}")
      error.printStackTrace(System.err)
      1
    }
  exitProcess(exit)
}

private fun runWithRuntime(block: suspend (org.maplibre.compose.map.MapRuntime) -> Unit) {
  val executor = Executors.newSingleThreadExecutor { runnable ->
    Thread(runnable, "capture-main").apply { isDaemon = true }
  }
  val dispatcher = executor.asCoroutineDispatcher()
  try {
    runBlocking(dispatcher) {
      val runtime = createMapRuntime {
        mainDispatcher = dispatcher
        plugins += ExtraPlugins
        plugins += LocationPuckPlugin
        plugins += DemoMapPlugin
      }
      // Let MapRuntime's main-thread guard record the dispatcher thread before any state writes.
      yield()
      try {
        block(runtime)
      } finally {
        runtime.close()
        runtime.awaitClosed()
      }
    }
  } finally {
    executor.shutdownNow()
  }
}

private fun printCatalog(reels: List<Reel>) {
  for (reel in reels) {
    val suffix = if (reel.description.isNotBlank()) " — ${reel.description}" else ""
    println("${reel.name}$suffix")
    for (shot in reel.shots) {
      val shotSuffix = if (shot.description.isNotBlank()) " — ${shot.description}" else ""
      println("  ${shot.name}$shotSuffix")
    }
  }
}

internal fun parseCommand(args: List<String>, reels: List<Reel>): Command {
  if (args.isEmpty()) return Command.Help
  val arguments = Arguments(args)
  if (arguments.flag("help")) return Command.Help
  if (arguments.flag("list")) {
    require(arguments.positional.isEmpty() && arguments.optionNames == setOf("list")) {
      "--list cannot be combined with other options"
    }
    return Command.ListCatalog
  }

  val styleArg = arguments.value("style")
  return if (styleArg != null) parseStyleStill(arguments, styleArg) else parseReel(arguments, reels)
}

private fun parseReel(arguments: Arguments, reels: List<Reel>): Command.RenderReel {
  val styleOnly = arguments.optionNames intersect StyleOnlyOptions
  require(styleOnly.isEmpty()) {
    "Option ${styleOnly.joinToString { "--$it" }} requires --style"
  }
  require(!(arguments.flag("stills-only") && arguments.flag("no-stills"))) {
    "--stills-only and --no-stills cannot be used together"
  }
  val target =
    requireNotNull(arguments.positional.singleOrNull()) {
      "Expected one reel or shot name, or --style URL_OR_FILE"
    }

  val matchedReel = reels.firstOrNull { it.name == target }
  val (reel, defaultShots) =
    if (matchedReel != null) {
      matchedReel to matchedReel.shots
    } else {
      val owner = reels.firstOrNull { r -> r.shots.any { it.name == target } }
      requireNotNull(owner) {
        val knownReels = reels.joinToString { it.name }
        val knownShots = reels.flatMap { it.shots }.joinToString { it.name }
        "Unknown reel or shot '$target'; reels: $knownReels; shots: $knownShots"
      }
      require(arguments.values("shot").isEmpty()) {
        "Cannot combine --shot with a single shot target '$target'"
      }
      owner to listOf(owner.shots.first { it.name == target })
    }

  val requestedShots = arguments.values("shot")
  val selectedShots =
    if (requestedShots.isEmpty()) {
      defaultShots
    } else {
      val knownNames = reel.shots.map { it.name }.toSet()
      val unknown = requestedShots.filterNot { it in knownNames }
      require(unknown.isEmpty()) {
        "Unknown shot ${unknown.joinToString()}; shots in '${reel.name}': ${knownNames.joinToString()}"
      }
      reel.shots.filter { it.name in requestedShots }
    }

  val preview = arguments.flag("preview")
  val output =
    OutputSpec(
      size = arguments.value("size")?.let(::parseSize) ?: reel.output.size,
      density =
        arguments.value("density")?.let(::parsePositiveFloat)
          ?: if (preview) 1f else reel.output.density,
      fps =
        arguments.value("fps")?.let(::parsePositiveInt)
          ?: if (preview) minOf(reel.output.fps, 15) else reel.output.fps,
      crf = reel.output.crf,
    )
  val selection =
    RenderSelection(video = !arguments.flag("stills-only"), stills = !arguments.flag("no-stills"))
  val directory =
    arguments.value("out")?.let(::Path)
      ?: Path("build", "capture", target + if (preview) "-preview" else "")

  return Command.RenderReel(
    reel = reel,
    selectedShots = selectedShots,
    output = output,
    selection = selection,
    preview = preview,
    directory = directory,
  )
}

private fun parseStyleStill(arguments: Arguments, styleArg: String): Command.RenderStyleStill {
  require(arguments.positional.isEmpty()) {
    "Unexpected argument ${arguments.positional.joinToString()} with --style"
  }
  val reelOnly = arguments.optionNames intersect ReelOnlyOptions
  require(reelOnly.isEmpty()) {
    "Option ${reelOnly.joinToString { "--$it" }} is only for reels and shots, not --style"
  }
  val cameraArg =
    requireNotNull(arguments.value("camera")) {
      "--style requires --camera ZOOM/LAT/LON[/BEARING[/PITCH]]"
    }
  val baseStyle = resolveBaseStyle(styleArg)
  val projection = parseProjection(arguments.value("projection") ?: "style")
  val transparent = arguments.flag("transparent")
  val output =
    OutputSpec(
      size = arguments.value("size")?.let(::parseSize) ?: OutputSpec().size,
      density = arguments.value("density")?.let(::parsePositiveFloat) ?: OutputSpec().density,
      fps = OutputSpec().fps,
    )
  val file = arguments.value("out")?.let(::Path) ?: Path("build", "capture", "still.png")
  val shot =
    Shot(
      name = "still",
      baseStyle = baseStyle,
      camera = parseCamera(cameraArg).asTrack(),
      transparent = transparent,
      styleOptions = { StyleOptions { this.projection = projection } },
    )
  return Command.RenderStyleStill(shot = shot, output = output, file = file)
}

internal fun resolveBaseStyle(value: String): BaseStyle {
  StylePresets[value.lowercase()]?.let {
    return it
  }
  if (value.startsWith("http://") || value.startsWith("https://") || value.startsWith("file://")) {
    return BaseStyle.Uri(value)
  }
  val path = Path(value)
  if (path.isRegularFile()) return BaseStyle.Json(path.readText())
  throw IllegalArgumentException(
    "Unknown style '$value': expected a URL, a local JSON file, or one of: " +
      StylePresets.keys.joinToString(),
  )
}

internal fun parseProjection(value: String): Projection? =
  when (value.lowercase()) {
    "globe" -> Projection(ProjectionType.Globe)
    "flat",
    "mercator" -> Projection(ProjectionType.Mercator)
    "style" -> null
    else ->
      throw IllegalArgumentException("Unknown projection '$value'; expected globe, flat, or style")
  }

private fun parsePositiveFloat(value: String): Float {
  val parsed = value.toFloatOrNull()
  require(parsed != null && parsed.isFinite() && parsed > 0f) {
    "Expected a positive number, got '$value'"
  }
  return parsed
}

private fun parsePositiveInt(value: String): Int {
  val parsed = value.toIntOrNull()
  require(parsed != null && parsed > 0) { "Expected a positive integer, got '$value'" }
  return parsed
}

private val ReelOnlyOptions = setOf("shot", "preview", "stills-only", "no-stills", "fps")
private val StyleOnlyOptions = setOf("camera", "projection", "transparent")

/** Strict parser for `--flag`, `--name value`, `--name=value`, and positional arguments. */
internal class Arguments(arguments: List<String>) {
  val positional = mutableListOf<String>()
  private val options = mutableListOf<Pair<String, String?>>()

  val optionNames: Set<String>
    get() = options.mapTo(linkedSetOf()) { it.first }

  init {
    val iterator = arguments.listIterator()
    while (iterator.hasNext()) {
      val argument = iterator.next()
      if (argument == "-h") {
        options += "help" to null
        continue
      }
      if (!argument.startsWith("--")) {
        positional += argument
        continue
      }
      val hasEquals = '=' in argument
      val name = argument.removePrefix("--").substringBefore('=')
      require(name in Flags || name in Values) { "Unknown option --$name\n\n$Usage" }
      if (name in Flags) {
        require(!hasEquals) { "--$name is a flag and does not take a value" }
        options += name to null
      } else {
        val value =
          if (hasEquals) {
            argument.substringAfter('=').also {
              require(it.isNotEmpty()) { "--$name needs a value" }
            }
          } else {
            require(iterator.hasNext()) { "--$name needs a value" }
            iterator.next()
          }
        options += name to value
      }
    }
  }

  fun flag(name: String): Boolean = options.any { it.first == name }

  fun value(name: String): String? = values(name).lastOrNull()

  fun values(name: String): List<String> =
    options.filter { it.first == name }.mapNotNull { it.second }

  companion object {
    val Flags = setOf("help", "list", "preview", "stills-only", "no-stills", "transparent")
    val Values = setOf("shot", "size", "fps", "density", "out", "style", "camera", "projection")
  }
}
