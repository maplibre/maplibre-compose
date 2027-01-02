package org.maplibre.compose.map

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.maplibre.compose.map.internal.BridgeMapFixture
import org.maplibre.compose.map.internal.EngineRuntimeOptions
import org.maplibre.compose.map.internal.FfiTestPlatform
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.testing.runMapTest

/** Native static destruction runs after JVM shutdown, so only a child process tests its exit. */
class NativeProcessExitTest {
  @Test
  fun exits_after_compose_runtime_cleanup() {

    val output = Files.createTempFile("maplibre-compose-exit-", ".log")
    val java = if (System.getProperty("os.name").startsWith("Windows")) "java.exe" else "java"
    val process =
      ProcessBuilder(
          Path.of(System.getProperty("java.home"), "bin", java).toString(),
          "--enable-native-access=ALL-UNNAMED",
          "-cp",
          checkNotNull(System.getProperty("org.maplibre.compose.test.classpath")),
          NativeProcessExitProbe::class.java.name,
        )
        .redirectErrorStream(true)
        .redirectOutput(output.toFile())
        .start()
    try {
      val exited = process.waitFor(30, TimeUnit.SECONDS)
      val log = Files.readString(output)
      assertTrue(exited, "JVM hung during native shutdown:\n$log")
      assertTrue(
        log.lineSequence().any { it == ReadyToExit },
        "Child exited with ${process.exitValue()} before finishing cleanup:\n$log",
      )
      assertEquals(0, process.exitValue(), log)
    } finally {
      if (process.isAlive) {
        process.destroyForcibly()
        check(process.waitFor(10, TimeUnit.SECONDS)) { "Could not stop child ${process.pid()}" }
      }
      Files.deleteIfExists(output)
    }
  }
}

internal object NativeProcessExitProbe {
  @JvmStatic
  fun main(args: Array<String>) {
    runMapTest {
      val cache = FfiTestPlatform.createCacheFile()
      val runtime = createEngineMapRuntime(EngineRuntimeOptions(cacheFile = cache))
      try {
        val snapshotter = runtime.createSnapshotter(BaseStyle.Empty)
        try {
          snapshotter.capture(DpSize(64.dp, 64.dp))
        } finally {
          snapshotter.close()
          snapshotter.awaitClosed()
        }
      } finally {
        runtime.close()
        runtime.awaitClosed()
        FfiTestPlatform.deleteCacheFile(cache)
      }
      if (System.getProperty("os.name").startsWith("Windows")) {
        // Exercise the worker-scoped Direct3D window as well as native runtime shutdown. The
        // fixture closes the map and render bridge; the shared consumer window stays alive.
        BridgeMapFixture.create().use { fixture ->
          fixture.loadStyle(BaseStyle.Empty)
          fixture.awaitRendered()
        }
      }
    }
    println(ReadyToExit)
    exitProcess(0)
  }
}

private const val ReadyToExit = "Runtime cleanup finished; requesting JVM exit"
