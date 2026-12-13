package org.maplibre.compose.benchmark

import kotlin.math.abs
import kotlin.test.*

class CpuTimeInStateTest {
  @Test
  fun parsesTwoColumnAndMultiColumnTimeInState() {
    val moto =
      """
      cpu0
      300000 10
      1804800 25
      cpu6
      691200 5
      2016000 40
      """
        .trimIndent()
    assertEquals(
      mapOf(
        "cpu0" to mapOf(300_000L to 10L, 1_804_800L to 25L),
        "cpu6" to mapOf(691_200L to 5L, 2_016_000L to 40L),
      ),
      parseTimeInState(moto),
    )

    val kirin =
      """
      cpu0
      500000 12 4
      1550000 30 9
      cpu10
      2300000 20 3
      """
        .trimIndent()
    assertEquals(
      mapOf(
        "cpu0" to mapOf(500_000L to 12L, 1_550_000L to 30L),
        "cpu10" to mapOf(2_300_000L to 20L),
      ),
      parseTimeInState(kirin),
    )
  }

  @Test
  fun scalesHeterogeneousClustersAndPreservesExitedThreadCpu() {
    val topology =
      CpuTopology(
        cores =
          (0..5).map { CpuCoreInfo(id = it, capacity = 481L, maxFreqKhz = 1_804_800L) } +
            (6..7).map { CpuCoreInfo(id = it, capacity = 1024L, maxFreqKhz = 2_016_000L) },
        policies =
          listOf(
            CpuPolicyInfo(relatedCpus = (0..5).toSet(), maxFreqKhz = 1_804_800L),
            CpuPolicyInfo(relatedCpus = setOf(6, 7), maxFreqKhz = 2_016_000L),
          ),
      )
    val before =
      mapOf(101 to mapOf("cpu0" to mapOf(902_400L to 10L), "cpu6" to mapOf(2_016_000L to 5L)))
    val after =
      mapOf(101 to mapOf("cpu0" to mapOf(902_400L to 30L), "cpu6" to mapOf(2_016_000L to 15L)))

    // 200 ms on cpu0 at half max freq + 100 ms on cpu6 at max freq; scaled onto 360 ms total raw.
    val scaled = assertNotNull(scaleCpuMillis(360.0, before, after, topology))
    val expected = 360.0 * ((200.0 * (481.0 / 1024.0) * 0.5 + 100.0) / 300.0)
    assertClose(expected, scaled)
  }

  @Test
  fun normalizesAgainstDeviceMaxCapacityWhenOnlyLittleCoresRun() {
    val topology =
      CpuTopology(
        cores =
          listOf(
            CpuCoreInfo(id = 0, capacity = 512L, maxFreqKhz = 1_800_000L),
            CpuCoreInfo(id = 6, capacity = 1024L, maxFreqKhz = 2_000_000L),
          ),
      )
    val scaled =
      assertNotNull(
        scaleCpuMillis(
          rawCpuMs = 100.0,
          before = emptyMap(),
          after = mapOf(1 to mapOf("cpu0" to mapOf(1_800_000L to 10L))),
          topology = topology,
        ),
      )
    assertClose(50.0, scaled)
  }

  @Test
  fun resolvesVirtualClusterFromPolicyAndMatchingCoreFrequency() {
    // Mirrors Kirin 9010 where cpu10 appears in time_in_state and policy2 while sysfs exposes
    // cpu0..cpu7.
    val topology =
      CpuTopology(
        cores =
          (0..3).map { CpuCoreInfo(id = it, capacity = 185L, maxFreqKhz = 1_550_000L) } +
            (4..6).map { CpuCoreInfo(id = it, capacity = 747L, maxFreqKhz = 2_180_000L) } +
            listOf(CpuCoreInfo(id = 7, capacity = 1024L, maxFreqKhz = 2_300_000L)),
        policies =
          listOf(
            CpuPolicyInfo(relatedCpus = (0..3).toSet(), maxFreqKhz = 1_550_000L),
            CpuPolicyInfo(relatedCpus = (4..9).toSet(), maxFreqKhz = 2_180_000L),
            CpuPolicyInfo(relatedCpus = setOf(10, 11), maxFreqKhz = 2_300_000L),
          ),
      )
    val scaled =
      assertNotNull(
        scaleCpuMillis(
          rawCpuMs = 200.0,
          before = emptyMap(),
          after =
            mapOf(
              1 to mapOf("cpu0" to mapOf(1_550_000L to 10L), "cpu10" to mapOf(2_300_000L to 10L)),
            ),
          topology = topology,
        ),
      )
    assertClose(100.0 * (185.0 / 1024.0) + 100.0, scaled)
  }

  @Test
  fun returnsNullWhenTopologyMissingOrCoverageTooLow() {
    val topology = CpuTopology(cores = listOf(CpuCoreInfo(id = 0, capacity = 1024L)))
    val oneTick = mapOf(1 to mapOf("cpu0" to mapOf(1_000_000L to 1L)))
    assertNull(scaleCpuMillis(100.0, emptyMap(), emptyMap(), topology))
    assertEquals(0.0, scaleCpuMillis(0.0, emptyMap(), emptyMap(), topology))
    assertNull(scaleCpuMillis(-1.0, emptyMap(), oneTick, topology))
    // 10 ms sampled out of 100 ms raw CPU = 10% coverage (< 50% minimum).
    assertNull(scaleCpuMillis(100.0, emptyMap(), oneTick, topology))
    // Missing cpu_capacity (e.g. emulator) falls back cleanly.
    assertNull(scaleCpuMillis(10.0, emptyMap(), oneTick, CpuTopology(cores = emptyList())))
  }

  private fun assertClose(expected: Double, actual: Double, epsilon: Double = 1e-6) {
    assertTrue(abs(expected - actual) <= epsilon, "Expected $expected (+/- $epsilon), got $actual")
  }
}
