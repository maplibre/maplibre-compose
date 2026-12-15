package org.maplibre.compose.location

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlinx.coroutines.flow.emptyFlow

class DesktopLocationProviderTest {
  private val linux = FakeProvider()
  private val macos = FakeProvider()
  private val windows = FakeProvider()

  private fun create(osName: String?): LocationProvider =
    createDesktopLocationProvider(osName, { linux }, { macos }, { windows })

  @Test
  fun operatingSystemSelectsItsProvider() {
    assertSame(linux, create("Linux"))
    assertSame(macos, create("Mac OS X"))
    assertSame(windows, create("Windows 11"))
  }

  @Test
  fun otherOperatingSystemIsUnsupported() {
    listOf("FreeBSD", null).forEach {
      assertEquals(LocationBackendAvailability.Unsupported, create(it).backendAvailability)
    }
  }

  @Test
  fun providerConstructionFailureBecomesMisconfiguration() {
    val failure = UnsatisfiedLinkError("native dependency is missing")

    val provider = createDesktopLocationProvider("Linux", { throw failure }, { macos }, { windows })

    assertSame(
      failure,
      assertIs<LocationBackendAvailability.Misconfigured>(provider.backendAvailability).cause,
    )
  }
}

private class FakeProvider : LocationProvider {
  override fun updates(request: LocationRequest) = emptyFlow<LocationEvent>()

  override fun close() = Unit
}
