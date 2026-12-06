package org.maplibre.compose.offline

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.library.watchdog.ExemptionReason
import kotlinx.library.watchdog.IntentionallyMutableCollection

/** Represents a collection of resources necessary for viewing a region offline. */
public class OfflinePack
internal constructor(
  internal val owner: EngineOfflineStorage,
  internal val regionId: Long,
  /** The area for which this pack manages resources. */
  public val definition: OfflinePackDefinition,
  initialMetadata: ByteArray?,
) {
  internal val metadataState = MutableStateFlow(initialMetadata)
  internal var progressRevision = 0L
  internal val progressState = MutableStateFlow<DownloadProgress>(DownloadProgress.NotReported)

  /** Arbitrary data stored alongside the downloaded resources. */
  @IntentionallyMutableCollection(
    reason = ExemptionReason.API_DESIGN,
    description = "ByteArray is the stable Kotlin Multiplatform binary payload type.",
  )
  public val metadata: StateFlow<ByteArray?> = metadataState.asStateFlow()

  /**
   * The pack's current download progress.
   *
   * A pack reads as [DownloadProgress.NotReported] until MapLibre reports its first status. After
   * [org.maplibre.compose.map.MapRuntime.awaitClosed] returns, it does not change again.
   */
  public val downloadProgress: StateFlow<DownloadProgress> = progressState.asStateFlow()

  /**
   * Replaces the arbitrary metadata that is associated with this offline pack. Waits while the
   * storage is [OfflineStorageState.Loading].
   *
   * @throws IllegalStateException if the pack's runtime is closed.
   * @throws OfflineStorageException if the operation failed.
   * @throws Throwable the storage's [OfflineStorageState.Failed.cause] if its initialization fails.
   */
  public suspend fun setMetadata(
    @IntentionallyMutableCollection(
      reason = ExemptionReason.API_DESIGN,
      description = "ByteArray is the stable Kotlin Multiplatform binary payload type.",
    )
    metadata: ByteArray,
  ) {
    owner.requireRuntimeOpen()
    owner.updateMetadata(this, metadata)
  }

  override fun equals(other: Any?): Boolean =
    other is OfflinePack && other.regionId == regionId && other.owner === owner

  override fun hashCode(): Int = regionId.hashCode()

  override fun toString(): String = "OfflinePack(regionId=$regionId, definition=$definition)"
}
