package org.maplibre.compose.location

import android.content.Context
import com.huawei.hms.api.ConnectionResult
import com.huawei.hms.api.HuaweiApiAvailability

/**
 * Installs Huawei fused location as the Android default.
 *
 * [java.util.ServiceLoader] discovers this backend when an application packages this module, so
 * [createDefaultLocationProvider] returns [HmsLocationProvider]. [isAvailable] reports whether
 * Huawei Mobile Services is available on the device, and the default falls back to the framework
 * provider on a device without it. Android's framework provider continues to supply heading.
 */
public class HmsLocationBackend : AndroidLocationBackend {
  override val id: String = HmsLocationBackendId

  override fun isAvailable(context: Context): Boolean =
    HuaweiApiAvailability.getInstance().isHuaweiMobileServicesAvailable(context) ==
      ConnectionResult.SUCCESS

  override fun createLocationProvider(context: Context): LocationProvider =
    HmsLocationProvider(context)

  override fun toString(): String = "HmsLocationBackend(id=$id)"
}

internal const val HmsLocationBackendId: String = "hms-fused"
