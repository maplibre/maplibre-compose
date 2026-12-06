package org.maplibre.compose.map.internal

import java.io.File
import java.nio.file.Files
import kotlinx.io.files.Path
import org.junit.Assume.assumeTrue
import org.maplibre.compose.map.tryLoadRuntimeBackends
import org.maplibre.nativeffi.loadNativeLibrary

/** The system property through which `-Pmaplibre.desktop.backend` names the test backend. */
private const val RenderBackendProperty = "org.maplibre.compose.test.renderBackend"

/**
 * The backend that [RenderBackendProperty] names, or the platform default: the first of the FFI
 * runtime's backends in the order the desktop hosts prefer them.
 */
private val desktopTestRenderBackend: MapRenderBackend by lazy {
  val runtimeBackends = tryLoadRuntimeBackends().getOrThrow()
  val requested = System.getProperty(RenderBackendProperty)?.takeIf { it.isNotBlank() }
  if (requested == null) {
    listOf(MapRenderBackend.Metal, MapRenderBackend.Vulkan, MapRenderBackend.OpenGl).firstOrNull {
      it in runtimeBackends
    } ?: error("The MapLibre Native FFI runtime has no desktop render backend")
  } else {
    val backend =
      MapRenderBackend.entries.singleOrNull { it.name.equals(requested, ignoreCase = true) }
    check(backend != null && backend in runtimeBackends) {
      "Backend '$requested' does not run here. Choose one of " +
        runtimeBackends.joinToString { it.name.lowercase() } +
        '.'
    }
    backend
  }
}

internal actual object FfiTestPlatform {
  actual fun initialize() {
    loadNativeLibrary()
  }

  actual fun createCacheFile(): Path {
    initialize()
    return Path(Files.createTempDirectory("maplibre-ffi-test").resolve("cache.db").toString())
  }

  actual fun deleteCacheFile(file: Path) {
    file.parent?.let { File(it.toString()).deleteRecursively() }
  }

  actual val renderBackend: MapRenderBackend
    get() = desktopTestRenderBackend

  actual fun createRenderDriver(): FfiTestRenderDriver {
    initialize()
    return ProductionBridgeTestRenderDriver.create()
  }

  actual fun skip(reason: String): Nothing {
    assumeTrue(reason, false)
    error("JUnit did not abort skipped test: $reason")
  }
}
