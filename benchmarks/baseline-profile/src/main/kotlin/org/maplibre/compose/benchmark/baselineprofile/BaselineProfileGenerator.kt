package org.maplibre.compose.benchmark.baselineprofile

import android.content.ComponentName
import android.content.Intent
import android.os.SystemClock
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Generates the Android ART baseline profile for `:lib:maplibre-compose` (and the
 * `maplibre-native-ffi` bindings it calls) by driving offline benchmark workloads and map gestures
 * against `:demo-app:android`'s unminified release build.
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {
  @get:Rule val rule = BaselineProfileRule()

  @Test
  fun layersAndReconciliation() =
    collectBenchmark(
      """{"workload":"layers","scene":"points-1000","layers":8,"implementation":"compose-declarative","durationMs":3000}""",
    )

  @Test
  fun styleOverlayAndQueries() =
    collectBenchmark(
      """{"workload":"style-overlay","scene":"points-100","layers":120,"rateHz":0.5,"implementation":"compose-declarative","durationMs":3000}""",
    )

  @Test
  fun sparsePaintAndRecompose() =
    collectBenchmark(
      """{"workload":"sparse-paint","scene":"points-1000","layers":64,"rateHz":15,"implementation":"compose-declarative","durationMs":3000}""",
    )

  @Test
  fun sourceReplacement() =
    collectBenchmark(
      """{"workload":"source","scene":"route-2000","rateHz":2,"implementation":"compose-declarative","durationMs":3000}""",
    )

  @Test
  fun imagePreparation() =
    collectBenchmark(
      """{"workload":"image-preparation","scene":"points-100","rateHz":2,"implementation":"compose-imperative","durationMs":3000}""",
    )

  @Test
  fun cameraAndOverlays() =
    collectBenchmark(
      """{"workload":"overlays","scene":"basemap-sf","implementation":"compose-imperative","durationMs":3000}""",
    )

  @Test
  fun mapReturnLifecycle() =
    collectBenchmark(
      """{"workload":"map-return","scene":"points-1000","layers":32,"imageCount":16,"rateHz":1,"implementation":"compose-declarative","durationMs":3000}""",
    )

  @Test
  fun gesturesAndTextureMode() =
    rule.collect(
      packageName = PackageName,
      maxIterations = MaxIterations,
      stableIterations = StableIterations,
      includeInStartupProfile = false,
    ) {
      launchBenchmark(
        """{"workload":"idle","scene":"points-1000","surface":"texture","implementation":"compose-declarative","durationMs":5000}""",
      )
      waitForLogMarker("MAP_BENCHMARK STARTUP", timeoutMs = 45_000L)

      val w = device.displayWidth
      val h = device.displayHeight
      val cx = w / 2
      val cy = h / 2

      // Pan drag and fling across the map surface.
      device.swipe(cx, cy, cx - w / 4, cy - h / 6, 20)
      device.swipe(cx - w / 6, cy, cx + w / 4, cy + h / 6, 8)
      // Single tap and double-tap zoom.
      device.click(cx, cy)
      SystemClock.sleep(200)
      device.click(cx, cy)
      SystemClock.sleep(80)
      device.click(cx, cy)
      // Pinch zoom open and closed on the map container.
      device.wait(Until.findObject(By.pkg(PackageName)), 5_000L)?.let { root ->
        root.pinchOpen(0.3f)
        root.pinchClose(0.3f)
      }

      waitForLogMarker("MAP_BENCHMARK DONE", timeoutMs = 60_000L)
    }

  private fun collectBenchmark(configJson: String) =
    rule.collect(
      packageName = PackageName,
      maxIterations = MaxIterations,
      stableIterations = StableIterations,
      includeInStartupProfile = false,
    ) {
      launchBenchmark(configJson)
      waitForLogMarker("MAP_BENCHMARK DONE", timeoutMs = 90_000L)
    }

  private fun MacrobenchmarkScope.launchBenchmark(configJson: String) {
    device.executeShellCommand("rm -f $BenchmarkLogPath")
    val intent =
      Intent().apply {
        component = ComponentName(PackageName, ActivityName)
        putExtra("benchmark", configJson)
      }
    startActivityAndWait(intent)
  }

  private fun MacrobenchmarkScope.waitForLogMarker(marker: String, timeoutMs: Long) {
    val deadline = SystemClock.uptimeMillis() + timeoutMs
    var lastLog = ""
    while (SystemClock.uptimeMillis() < deadline) {
      lastLog = device.executeShellCommand("cat $BenchmarkLogPath 2>/dev/null || true")
      val errorLine = lastLog.lineSequence().firstOrNull { it.contains("MAP_BENCHMARK ERROR") }
      check(errorLine == null) { "Benchmark failed: $errorLine\n$lastLog" }
      if (lastLog.contains(marker)) return
      SystemClock.sleep(250)
    }
    error("Timed out waiting for $marker after ${timeoutMs}ms. Log:\n$lastLog")
  }

  companion object {
    private const val PackageName = "org.maplibre.compose.demoapp"
    private const val ActivityName = "org.maplibre.compose.demoapp.MainActivity"
    private const val BenchmarkLogPath = "/sdcard/Android/data/$PackageName/files/benchmark.log"
    private const val StableIterations = 2
    private const val MaxIterations = 5
  }
}
