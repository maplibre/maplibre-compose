package org.maplibre.compose.benchmark

/** One CPU entry read from `/sys/devices/system/cpu/cpu<id>`. */
internal data class CpuCoreInfo(
  val id: Int,
  val capacity: Long? = null,
  val maxFreqKhz: Long? = null,
)

/** One cpufreq policy entry read from `/sys/devices/system/cpu/cpufreq/policy<n>`. */
internal data class CpuPolicyInfo(
  val relatedCpus: Set<Int>,
  val maxFreqKhz: Long? = null,
)

/** Device CPU topology used to normalize heterogeneous big.LITTLE and DVFS CPU time. */
internal data class CpuTopology(
  val cores: List<CpuCoreInfo>,
  val policies: List<CpuPolicyInfo> = emptyList(),
)

/** Minimum share of total process CPU that surviving threads must cover before extrapolating. */
internal const val MinCpuSampleCoverage = 0.5

/**
 * Parses `/proc/<pid>/task/<tid>/time_in_state` into `cluster ("cpu0", "cpu6", ...) -> freqKhz ->
 * ticks`. Accepts both 2-column (`freq ticks`) and multi-column (`freq ticks ...`, as on Kirin)
 * formats.
 */
internal fun parseTimeInState(text: String): Map<String, Map<Long, Long>> {
  val result = linkedMapOf<String, MutableMap<Long, Long>>()
  var current: MutableMap<Long, Long>? = null
  for (rawLine in text.lineSequence()) {
    val line = rawLine.trim()
    if (line.isEmpty()) continue
    if (line.startsWith("cpu")) {
      val cpuId = line.removePrefix("cpu").toIntOrNull()
      current = if (cpuId != null) result.getOrPut(line) { linkedMapOf() } else null
      continue
    }
    val bucket = current ?: continue
    val parts = line.split(' ', '\t').filter { it.isNotEmpty() }
    if (parts.size < 2) continue
    val freqKhz = parts[0].toLongOrNull() ?: continue
    val ticks = parts[1].toLongOrNull() ?: continue
    if (freqKhz > 0L && ticks >= 0L) {
      bucket[freqKhz] = (bucket[freqKhz] ?: 0L) + ticks
    }
  }
  return result
}

/**
 * Scales [rawCpuMs] to equivalent CPU time on the device's fastest core at full clock speed by
 * weighting each cluster's `time_in_state` deltas with `(clusterCapacity / deviceMaxCapacity) * (f
 * / clusterMaxFreq)`.
 *
 * Exited-thread CPU is estimated from surviving threads' scale factor when they cover at least
 * [MinCpuSampleCoverage] of [rawCpuMs]. Returns null when topology capacities are unavailable,
 * [rawCpuMs] is not positive, no ticks were observed, or surviving-thread coverage is below
 * [MinCpuSampleCoverage].
 */
internal fun scaleCpuMillis(
  rawCpuMs: Double,
  before: Map<Int, Map<String, Map<Long, Long>>>,
  after: Map<Int, Map<String, Map<Long, Long>>>,
  topology: CpuTopology,
  clkTck: Long = 100L,
): Double? {
  if (!rawCpuMs.isFinite() || rawCpuMs < 0.0) return null
  if (rawCpuMs == 0.0) return 0.0
  val deviceMaxCapacity =
    topology.cores.mapNotNull { it.capacity?.takeIf { c -> c > 0L } }.maxOrNull()?.toDouble()
      ?: return null
  val msPerTick = 1000.0 / (clkTck.takeIf { it > 0L } ?: 100L)

  val clusterDeltas = linkedMapOf<String, MutableMap<Long, Long>>()
  val observedMaxFreq = mutableMapOf<String, Long>()
  for ((tid, afterClusters) in after) {
    val beforeClusters = before[tid]
    for ((cluster, afterFreqs) in afterClusters) {
      val beforeFreqs = beforeClusters?.get(cluster)
      for ((freqKhz, afterTicks) in afterFreqs) {
        if (freqKhz > 0L) {
          observedMaxFreq[cluster] = maxOf(observedMaxFreq[cluster] ?: 0L, freqKhz)
        }
        val delta = afterTicks - (beforeFreqs?.get(freqKhz) ?: 0L)
        if (delta > 0L) {
          val bucket = clusterDeltas.getOrPut(cluster) { linkedMapOf() }
          bucket[freqKhz] = (bucket[freqKhz] ?: 0L) + delta
        }
      }
    }
  }
  if (clusterDeltas.isEmpty()) return null

  val coresById = topology.cores.associateBy { it.id }

  fun resolveMaxFreq(cpuName: String): Long {
    val cpuId = cpuName.removePrefix("cpu").toIntOrNull()
    val policyMax = cpuId?.let { id ->
      topology.policies.firstOrNull { id in it.relatedCpus }?.maxFreqKhz?.takeIf { it > 0L }
    }
    val coreMax = cpuId?.let { coresById[it]?.maxFreqKhz?.takeIf { f -> f > 0L } }
    val observed = observedMaxFreq[cpuName] ?: 1L
    return maxOf(policyMax ?: coreMax ?: observed, observed)
  }

  fun resolveCapacity(cpuName: String, maxFreqKhz: Long): Double? {
    val cpuId = cpuName.removePrefix("cpu").toIntOrNull() ?: return null
    coresById[cpuId]
      ?.capacity
      ?.takeIf { it > 0L }
      ?.let {
        return it.toDouble()
      }
    topology.policies
      .firstOrNull { cpuId in it.relatedCpus }
      ?.relatedCpus
      ?.firstNotNullOfOrNull { coresById[it]?.capacity?.takeIf { c -> c > 0L } }
      ?.let {
        return it.toDouble()
      }
    // Virtual clusters (e.g. Kirin policy2 on cpu10 when sysfs exposes cpu0..cpu7) share max freq
    // with their corresponding physical core entry.
    return topology.cores
      .filter { (it.capacity ?: 0L) > 0L && it.maxFreqKhz == maxFreqKhz }
      .maxOfOrNull { it.capacity!! }
      ?.toDouble()
  }

  var sampledMs = 0.0
  var scaledSampledMs = 0.0
  for ((cluster, freqs) in clusterDeltas) {
    val maxFreq = resolveMaxFreq(cluster)
    val capacity = resolveCapacity(cluster, maxFreq) ?: return null
    val capacityRatio = (capacity / deviceMaxCapacity).coerceAtMost(1.0)
    for ((freqKhz, ticks) in freqs) {
      val ms = ticks * msPerTick
      sampledMs += ms
      scaledSampledMs += ms * capacityRatio * (freqKhz.toDouble() / maxFreq.toDouble())
    }
  }
  if (sampledMs <= 0.0 || sampledMs / rawCpuMs < MinCpuSampleCoverage) return null
  return rawCpuMs * (scaledSampledMs / sampledMs)
}
