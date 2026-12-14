package org.maplibre.compose.benchmark

import kotlin.concurrent.Volatile
import kotlin.time.TimeSource
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

/** Engine statistics from one render event. */
@Serializable
data class FrameSample(
  @SerialName("encoding_ms") val encodingMs: Double? = null,
  @SerialName("rendering_ms") val renderingMs: Double? = null,
  @SerialName("draw_calls") val drawCalls: Long? = null,
  @SerialName("mode") val mode: String? = null,
  @SerialName("frame_count") val frameCount: Long? = null,
  @SerialName("elapsed_ms") val elapsedMs: Double? = null,
)

/** Integrity report for the batched [FrameSample] lines. */
@Serializable
data class FrameStats(
  @SerialName("frames") val frames: Int,
  @SerialName("duration_ms") val durationMs: Double,
)

/**
 * Collects engine statistics from the render events a driver [record]s between [start] and [stop].
 * Counts completed map draws, independently of UI frame callbacks. Engine timing fields are
 * unavailable on the browser.
 */
class BenchmarkFrameRecorder(private val timeSource: TimeSource = TimeSource.Monotonic) {
  private var samples: Channel<FrameSample>? = null
  private var start = timeSource.markNow()
  private var durationMillis: Long? = null
  @Volatile private var endedElapsedMs: Double? = null
  internal var lastStats: FrameStats? = null
    private set

  fun start(durationMillis: Long? = null) {
    check(samples == null) { "Frame recorder is already running" }
    samples = Channel(Channel.UNLIMITED)
    this.durationMillis = durationMillis
    endedElapsedMs = null
    start = timeSource.markNow()
  }

  fun record(sample: FrameSample) {
    if (endedElapsedMs != null) return
    val elapsed = start.elapsedNow().inWholeNanoseconds / 1e6
    if (durationMillis?.let { elapsed >= it } != true)
      samples?.trySend(sample.copy(elapsedMs = elapsed))
  }

  /** Freezes the measurement window before post-workload CPU sampling or cleanup runs. */
  fun end() {
    if (samples == null || endedElapsedMs != null) return
    endedElapsedMs = start.elapsedNow().inWholeNanoseconds / 1e6
  }

  /** Stops collection and prints the frame statistics. Does nothing when never started. */
  fun stop(): FrameStats? {
    val samples = samples ?: return null
    val elapsed = endedElapsedMs ?: (start.elapsedNow().inWholeNanoseconds / 1e6)
    this.samples = null
    endedElapsedMs = null
    val frames = buildList {
      while (true) add(samples.tryReceive().getOrNull() ?: break)
    }
    val durationMs = durationMillis?.let { minOf(elapsed, it.toDouble()) } ?: elapsed
    val stats = FrameStats(frames.size, durationMs)
    lastStats = stats
    println("MAP_BENCHMARK FRAMESTATS " + BenchmarkJson.encodeToString(stats))
    // Batches stay below logcat's per-entry limit without overflowing its message queue, and
    // below the 1 KiB writes in which iOS forwards stdout, where another thread's log line could
    // otherwise land mid-batch.
    frames.chunked(6).forEach { batch ->
      println("MAP_BENCHMARK FRAMETIMES " + BenchmarkJson.encodeToString(batch))
    }
    return stats
  }
}
