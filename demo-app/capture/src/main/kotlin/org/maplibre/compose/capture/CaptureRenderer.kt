package org.maplibre.compose.capture

import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composition
import androidx.compose.runtime.Recomposer
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import java.nio.file.Path
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.io.path.createDirectories
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.TimeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import org.maplibre.compose.demoapp.DemoParameter
import org.maplibre.compose.demoapp.DemoStyle
import org.maplibre.compose.demoapp.Protomaps
import org.maplibre.compose.map.MapRuntime
import org.maplibre.compose.map.MapSnapshotter
import org.maplibre.compose.style.StyleOptions
import org.maplibre.compose.style.TransitionOptions

/** What a render writes for each shot. */
data class RenderSelection(val video: Boolean = true, val stills: Boolean = true)

/** Renders shots with [runtime] into [directory]. Call from the runtime's main thread. */
class CaptureRenderer(
  private val runtime: MapRuntime,
  private val output: Output,
  private val directory: Path,
) {
  /** Renders [shot]'s video and stills, returning the video file if it rendered one. */
  suspend fun render(shot: Shot, selection: RenderSelection = RenderSelection()): Path? {
    directory.createDirectories()
    val scene = ShotScene(shot)
    try {
      shot.demo.prepareCapture()
      val video =
        if (selection.video && shot.duration > 0) {
          renderVideo(scene, directory.resolve("${shot.name}.mp4"))
        } else null
      if (selection.stills) {
        for (still in shot.stills) {
          val image =
            scene.capture(
              still.at,
              still.size ?: output.size,
              still.density ?: output.density,
            )
          val file = directory.resolve("${still.name}.png")
          image.writePng(file)
          println("Wrote ${file.normalize()} (${image.width}x${image.height})")
        }
      }
      return video
    } finally {
      scene.close()
    }
  }

  /** Renders one still of [shot] at [time] seconds to [file]. */
  suspend fun renderStill(shot: Shot, time: Double, file: Path) {
    file.toAbsolutePath().parent.createDirectories()
    val scene = ShotScene(shot)
    try {
      shot.demo.prepareCapture()
      val image = scene.capture(time, output.size, output.density)
      image.writePng(file)
      println("Wrote ${file.normalize()} (${image.width}x${image.height})")
    } finally {
      scene.close()
    }
  }

  private suspend fun renderVideo(scene: ShotScene, file: Path): Path {
    val frameCount = (scene.shot.duration * output.fps).roundToInt().coerceAtLeast(1)
    val started = TimeSource.Monotonic.markNow()
    var lastReport = started
    // Encoding overlaps the next capture: the main thread renders while ffmpeg reads pixels.
    coroutineScope {
      val frames = Channel<ImageBitmap>(capacity = 2)
      val encoder =
        launch(Dispatchers.IO) {
          VideoEncoder(file, output.fps).use { encoder ->
            for (frame in frames) encoder.write(frame)
          }
        }
      try {
        for (index in 0 until frameCount) {
          frames.send(scene.capture(index.toDouble() / output.fps, output.size, output.density))
          if (lastReport.elapsedNow().inWholeSeconds >= 5 || index == frameCount - 1) {
            lastReport = TimeSource.Monotonic.markNow()
            val perFrame = started.elapsedNow() / (index + 1)
            println(
              "${scene.shot.name}: frame ${index + 1}/$frameCount, " +
                "${perFrame.inWholeMilliseconds} ms per frame",
            )
          }
        }
      } finally {
        frames.close()
      }
      encoder.join()
    }
    println("Wrote ${file.normalize()} in ${started.elapsedNow().formatSeconds()}")
    return file
  }

  /** A shot's snapshotter and its demo's state over time; [close] restores the demo's state. */
  private inner class ShotScene(val shot: Shot) : AutoCloseable {
    private val demo = shot.demo
    private val saved = demo.parameters.map { it.save() }
    private val applyParameters = parameterAppliers(shot)

    init {
      // The starting style can depend on parameters, such as the terrain demo's basemap.
      applyParameters.forEach { it(0.0) }
    }

    private val baseOptions = StyleOptions {
      projection = shot.projection.projection
      // A transition would blend between frames by wall-clock time instead of script time.
      transition = TransitionOptions(duration = Duration.ZERO)
    }
    private var style: DemoStyle = currentStyle()
    private val snapshotter: MapSnapshotter =
      runtime.createSnapshotter(style.base, styleOptions()) { demo.MapContent(style) }

    private fun currentStyle(): DemoStyle =
      shot.style
        ?: if (shot.dark) demo.preferredDarkStyle ?: Protomaps.Dark
        else demo.preferredLightStyle ?: Protomaps.Light

    private fun styleOptions(): StyleOptions = evaluateComposable {
      demo.styleOptions(baseOptions, style)
    }

    suspend fun capture(time: Double, size: DpSize, density: Float): ImageBitmap {
      applyParameters.forEach { it(time) }
      style = currentStyle()
      val mutableStyle = checkNotNull(snapshotter.style.asMutable)
      if (mutableStyle.baseStyle != style.base) mutableStyle.baseStyle = style.base
      mutableStyle.styleOptions = styleOptions()
      val camera = shot.camera.camera(time, size)
      return snapshotter.capture(size) {
        cameraPosition = camera
        this.density = Density(density)
      }
    }

    override fun close() {
      snapshotter.close()
      saved.forEach { it() }
    }
  }
}

