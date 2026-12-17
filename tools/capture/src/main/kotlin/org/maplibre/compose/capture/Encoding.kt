package org.maplibre.compose.capture

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Path
import java.util.Locale
import kotlin.io.path.absolutePathString
import kotlin.io.path.deleteIfExists
import kotlin.io.path.writeBytes
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.DurationUnit
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image

/** Writes this image to [file] as a PNG. */
fun ImageBitmap.writePng(file: Path) {
  val data =
    Image.makeFromBitmap(asSkiaBitmap()).use { it.encodeToData(EncodedImageFormat.PNG) }
      ?: error("Could not encode $file")
  file.writeBytes(data.bytes)
}

/**
 * Encodes frames into an H.264 MP4 at [file] through `ffmpeg`, which must be on the `PATH`.
 *
 * Call [finish] after writing every frame to finalize the container and verify `ffmpeg`'s exit
 * code. Closing without [finish] aborts `ffmpeg` and deletes any partial output file so an upstream
 * failure is never masked by an encoder error.
 */
class VideoEncoder(
  private val file: Path,
  private val fps: Int,
  private val fast: Boolean = false,
  private val crf: Int = 12,
) : AutoCloseable {
  private var process: Process? = null
  private var input: OutputStream? = null
  private var finished = false
  private var width = 0
  private var height = 0
  private lateinit var pixels: IntArray
  private lateinit var bytes: ByteBuffer

  fun write(frame: ImageBitmap) {
    val stream = input ?: start(frame.width, frame.height)
    check(frame.width == width && frame.height == height) {
      "Frame size ${frame.width}x${frame.height} differs from the video's ${width}x$height"
    }
    frame.readPixels(pixels)
    // Little-endian 0xAARRGGBB ints are the bytes B, G, R, A: ffmpeg's bgra.
    bytes.clear()
    bytes.asIntBuffer().put(pixels)
    stream.write(bytes.array())
  }

  /** Closes stdin, waits for `ffmpeg` to finish, and checks its exit code. */
  fun finish() {
    if (finished) return
    finished = true
    input?.close()
    val exit = process?.waitFor() ?: return
    if (exit != 0) {
      file.deleteIfExists()
      error("ffmpeg exited with $exit while writing $file")
    }
  }

  /** Stops `ffmpeg` and removes any incomplete output file. */
  fun abort() {
    if (finished) return
    finished = true
    try {
      input?.close()
    } catch (_: Throwable) {}
    process?.let { proc ->
      proc.destroyForcibly()
      try {
        proc.waitFor()
      } catch (_: Throwable) {}
    }
    try {
      file.deleteIfExists()
    } catch (_: Throwable) {}
  }

  override fun close() {
    if (!finished) abort()
  }

  private fun start(width: Int, height: Int): OutputStream {
    this.width = width
    this.height = height
    pixels = IntArray(width * height)
    bytes = ByteBuffer.allocate(width * height * 4).order(ByteOrder.LITTLE_ENDIAN)
    val started =
      ProcessBuilder(
          listOf(
            "ffmpeg",
            "-hide_banner",
            "-loglevel",
            "error",
            "-y",
            "-f",
            "rawvideo",
            "-pix_fmt",
            "bgra",
            "-s",
            "${width}x$height",
            "-r",
            "$fps",
            "-i",
            "-",
            // Even dimensions for 4:2:0 chroma and explicit BT.709 matrix so HD players match RGB.
            "-vf",
            "crop=trunc(iw/2)*2:trunc(ih/2)*2,scale=out_color_matrix=bt709",
          ) + h264Bt709Args(fast = fast, crf = crf) + listOf(file.absolutePathString()),
        )
        .redirectOutput(ProcessBuilder.Redirect.INHERIT)
        .redirectError(ProcessBuilder.Redirect.INHERIT)
        .start()
    process = started
    return started.outputStream.buffered(1 shl 20).also { input = it }
  }
}

/** One rendered video segment with its [duration] and incoming [transition]. */
data class VideoClip(val file: Path, val duration: Duration, val transition: Transition)

/**
 * Joins [clips] into [file], applying any [Transition.Dissolve] transitions through `ffmpeg`'s
 * `xfade` filter. When every transition is [Transition.Cut], clips are stream-copied without
 * re-encoding.
 */
