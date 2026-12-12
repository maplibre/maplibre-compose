package org.maplibre.compose.location

import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemoryLayout
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.invoke.MethodHandle
import java.nio.file.Path

/**
 * Direct POSIX FFM bindings for process identity (`geteuid`) and macOS extended ACL inspection
 * (`acl_get_link_np` / `acl_to_text`), avoiding pathname-based UID probes and catching macOS ACL
 * grants that override POSIX mode and sticky bits.
 */
internal object PosixSecurity {
  private const val MacosAclTypeExtended = 0x0000_0100
  private const val MacosEnoent = 2
  private const val MacosEnotsup = 45

  private val linker: Linker = Linker.nativeLinker()
  private val defaultLookup = linker.defaultLookup()

  private val callStateLayout by lazy { Linker.Option.captureStateLayout() }
  private val errnoHandle by lazy {
    callStateLayout.varHandle(MemoryLayout.PathElement.groupElement("errno"))
  }
  private val captureErrno by lazy { Linker.Option.captureCallState("errno") }

  private val geteuidHandle: MethodHandle by lazy {
    downcall("geteuid", FunctionDescriptor.of(JAVA_INT))
  }
  private val aclGetLinkNpHandle: MethodHandle by lazy {
    downcall(
      "acl_get_link_np",
      FunctionDescriptor.of(ADDRESS, ADDRESS, JAVA_INT),
      captureErrno,
    )
  }
  private val aclToTextHandle: MethodHandle by lazy {
    downcall("acl_to_text", FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS))
  }
  private val aclFreeHandle: MethodHandle by lazy {
    downcall("acl_free", FunctionDescriptor.of(JAVA_INT, ADDRESS))
  }

  private val isMacos: Boolean = System.getProperty("os.name").lowercase().startsWith("mac")

  /** Returns the effective UID of the current process directly from `geteuid(2)`. */
  fun currentEffectiveUid(): Int = geteuidHandle.invokeWithArguments() as Int

  /**
   * Returns `true` when [path] has no macOS extended ACL `allow` entries (which can override POSIX
   * mode bits and the sticky bit). On non-macOS POSIX hosts, returns `true`.
   */
  fun hasNoExtendedAllowAcl(path: Path): Boolean {
    if (!isMacos) return true
    val text = readMacosExtendedAclText(path) ?: return true
    return isDenyOnlyMacosAclText(text)
  }

  internal fun isDenyOnlyMacosAclText(aclText: String): Boolean {
    val lines = aclText.lineSequence().map(String::trim).filter { it.isNotEmpty() }.toList()
    if (lines.isEmpty()) return true
    val entries = if (lines.first().startsWith("!#acl ")) lines.drop(1) else lines
    for (entry in entries) {
      // macOS acl_to_text format: <type>:<uuid>:<name>:<id>:<allow|deny>:<permissions>
      val fields = entry.split(':')
      if (fields.size != 6) return false
      if (!fields[4].equals("deny", ignoreCase = true)) return false
    }
    return true
  }

  private fun readMacosExtendedAclText(path: Path): String? =
    Arena.ofConfined().use { arena ->
      val callState = arena.allocate(callStateLayout)
      val cPath = arena.allocateFrom(path.toAbsolutePath().toString())
      val aclPtr =
        aclGetLinkNpHandle.invokeWithArguments(callState, cPath, MacosAclTypeExtended)
          as MemorySegment
      if (aclPtr == MemorySegment.NULL) {
        val err = errnoHandle.get(callState, 0L) as Int
        if (err == MacosEnoent || err == MacosEnotsup || err == 0) return@use null
        error("acl_get_link_np failed with errno $err for '${path.toAbsolutePath()}'.")
      }
      try {
        val textPtr =
          aclToTextHandle.invokeWithArguments(aclPtr, MemorySegment.NULL) as MemorySegment
        check(textPtr != MemorySegment.NULL) {
          "acl_to_text returned NULL for '${path.toAbsolutePath()}'."
        }
        try {
          textPtr.reinterpret(Long.MAX_VALUE).getString(0L)
        } finally {
          aclFreeHandle.invokeWithArguments(textPtr)
        }
      } finally {
        aclFreeHandle.invokeWithArguments(aclPtr)
      }
    }

  private fun downcall(
    symbol: String,
    descriptor: FunctionDescriptor,
    vararg options: Linker.Option,
  ): MethodHandle {
    val address =
      defaultLookup.find(symbol).orElseThrow {
        IllegalStateException("POSIX symbol '$symbol' not found.")
      }
    return linker.downcallHandle(address, descriptor, *options)
  }
}
