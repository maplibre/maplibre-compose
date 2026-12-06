package org.maplibre.compose.map.internal

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import java.awt.EventQueue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.swing.Swing
import org.maplibre.compose.map.DefaultMapRuntime
import org.maplibre.compose.map.MapRuntimeOptions
import org.maplibre.compose.map.internal.desktop.skiko.HostOperatingSystem
import org.maplibre.compose.map.resetForTest

@OptIn(ExperimentalTestApi::class)
internal actual fun runFfiComposeUiTest(block: suspend ComposeUiTest.() -> Unit) =
  // Dumps just under the one-minute `runTest` timeout, which reports only its own cancellation
  // machinery, so a hang is attributed to a stack trace.
  withHangWatchdog(dumpAfter = 50.seconds, haltAfter = 2.minutes) {
    var failure: Throwable? = null
    try {
      runComposeUiTest { block() }
    } catch (error: Throwable) {
      failure = error
      throw error
    } finally {
      DefaultMapRuntime.resetForTest(failure)
    }
  }

@OptIn(ExperimentalTestApi::class)
internal actual fun runPlainComposeUiTest(block: suspend ComposeUiTest.() -> Unit) {
  runComposeUiTest { block() }
}

@OptIn(ExperimentalTestApi::class)
internal actual fun ComposeUiTest.setFfiTestMapContent(
  runtimeOptions: MapRuntimeOptions,
  presentationCount: Int,
  content: @Composable () -> Unit,
) {
  DefaultMapRuntime.configure(from = runtimeOptions) {
    mainDispatcher = Dispatchers.Swing.immediate
  }
  val preparedFactory = CurrentRuntimeTestMapHostFactory.prepare(presentationCount)
  try {
    setContent {
      CompositionLocalProvider(
        LocalMapHostFactory provides preparedFactory,
        content = content,
      )
    }
    preparedFactory.requireConsumed()
  } catch (error: Throwable) {
    preparedFactory.closePendingDriver()
    throw error
  }
}

/** Creates a production bridge for the backend this Desktop test process renders with. */
private class CurrentRuntimeTestMapHostFactory
private constructor(private val preparedDrivers: ArrayDeque<FfiTestRenderDriver>) : MapHostFactory {
  private val initialDriverCount = preparedDrivers.size
  override val bridges: List<RenderBackendPair> =
    listOf(
      when (val backend = FfiTestPlatform.renderBackend) {
        MapRenderBackend.Metal -> RenderBackendPair(backend, ComposeRenderBackend.Metal)
        MapRenderBackend.Vulkan,
        MapRenderBackend.OpenGl -> RenderBackendPair(backend, composeBackend())
      },
    )

  override val description: String = "production ${bridges.single()} test bridge"

  override fun create(backends: RenderBackendPair): MapHostResult {
    val driver =
      preparedDrivers.removeFirstOrNull()
        ?: return MapHostResult.Failed(
          "The Desktop test used more presentation hosts than it prepared",
        )
    return MapHostResult.Created(driver)
  }

  fun closePendingDriver() {
    preparedDrivers.forEach(FfiTestRenderDriver::close)
    preparedDrivers.clear()
  }

  fun requireConsumed() {
    if (preparedDrivers.size < initialDriverCount) return
    closePendingDriver()
    error("The test content did not create a Desktop map host during initial composition")
  }

  private fun composeBackend(): ComposeRenderBackend =
    when (HostOperatingSystem.current()) {
      HostOperatingSystem.Macos -> ComposeRenderBackend.Metal
      HostOperatingSystem.Windows -> ComposeRenderBackend.Direct3D12
      HostOperatingSystem.Linux -> ComposeRenderBackend.OpenGl
      HostOperatingSystem.Unsupported -> error("Unsupported test platform")
    }

  companion object {
    fun prepare(presentationCount: Int): CurrentRuntimeTestMapHostFactory {
      check(!EventQueue.isDispatchThread()) {
        "The Desktop test bridge must be prepared off the EDT"
      }
      require(presentationCount > 0) { "A map test must prepare at least one presentation host" }
      return CurrentRuntimeTestMapHostFactory(
        ArrayDeque(List(presentationCount) { FfiTestPlatform.createRenderDriver() }),
      )
    }
  }
}
