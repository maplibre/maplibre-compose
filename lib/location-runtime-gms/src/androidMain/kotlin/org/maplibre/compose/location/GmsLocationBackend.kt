package org.maplibre.compose.location

import android.content.Context
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.location.LocationServices

/**
 * Installs the fused providers as the Android defaults.
 *
 * [java.util.ServiceLoader] discovers this backend when an application packages this module, so
 * [createDefaultLocationProvider] and [createDefaultHeadingProvider] return the fused providers.
 * [isAvailable] reports whether Google Play services is available on the device, and the defaults
 * fall back to the framework providers on a device without it.
 */
public class GmsLocationBackend : AndroidLocationBackend {
  override val id: String = GmsLocationBackendId

  override fun isAvailable(context: Context): Boolean =
    GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) ==
      ConnectionResult.SUCCESS

  override fun createLocationProvider(context: Context): LocationProvider =
    GmsLocationProvider(context)

  override fun createHeadingProvider(context: Context): HeadingProvider =
    GmsHeadingProvider(LocationServices.getFusedOrientationProviderClient(context))

  override fun toString(): String = "GmsLocationBackend(id=$id)"
}

internal const val GmsLocationBackendId: String = "gms-fused"
