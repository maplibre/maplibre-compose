package org.maplibre.compose.location

import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemoryLayout
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.lang.invoke.MethodHandle
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/**
 * Direct POSIX FFM bindings for process identity (`geteuid`) and macOS extended ACL inspection
 * (`open` + `fstat` identity verification + `acl_get_fd_np` + `acl_get_entry` +
 * `acl_get_tag_type`), avoiding pathname-based UID probes, Unicode normalization mismatches, and
 * `acl_to_text` formatting omissions.
 */
internal object PosixSecurity {
  private const val MacosAclTypeExtended = 0x0000_0100
  private const val MacosAclFirstEntry = 0
  private const val MacosAclNextEntry = -1
  private const val MacosAclExtendedDeny = 2
  private const val MacosORdOnly = 0
  private const val MacosONonBlock = 0x0004
  private const val MacosONoFollow = 0x0100
  private const val MacosODirectory = 0x0010_0000
  private const val MacosOExec = 0x4000_0000
  private const val MacosOSearch = MacosOExec or MacosODirectory
  private const val MacosEnoent = 2
  private const val MacosEnotsup = 45
  private const val MacosStatSize = 144L
  private const val MacosStatDevOffset = 0L
  private const val MacosStatInoOffset = 8L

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
  private val openHandle: MethodHandle by lazy {
    downcall(
      "open",
      FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT),
      Linker.Option.firstVariadicArg(2),
      captureErrno,
    )
  }
  private val closeHandle: MethodHandle by lazy {
    downcall("close", FunctionDescriptor.of(JAVA_INT, JAVA_INT))
  }
  private val fstatHandle: MethodHandle by lazy {
    val symbol = if (defaultLookup.find("fstat\$INODE64").isPresent) "fstat\$INODE64" else "fstat"
    downcall(symbol, FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS), captureErrno)
  }
  private val aclGetFdNpHandle: MethodHandle by lazy {
    downcall(
      "acl_get_fd_np",
      FunctionDescriptor.of(ADDRESS, JAVA_INT, JAVA_INT),
      captureErrno,
    )
  }
  private val aclGetEntryHandle: MethodHandle by lazy {
    downcall("acl_get_entry", FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, ADDRESS))
  }
  private val aclGetTagTypeHandle: MethodHandle by lazy {
    downcall("acl_get_tag_type", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS))
  }
  private val aclFreeHandle: MethodHandle by lazy {
    downcall("acl_free", FunctionDescriptor.of(JAVA_INT, ADDRESS))
  }

  private val isMacos: Boolean = System.getProperty("os.name").lowercase().startsWith("mac")

  /** Returns the effective UID of the current process directly from `geteuid(2)`. */
  fun currentEffectiveUid(): Int = geteuidHandle.invokeWithArguments() as Int

  /**
   * Returns `true` when [path] has no macOS extended ACL `allow` entries (which can override POSIX
   * mode bits and the sticky bit). Opens the target without following symlinks, verifies its `(dev,
   * ino)` against NIO's verified object so pathname encoding/normalization differences can never
   * inspect a different object or misread a missing path as "no ACL", and inspects every native ACE
   * tag directly via `acl_get_fd_np` + `acl_get_entry` + `acl_get_tag_type`.
   */
  fun hasNoExtendedAllowAcl(path: Path, isDirectory: Boolean): Boolean {
    if (!isMacos) return true
    val expectedDev =
      (Files.getAttribute(path, "unix:dev", LinkOption.NOFOLLOW_LINKS) as Number).toLong()
    val expectedIno =
      (Files.getAttribute(path, "unix:ino", LinkOption.NOFOLLOW_LINKS) as Number).toLong()

    return Arena.ofConfined().use { arena ->
      val callState = arena.allocate(callStateLayout)
      val cPath = arena.allocateFrom(path.toAbsolutePath().toString())
      val accessFlag = if (isDirectory) MacosOSearch else MacosORdOnly
      val flags = accessFlag or MacosONoFollow or MacosONonBlock
      val fd = openHandle.invokeWithArguments(callState, cPath, flags) as Int
      check(fd >= 0) {
        val err = errnoHandle.get(callState, 0L) as Int
        "open('${path.toAbsolutePath()}') failed with errno $err while verifying macOS ACLs."
      }
      try {
        val statBuf = arena.allocate(MacosStatSize, JAVA_LONG.byteAlignment())
        val statRes = fstatHandle.invokeWithArguments(callState, fd, statBuf) as Int
        check(statRes == 0) {
          val err = errnoHandle.get(callState, 0L) as Int
          "fstat('${path.toAbsolutePath()}') failed with errno $err while verifying macOS ACLs."
        }
        val actualDev = statBuf.get(JAVA_INT, MacosStatDevOffset).toLong()
        val actualIno = statBuf.get(JAVA_LONG, MacosStatInoOffset)
        check(actualDev == expectedDev && actualIno == expectedIno) {
          "File identity mismatch while verifying macOS ACLs on '${path.toAbsolutePath()}' " +
            "(expected dev=$expectedDev ino=$expectedIno, got dev=$actualDev ino=$actualIno)."
        }

        val aclPtr =
          aclGetFdNpHandle.invokeWithArguments(callState, fd, MacosAclTypeExtended) as MemorySegment
        if (aclPtr == MemorySegment.NULL) {
          val err = errnoHandle.get(callState, 0L) as Int
          // On an already-open descriptor, Darwin's acl_get_fd_np returns NULL with ENOENT when no
          // extended ACL is attached to the inode (or ENOTSUP on filesystems without ACLs).
          if (err == MacosEnoent || err == MacosEnotsup) return@use true
          error("acl_get_fd_np failed with errno $err for '${path.toAbsolutePath()}'.")
        }
        try {
          val entryOut = arena.allocate(ADDRESS)
          val tagOut = arena.allocate(JAVA_INT)
          var entryId = MacosAclFirstEntry
          while (true) {
            val res = aclGetEntryHandle.invokeWithArguments(aclPtr, entryId, entryOut) as Int
            if (res != 0) break
            entryId = MacosAclNextEntry
            val entry = entryOut.get(ADDRESS, 0)
            val tagRes = aclGetTagTypeHandle.invokeWithArguments(entry, tagOut) as Int
            if (tagRes != 0) return@use false
            val tag = tagOut.get(JAVA_INT, 0)
            if (tag != MacosAclExtendedDeny) return@use false
          }
          true
        } finally {
          aclFreeHandle.invokeWithArguments(aclPtr)
        }
      } finally {
        closeHandle.invokeWithArguments(fd)
      }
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
