package org.maplibre.compose.map.internal

import java.io.File
import kotlinx.io.files.Path
import org.junit.Assume.assumeTrue

internal actual object FfiTestPlatform {
  actual fun initialize() {
    AndroidEnginePlatform.initialize()
  }

  actual fun createCacheFile(): Path {
    initialize()
    val directory =
      AndroidEnginePlatform.applicationContext.cacheDir.resolve("ffi-test-${System.nanoTime()}")
    check(directory.mkdirs()) { "Could not create FFI test directory $directory" }
    return Path(directory.resolve("cache.db").absolutePath)
  }

  actual fun deleteCacheFile(file: Path) {
    File(file.toString()).parentFile?.deleteRecursively()
  }

  /** The shared device-test render driver targets OpenGL ES. */
  actual val renderBackend: MapRenderBackend = MapRenderBackend.OpenGl

  actual fun createRenderDriver(): FfiTestRenderDriver {
    initialize()
    return AndroidEglTestRenderDriver.create()
  }

  actual fun skip(reason: String): Nothing {
    assumeTrue(reason, false)
    error("JUnit did not abort skipped test: $reason")
  }
}
