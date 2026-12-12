package org.maplibre.compose.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.maplibre.compose.testing.createMapFixture
import org.maplibre.compose.testing.runMapTest
import org.maplibre.nativeffi.NetworkMode
import org.maplibre.nativeffi.getNetworkState

class MapConnectivityTest {
  @Test
  fun mode_updates_the_engine_network_mode() = runMapTest {
    val previous = MapConnectivity.mode
    try {
      MapConnectivity.mode = ConnectivityMode.ForceOffline
      createMapFixture().use {
        assertEquals(ConnectivityMode.ForceOffline, MapConnectivity.mode)
        assertEquals(NetworkMode.OFFLINE, getNetworkState().mode)

        MapConnectivity.mode = ConnectivityMode.ForceOnline
        assertEquals(ConnectivityMode.ForceOnline, MapConnectivity.mode)
        assertEquals(NetworkMode.ONLINE, getNetworkState().mode)

        MapConnectivity.mode = ConnectivityMode.Automatic
        assertEquals(ConnectivityMode.Automatic, MapConnectivity.mode)
        assertEquals(NetworkMode.AUTOMATIC, getNetworkState().mode)
      }
    } finally {
      MapConnectivity.mode = previous
    }
  }

  @Test
  fun unspecified_mode_is_rejected() {
    assertFailsWith<IllegalArgumentException> { MapConnectivity.mode = UnspecifiedConnectivityMode }
  }
}
