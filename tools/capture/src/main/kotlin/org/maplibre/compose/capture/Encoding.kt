package org.maplibre.compose.capture

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Path
import kotlin.io.path.absolutePathString
import kotlin.io.path.deleteIfExists
import kotlin.io.path.writeBytes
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
    val preset = if (fast) "veryfast" else "slow"
    val crf = if (fast) "20" else "12"
    val started =
      ProcessBuilder(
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
          // 4:2:0 chroma needs even dimensions.
          "-vf",
          "crop=trunc(iw/2)*2:trunc(ih/2)*2",
          "-c:v",
          "libx264",
          "-preset",
          preset,
          "-crf",
          crf,
          "-pix_fmt",
          "yuv420p",
          "-movflags",
          "+faststart",
          file.absolutePathString(),
        )
        .redirectOutput(ProcessBuilder.Redirect.INHERIT)
        .redirectError(ProcessBuilder.Redirect.INHERIT)
        .start()
    process = started
    return started.outputStream.buffered(1 shl 20).also { input = it }
  }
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
