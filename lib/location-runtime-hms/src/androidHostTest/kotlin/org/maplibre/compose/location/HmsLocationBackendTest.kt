package org.maplibre.compose.location

import java.util.ServiceLoader
import kotlin.test.Test
import kotlin.test.assertTrue

class HmsLocationBackendTest {

  @Test
  fun serviceLoaderFindsHmsBackend() {
    assertTrue(
      ServiceLoader.load(AndroidLocationBackend::class.java).any { it is HmsLocationBackend },
    )
  }
}
