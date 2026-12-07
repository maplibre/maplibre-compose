package org.maplibre.compose.map.internal

import androidx.compose.ui.graphics.drawscope.DrawScope
import kotlin.math.roundToInt
import org.maplibre.nativeffi.GpuSync
import org.maplibre.nativeffi.GpuSyncKindFlag
import org.maplibre.nativeffi.NativePointer
import org.maplibre.nativeffi.VulkanBorrowedTexture
import org.maplibre.nativeffi.VulkanContextDescriptor

/** An in-memory [MapHost] that produces frames without a GPU, recording every call it receives. */
internal class FakeMapHost(
  override val backends: RenderBackendPair =
    RenderBackendPair(MapRenderBackend.Vulkan, ComposeRenderBackend.OpenGl),
  override var producerSyncKinds: GpuSyncKindFlag = GpuSyncKindFlag.NONE,
) : MapHost {
  val awaitedProducerSyncs: MutableList<GpuSync> = mutableListOf()

  override fun awaitProducerSync(sync: GpuSync) {
    if (producerSyncKinds == GpuSyncKindFlag.NONE) {
      super.awaitProducerSync(sync)
    } else {
      awaitedProducerSyncs += sync
    }
  }

  data class DrawRecord(
    val target: MapRenderTarget,
    val destinationLeft: Int,
    val destinationTop: Int,
    val destinationWidth: Int,
    val destinationHeight: Int,
    val scopeWidth: Int,
    val scopeHeight: Int,
  )

  enum class AcquireOutcome {
    Acquired,
    NotReady,
    Failure,
    UnexpectedFailure,
  }

  /** Optional deterministic outcome script, consumed before the counter-based controls below. */
  val acquireOutcomes: ArrayDeque<AcquireOutcome> = ArrayDeque()

  /**
   * How many of the next acquires should throw, decremented as each one does. [Int.MAX_VALUE] for
   * "never works again".
   */
  var failingAcquires: Int = 0

  /** How many acquires should report that the consumer context does not exist yet. */
  var notReadyAcquires: Int = 0

  /** Whether each acquired frame should use a fresh allocation and generation. */
  var rotateTargetsOnAcquire: Boolean = false

  /** Every target passed to [draw], in order. */
  val drawnTargets: MutableList<MapRenderTarget> = mutableListOf()

  /** Every target and destination size passed to [draw], in order. */
  val drawRecords: MutableList<DrawRecord> = mutableListOf()

  var closed: Boolean = false
    private set

  var currentExtent: MapExtent = MapExtent.Empty
    private set

  /** Bumped whenever the target is reallocated, as a real host does on resize. */
  var generation: Long = 0L
    private set

  /** Acquires attempted, including the ones that threw; [acquiredFrames] counts only successes. */
  var acquireCount: Int = 0
    private set

  var acquiredFrames: Int = 0
    private set

  var completedFrames: Int = 0
    private set

  var releasedFrames: Int = 0
    private set

  private val liveFrames = mutableListOf<MapFrame>()

  /** Frames acquired but never released; must be empty after a clean teardown. */
  val leakedFrames: List<MapFrame>
    get() = liveFrames

  override fun acquireFrame(extent: MapExtent): MapFrameAcquisition {
    acquireCount++
    when (acquireOutcomes.removeFirstOrNull()) {
      AcquireOutcome.NotReady -> return MapFrameAcquisition.NotReady
      AcquireOutcome.Failure ->
        throw RecoverableFrameException(
          "fake host lost its device and cannot acquire frame $acquireCount",
          null,
        )
      AcquireOutcome.UnexpectedFailure ->
        throw IllegalStateException("fake host has a programming error on frame $acquireCount")
      AcquireOutcome.Acquired,
      null -> Unit
    }
    if (notReadyAcquires > 0) {
      notReadyAcquires--
      return MapFrameAcquisition.NotReady
    }
    if (failingAcquires > 0) {
      failingAcquires--
      throw RecoverableFrameException(
        "fake host lost its device and cannot acquire frame $acquireCount",
        null,
      )
    }
    if (extent != currentExtent) {
      currentExtent = extent
      generation++
    }
    if (rotateTargetsOnAcquire) generation++
    acquiredFrames++
    val frame =
      MapFrame(
        target =
          VulkanImageTarget(
            context =
              VulkanContextDescriptor(
                instance = NativePointer.ofAddress(1),
                physicalDevice = NativePointer.ofAddress(2),
                device = NativePointer.ofAddress(3),
                graphicsQueue = NativePointer.ofAddress(4),
                graphicsQueueFamilyIndex = 0u,
                getInstanceProcAddr = NativePointer.ofAddress(5),
                getDeviceProcAddr = NativePointer.ofAddress(6),
              ),
            texture =
              VulkanBorrowedTexture(
                image = (100 + generation).toULong(),
                imageView = (200 + generation).toULong(),
              ),
            format = 37u,
            finalLayout = 1u,
            extent = extent,
            generation = generation,
          ),
      )
    liveFrames += frame
    return MapFrameAcquisition.Acquired(frame)
  }

  override fun completeProducerAccess(frame: MapFrame) {
    completedFrames++
  }

  override fun releaseFrame(frame: MapFrame) {
    releasedFrames++
    liveFrames.indexOfFirst { it === frame }.takeIf { it >= 0 }?.let(liveFrames::removeAt)
  }

  override fun draw(
    scope: DrawScope,
    target: MapRenderTarget,
    slot: Int,
    destination: MapDestination,
  ): Boolean {
    drawnTargets += target
    drawRecords +=
      DrawRecord(
        target = target,
        destinationLeft = destination.left,
        destinationTop = destination.top,
        destinationWidth = destination.width,
        destinationHeight = destination.height,
        scopeWidth = scope.size.width.roundToInt(),
        scopeHeight = scope.size.height.roundToInt(),
      )
    return true
  }

  override fun close() {
    closed = true
  }
}

/** A [MapHostFactory] producing [FakeMapHost]s. */
internal class FakeMapHostFactory(
  private val bridge: RenderBackendPair =
    RenderBackendPair(MapRenderBackend.Vulkan, ComposeRenderBackend.OpenGl),
  override val description: String = "fake test host",
  private val result: ((MapRenderBackend) -> MapHostResult)? = null,
  /** Configures failures before the draw pass acquires the new host's first frame. */
  private val configureHost: (FakeMapHost) -> Unit = {},
) : MapHostFactory {

  override val bridges: List<RenderBackendPair> = listOf(bridge)

  val created: MutableList<FakeMapHost> = mutableListOf()

  override fun create(backends: RenderBackendPair): MapHostResult {
    check(backends == bridge) { "The fake factory was asked for $backends, not $bridge" }
    result?.let {
      return it(backends.producer)
    }
    val host = FakeMapHost(backends = backends).also(configureHost)
    created += host
    return MapHostResult.Created(host)
  }
}