fun joinVideos(
  clips: List<VideoClip>,
  file: Path,
  fps: Int,
  fast: Boolean = false,
  crf: Int = 12,
) {
  require(clips.isNotEmpty()) { "Need at least one video clip to join" }
  if (clips.drop(1).all { it.transition is Transition.Cut }) {
    concatenateVideos(clips.map { it.file }, file)
    return
  }

  val command = mutableListOf("ffmpeg", "-hide_banner", "-loglevel", "error", "-y")
  for (clip in clips) {
    command += listOf("-i", clip.file.absolutePathString())
  }

  val filters = mutableListOf<String>()
  for (i in clips.indices) {
    filters += "[$i:v]fps=$fps,format=yuv420p,settb=AVTB[v$i]"
  }

  fun clipFrames(duration: Duration): Int =
    (duration.toDouble(DurationUnit.SECONDS) * fps).roundToInt().coerceAtLeast(1)

  var accumulatedFrames = clipFrames(clips.first().duration)
  var prevClipFrames = accumulatedFrames
  var previousLabel = "v0"
  for (i in 1 until clips.size) {
    val clip = clips[i]
    val nextFrames = clipFrames(clip.duration)
    val outLabel = if (i == clips.lastIndex) "vout" else "m$i"
    when (val t = clip.transition) {
      Transition.Cut -> {
        filters += "[$previousLabel][v$i]concat=n=2:v=1:a=0[$outLabel]"
        accumulatedFrames += nextFrames
      }
      is Transition.Dissolve -> {
        val overlapFrames = clipFrames(t.duration)
        require(overlapFrames < prevClipFrames && overlapFrames < nextFrames) {
          "Dissolve (${overlapFrames}f) must be shorter than adjacent clips " +
            "(${prevClipFrames}f and ${nextFrames}f) before ${clip.file.fileName}"
        }
        val offsetFrames = accumulatedFrames - overlapFrames
        filters +=
          String.format(
            Locale.US,
            "[%s][v%d]xfade=transition=fade:duration=%.6f:offset=%.6f[%s]",
            previousLabel,
            i,
            overlapFrames.toDouble() / fps,
            offsetFrames.toDouble() / fps,
            outLabel,
          )
        accumulatedFrames = offsetFrames + nextFrames
      }
    }
    prevClipFrames = nextFrames
    previousLabel = outLabel
  }

  val finalLabel = "vbt709"
  filters +=
    "[$previousLabel]setparams=color_primaries=bt709:color_trc=bt709:colorspace=bt709[$finalLabel]"

  command += listOf("-filter_complex", filters.joinToString(";"), "-map", "[$finalLabel]")
  command += h264Bt709Args(fast = fast, crf = crf)
  command += file.absolutePathString()

  val exit = ProcessBuilder(command).inheritIO().start().waitFor()
  if (exit != 0) {
    file.deleteIfExists()
    error("ffmpeg exited with $exit while joining $file")
  }
}

private fun h264Bt709Args(fast: Boolean, crf: Int): List<String> {
  val preset = if (fast) "veryfast" else "slow"
  val effectiveCrf = if (fast) maxOf(crf, 20) else crf
  return listOf(
    "-c:v",
    "libx264",
    "-preset",
    preset,
    "-crf",
    "$effectiveCrf",
    "-pix_fmt",
    "yuv420p",
    "-colorspace",
    "bt709",
    "-color_primaries",
    "bt709",
    "-color_trc",
    "bt709",
    "-movflags",
    "+faststart",
  )
}

/** Joins [videos] without re-encoding into [file]; they must share size and frame rate. */
fun concatenateVideos(videos: List<Path>, file: Path) {
  val list = kotlin.io.path.createTempFile("capture-concat-", ".txt")
  try {
    list
      .toFile()
      .writeText(
        videos.joinToString("\n") { "file '${it.absolutePathString().replace("'", "'\\''")}'" },
      )
    val exit =
      ProcessBuilder(
          "ffmpeg",
          "-hide_banner",
          "-loglevel",
          "error",
          "-y",
          "-f",
          "concat",
          "-safe",
          "0",
          "-i",
          list.absolutePathString(),
          "-c",
          "copy",
          "-movflags",
          "+faststart",
          file.absolutePathString(),
        )
        .inheritIO()
        .start()
        .waitFor()
    if (exit != 0) {
      file.deleteIfExists()
      error("ffmpeg exited with $exit while writing $file")
    }
  } finally {
    list.deleteIfExists()
  }
}