/** Sets each scripted parameter for a time, and drives the demo's clock if the script doesn't. */
private fun parameterAppliers(shot: Shot): List<(Double) -> Unit> {
  val scripted =
    shot.parameters.map { (parameter, track) ->
      when (parameter) {
        is DemoParameter.Number -> {
          val numbers =
            Track(
              track.keyframes.map { keyframe ->
                val number =
                  requireNotNull(keyframe.value.takeUnless { it.isString }?.doubleOrNull) {
                    "Parameter '${parameter.name}' takes numbers, not ${keyframe.value}"
                  }
                Keyframe(keyframe.at, number, keyframe.easing)
              },
            )
          val apply: (Double) -> Unit = { time ->
            parameter.value = numbers.interpolate(time).toFloat()
          }
          apply
        }
        is DemoParameter.Toggle -> {
          track.keyframes.forEach { it.value.requireBoolean(parameter.name) }
          val apply: (Double) -> Unit = { time ->
            parameter.value = track.step(time).requireBoolean(parameter.name)
          }
          apply
        }
        is DemoParameter.Choice<*> -> {
          // Validate every option before rendering, then restore the current one.
          val current = parameter.value
          track.keyframes.forEach { parameter.value = it.value.content }
          parameter.value = current
          val apply: (Double) -> Unit = { time -> parameter.value = track.step(time).content }
          apply
        }
      }
    }
  val clock =
    shot.demo.parameters.filterIsInstance<DemoParameter.Number>().firstOrNull {
      it.name == DemoParameter.TimeName && it !in shot.parameters
    }
  return if (clock == null) scripted
  else scripted + { time: Double -> clock.value = time.toFloat() }
}

private fun JsonPrimitive.requireBoolean(name: String): Boolean =
  requireNotNull(takeUnless { it.isString }?.booleanOrNull) {
    "Parameter '$name' takes true or false, not $this"
  }

/** Returns a function that restores this parameter's current value. */
private fun DemoParameter.save(): () -> Unit =
  when (this) {
    is DemoParameter.Number -> value.let { saved -> { value = saved } }
    is DemoParameter.Toggle -> value.let { saved -> { value = saved } }
    is DemoParameter.Choice<*> -> value.let { saved -> { value = saved } }
  }

/**
 * Runs a composable function outside any UI to read its result, for demo hooks such as
 * [org.maplibre.compose.demoapp.Demo.styleOptions] that compute a value with `remember`.
 */
private fun <T> evaluateComposable(content: @Composable () -> T): T {
  var result: Result<T>? = null
  val recomposer = Recomposer(EmptyCoroutineContext)
  val composition = Composition(NoNodeApplier, recomposer)
  try {
    composition.setContent { result = Result.success(content()) }
  } finally {
    composition.dispose()
    recomposer.cancel()
  }
  return checkNotNull(result) { "The composable did not run" }.getOrThrow()
}

private object NoNodeApplier : AbstractApplier<Unit>(Unit) {
  override fun insertTopDown(index: Int, instance: Unit) {}

  override fun insertBottomUp(index: Int, instance: Unit) {}

  override fun remove(index: Int, count: Int) {}

  override fun move(from: Int, to: Int, count: Int) {}

  override fun onClear() {}
}

private fun Duration.formatSeconds(): String = "${(inWholeMilliseconds / 100) / 10.0} s"
