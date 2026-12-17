package org.maplibre.compose.capture

import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.DurationUnit
import kotlin.time.TimeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import org.jetbrains.skia.Image as SkiaImage
import org.jetbrains.skia.Surface
import org.maplibre.compose.map.MapRuntime
import org.maplibre.compose.style.StyleOptions
import org.maplibre.compose.style.TransitionOptions

/** What a render writes for each shot. */
data class RenderSelection(val video: Boolean = true, val stills: Boolean = true)

/** Renders shots with [runtime] into [directory]. Call from [runtime]'s main dispatcher. */
class CaptureRenderer(
  private val runtime: MapRuntime,
  private val output: OutputSpec,
  private val directory: Path,
  private val fastEncode: Boolean = false,
) {
  /** Renders [shot]'s video and stills, returning the video path if it rendered one. */
  suspend fun render(shot: Shot, selection: RenderSelection = RenderSelection()): Path? {
    directory.createDirectories()
    return withSnapshotter(shot) { capture ->
      val video =
        if (selection.video && shot.duration > Duration.ZERO) {
          renderVideo(shot, capture, directory.resolve("${shot.name}.mp4"))
        } else null
      if (selection.stills) {
        for (still in shot.stills) {
          val image = capture(still.at, still.size ?: output.size, still.density ?: output.density)
          val file = directory.resolve("${still.name}.png")
          image.writePng(file)
          println("Wrote ${file.normalize()} (${image.width}x${image.height})")
        }
      }
      video
    }
  }

  /** Renders one still of [shot] at [time] seconds to [file]. */
  suspend fun renderStill(shot: Shot, time: Double, file: Path) {
    file.toAbsolutePath().parent.createDirectories()
    withSnapshotter(shot) { capture ->
      val image = capture(time, output.size, output.density)
      image.writePng(file)
      println("Wrote ${file.normalize()} (${image.width}x${image.height})")
    }
  }

  private suspend fun <T> withSnapshotter(
    shot: Shot,
    block:
      suspend (capture: suspend (time: Double, size: DpSize, density: Float) -> ImageBitmap) -> T,
  ): T {
    shot.prepare()
    val resolvedBaseStyle = shot.prepareStyle?.invoke() ?: shot.baseStyle
    val currentTime = mutableDoubleStateOf(0.0)
    val snapshotter =
      runtime.createSnapshotter(
        baseStyle = resolvedBaseStyle,
        styleOptions = captureStyleOptions(shot, 0.0),
      ) {
        shot.content(currentTime.doubleValue)
      }
    try {
      return block { time, size, density ->
        currentTime.doubleValue = time
        Snapshot.sendApplyNotifications()
        checkNotNull(snapshotter.style.asMutable).styleOptions = captureStyleOptions(shot, time)
        val camera = shot.camera(time, size)
        val captured =
          snapshotter.capture(size) {
            cameraPosition = camera
            this.density = Density(density)
            transparent = shot.transparent
          }
        val overlay = shot.overlay ?: return@block captured
        Surface.makeRasterN32Premul(captured.width, captured.height).use { surface ->
          SkiaImage.makeFromBitmap(captured.asSkiaBitmap()).use { skiaImage ->
            surface.canvas.drawImage(skiaImage, 0f, 0f)
          }
          overlay(surface.canvas, captured.width, captured.height, density, time)
          surface.makeImageSnapshot().use { it.toComposeImageBitmap() }
        }
      }
    } finally {
      snapshotter.close()
      snapshotter.awaitClosed()
    }
  }

  private suspend fun renderVideo(
    shot: Shot,
    capture: suspend (time: Double, size: DpSize, density: Float) -> ImageBitmap,
    file: Path,
  ): Path {
    val durationSeconds = shot.duration.toDouble(DurationUnit.SECONDS)
    val frameCount = (durationSeconds * output.fps).roundToInt().coerceAtLeast(1)
    val started = TimeSource.Monotonic.markNow()
    var lastReport = started
    // Encoding overlaps the next capture: the main thread renders while ffmpeg reads pixels.
    coroutineScope {
      val frames = Channel<ImageBitmap>(capacity = 2)
      val encoder = VideoEncoder(file, output.fps, fast = fastEncode, crf = output.crf)
      val encoderJob =
        launch(Dispatchers.IO) {
          encoder.use {
            for (frame in frames) it.write(frame)
            it.finish()
          }
        }
      try {
        for (index in 0 until frameCount) {
          frames.send(capture(index.toDouble() / output.fps, output.size, output.density))
          if (lastReport.elapsedNow().inWholeSeconds >= 5 || index == frameCount - 1) {
            lastReport = TimeSource.Monotonic.markNow()
            val perFrame = started.elapsedNow() / (index + 1)
            println(
              "${shot.name}: frame ${index + 1}/$frameCount, " +
                "${perFrame.inWholeMilliseconds} ms per frame",
            )
          }
        }
        frames.close()
        encoderJob.join()
      } catch (error: Throwable) {
        frames.cancel()
        encoder.abort()
        encoderJob.cancel()
        throw error
      }
    }
    println("Wrote ${file.normalize()} in ${started.elapsedNow().formatSeconds()}")
    return file
  }
}

private fun captureStyleOptions(shot: Shot, time: Double): StyleOptions =
  StyleOptions(shot.styleOptions(time)) {
    // Wall-clock transitions would blend between frames instead of following script time.
    transition = TransitionOptions(duration = Duration.ZERO)
  }

private fun Duration.formatSeconds(): String = "${(inWholeMilliseconds / 100) / 10.0} s"
