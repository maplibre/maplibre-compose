package org.maplibre.compose.benchmark

import android.os.Process
import android.system.Os
import android.system.OsConstants
import java.io.File

/**
 * Measures Android process CPU time, scaled to equivalent time on the device's fastest core at full
 * clock speed using `/proc/self/task/<tid>/time_in_state` and `/sys/devices/system/cpu/` topology.
 *
 * Whether scaling is supported is a fixed device property: devices without `cpu_capacity` or
 * `time_in_state` (such as emulators) consistently report raw [Process.getElapsedCpuTime], while
 * big.LITTLE devices never silently fall back to raw values (omitting the CPU line instead when
 * surviving-thread coverage is too low to estimate safely).
 */
class AndroidCpuClock {
  private var startCpuMillis = 0L
  private var startTimeInState: Map<Int, String>? = null
  private val topology by lazy { readCpuTopology() }
  private val canScale by lazy {
    topology.cores.any { (it.capacity ?: 0L) > 0L } &&
      File("/proc/self/task/${Process.myTid()}/time_in_state").canRead()
  }
  private val clkTck by lazy {
    runCatching { Os.sysconf(OsConstants._SC_CLK_TCK) }.getOrNull()?.takeIf { it > 0L } ?: 100L
  }

  operator fun invoke(active: Boolean) {
    val selfTid = Process.myTid()
    if (active) {
      // Read the calling thread last so scanning other threads is outside the measured window,
      // and defer parsing until after the end snapshot is captured.
      startTimeInState =
        if (canScale) readProcessTimeInStateRaw(selfTid = selfTid, selfFirst = false) else null
      startCpuMillis = Process.getElapsedCpuTime()
      return
    }
    val rawMs = (Process.getElapsedCpuTime() - startCpuMillis).coerceAtLeast(0L)
    if (!canScale) {
      println("MAP_BENCHMARK CPU $rawMs")
      return
    }
    val endTimeInState = readProcessTimeInStateRaw(selfTid = selfTid, selfFirst = true)
    val beforeRaw = startTimeInState
    startTimeInState = null
    val scaledMs =
      if (rawMs == 0L) {
        0.0
      } else if (beforeRaw != null && endTimeInState != null) {
        scaleCpuMillis(
          rawCpuMs = rawMs.toDouble(),
          before = parseSnapshots(beforeRaw),
          after = parseSnapshots(endTimeInState),
          topology = topology,
          clkTck = clkTck,
        )
      } else {
        null
      }
    if (scaledMs != null) println("MAP_BENCHMARK CPU $scaledMs")
  }
}

private fun readProcessTimeInStateRaw(selfTid: Int, selfFirst: Boolean): Map<Int, String>? {
  val taskDir = File("/proc/self/task")
  val snapshot = linkedMapOf<Int, String>()
  if (selfFirst) {
    runCatching { File(taskDir, "$selfTid/time_in_state").readText() }
      .getOrNull()
      ?.let { snapshot[selfTid] = it }
  }
  val entries = runCatching { taskDir.listFiles() }.getOrNull() ?: return null
  var selfEntry: File? = null
  for (entry in entries) {
    val tid = entry.name.toIntOrNull() ?: continue
    if (tid == selfTid) {
      if (!selfFirst) selfEntry = entry
      continue
    }
    runCatching { File(entry, "time_in_state").readText() }.getOrNull()?.let { snapshot[tid] = it }
  }
  if (!selfFirst && selfEntry != null) {
    runCatching { File(selfEntry, "time_in_state").readText() }
      .getOrNull()
      ?.let { snapshot[selfTid] = it }
  }
  return snapshot.takeIf { it.isNotEmpty() }
}

private fun parseSnapshots(raw: Map<Int, String>): Map<Int, Map<String, Map<Long, Long>>> =
  buildMap {
    for ((tid, text) in raw) {
      val clusters = parseTimeInState(text)
      if (clusters.isNotEmpty()) put(tid, clusters)
    }
  }

private fun readCpuTopology(): CpuTopology {
  val cpuRoot = File("/sys/devices/system/cpu")
  val cores = runCatching {
    cpuRoot.listFiles()
  }
    .getOrNull()
    .orEmpty()
    .mapNotNull { dir ->
      if (!dir.isDirectory || !dir.name.startsWith("cpu")) return@mapNotNull null
      val id = dir.name.removePrefix("cpu").toIntOrNull() ?: return@mapNotNull null
      CpuCoreInfo(
        id = id,
        capacity = readPositiveLong(File(dir, "cpu_capacity")),
        maxFreqKhz = readPositiveLong(File(dir, "cpufreq/cpuinfo_max_freq")),
      )
    }
    .sortedBy { it.id }
  val policies = runCatching {
    File(cpuRoot, "cpufreq").listFiles()
  }
    .getOrNull()
    .orEmpty()
    .mapNotNull { dir ->
      if (!dir.isDirectory || !dir.name.startsWith("policy")) return@mapNotNull null
      val related = readCpuIdSet(File(dir, "related_cpus")) ?: return@mapNotNull null
      CpuPolicyInfo(
        relatedCpus = related,
        maxFreqKhz = readPositiveLong(File(dir, "cpuinfo_max_freq")),
      )
    }
  return CpuTopology(cores = cores, policies = policies)
}

private fun readPositiveLong(file: File): Long? = runCatching {
  file.readText().trim().toLongOrNull()
}
  .getOrNull()
  ?.takeIf { it > 0L }

private fun readCpuIdSet(file: File): Set<Int>? = runCatching {
  file.readText().trim()
}
  .getOrNull()
  ?.split(' ', '\t', ',')
  ?.filter { it.isNotEmpty() }
  ?.flatMap { token ->
    val range = token.split('-')
    if (range.size == 2) {
      val start = range[0].toIntOrNull()
      val end = range[1].toIntOrNull()
      if (start != null && end != null && start <= end) (start..end).toList() else emptyList()
    } else {
      listOfNotNull(token.toIntOrNull())
    }
  }
  ?.toSet()
  ?.takeIf { it.isNotEmpty() }
