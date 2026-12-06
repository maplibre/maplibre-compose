package org.maplibre.compose.location

import java.util.ServiceLoader
import kotlin.test.Test
import kotlin.test.assertTrue

class GmsLocationBackendTest {

  @Test
  fun serviceLoaderFindsGmsBackend() {
    assertTrue(
      ServiceLoader.load(AndroidLocationBackend::class.java).any { it is GmsLocationBackend },
    )
  }
}
