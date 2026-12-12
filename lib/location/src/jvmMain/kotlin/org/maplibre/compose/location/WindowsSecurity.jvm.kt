package org.maplibre.compose.location

import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemoryLayout
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_CHAR
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.invoke.MethodHandle
import java.nio.file.Path

/**
 * Current process user identity on Windows: both the numeric SID string (`S-1-5-...`) and the SDDL
 * trustee token that Windows formats for that SID (such as `"LA"` for the built-in local
 * Administrator account `S-1-5-21-...-500`).
 */
internal data class WindowsOwner(
  val sid: String,
  val sddlToken: String = sid,
)

/**
 * Direct Win32 FFM bindings for creating protected-DACL directories and inspecting native security
 * descriptors in memory (avoiding external processes, temp files, and OpenJDK ACL view omissions).
 */
internal object WindowsSecurity {
  private const val TokenQuery = 0x0008
  private const val TokenUser = 1
  private const val SddlRevision1 = 1
  private const val SeFileObject = 1
  private const val OwnerSecurityInformation = 0x00000001
  private const val DaclSecurityInformation = 0x00000004
  private const val ErrorSuccess = 0
  private const val ErrorAlreadyExists = 183
  private const val ErrorInsufficientBuffer = 122

  private val linker: Linker = Linker.nativeLinker()
  private val kernel32: SymbolLookup by lazy {
    SymbolLookup.libraryLookup("kernel32.dll", Arena.global())
  }
  private val advapi32: SymbolLookup by lazy {
    SymbolLookup.libraryLookup("advapi32.dll", Arena.global())
  }

  private val callStateLayout by lazy { Linker.Option.captureStateLayout() }
  private val getLastErrorHandle by lazy {
    callStateLayout.varHandle(MemoryLayout.PathElement.groupElement("GetLastError"))
  }
  private val captureLastError by lazy { Linker.Option.captureCallState("GetLastError") }

  private val securityAttributesLayout: MemoryLayout =
    if (ADDRESS.byteSize() == 8L) {
      MemoryLayout.structLayout(
        JAVA_INT.withName("nLength"),
        MemoryLayout.paddingLayout(4),
        ADDRESS.withName("lpSecurityDescriptor"),
        JAVA_INT.withName("bInheritHandle"),
        MemoryLayout.paddingLayout(4),
      )
    } else {
      MemoryLayout.structLayout(
        JAVA_INT.withName("nLength"),
        ADDRESS.withName("lpSecurityDescriptor"),
        JAVA_INT.withName("bInheritHandle"),
      )
    }
  private val sdOffset: Long =
    securityAttributesLayout.byteOffset(
      MemoryLayout.PathElement.groupElement("lpSecurityDescriptor"),
    )
  private val inheritOffset: Long =
    securityAttributesLayout.byteOffset(MemoryLayout.PathElement.groupElement("bInheritHandle"))

  private val getCurrentProcess: MethodHandle by lazy {
    downcall(kernel32, "GetCurrentProcess", FunctionDescriptor.of(ADDRESS))
  }
  private val closeHandle: MethodHandle by lazy {
    downcall(kernel32, "CloseHandle", FunctionDescriptor.of(JAVA_INT, ADDRESS))
  }
  private val localFree: MethodHandle by lazy {
    downcall(kernel32, "LocalFree", FunctionDescriptor.of(ADDRESS, ADDRESS))
  }
  private val createDirectoryW: MethodHandle by lazy {
    downcall(
      kernel32,
      "CreateDirectoryW",
      FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS),
      captureLastError,
    )
  }
  private val openProcessToken: MethodHandle by lazy {
    downcall(
      advapi32,
      "OpenProcessToken",
      FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, ADDRESS),
      captureLastError,
    )
  }
  private val getTokenInformation: MethodHandle by lazy {
    downcall(
      advapi32,
      "GetTokenInformation",
      FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, ADDRESS, JAVA_INT, ADDRESS),
      captureLastError,
    )
  }
  private val convertSidToStringSidW: MethodHandle by lazy {
    downcall(
      advapi32,
      "ConvertSidToStringSidW",
      FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS),
      captureLastError,
    )
  }
  private val convertStringSecurityDescriptorToSecurityDescriptorW: MethodHandle by lazy {
    downcall(
      advapi32,
      "ConvertStringSecurityDescriptorToSecurityDescriptorW",
      FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, ADDRESS, ADDRESS),
      captureLastError,
    )
  }
  private val getNamedSecurityInfoW: MethodHandle by lazy {
    downcall(
      advapi32,
      "GetNamedSecurityInfoW",
      FunctionDescriptor.of(
        JAVA_INT,
        ADDRESS,
        JAVA_INT,
        JAVA_INT,
        ADDRESS,
        ADDRESS,
        ADDRESS,
        ADDRESS,
        ADDRESS,
      ),
    )
  }
  private val convertSecurityDescriptorToStringSecurityDescriptorW: MethodHandle by lazy {
    downcall(
      advapi32,
      "ConvertSecurityDescriptorToStringSecurityDescriptorW",
      FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT, ADDRESS, ADDRESS),
      captureLastError,
    )
  }

  /** Returns the current process owner's canonical SID and SDDL trustee token. */
  fun currentProcessOwner(): WindowsOwner {
    val sid = currentProcessOwnerSid()
    return WindowsOwner(sid = sid, sddlToken = ownerSddlTokenForSid(sid))
  }

  /**
   * Returns the SDDL trustee token that Windows emits for [ownerSid] (for example `"LA"` when the
   * current user is the built-in local Administrator `S-1-5-21-...-500`, `"S-1-5-18"` for
   * LocalSystem, or the numeric SID itself for standard accounts).
   */
  fun ownerSddlTokenForSid(ownerSid: String): String =
    Arena.ofConfined().use { arena ->
      val callState = arena.allocate(callStateLayout)
      val canonicalOwner = canonicalizeWindowsSid(ownerSid)
      val inputSddl = "O:$canonicalOwner"
      val sdOut = arena.allocate(ADDRESS)
      val toSd =
        convertStringSecurityDescriptorToSecurityDescriptorW.invokeWithArguments(
          callState,
          arena.allocateWideString(inputSddl),
          SddlRevision1,
          sdOut,
          MemorySegment.NULL,
        ) as Int
      check(toSd != 0) {
        "ConvertStringSecurityDescriptorToSecurityDescriptorW failed with Win32 error " +
          "${lastError(callState)} for SDDL '$inputSddl'."
      }
      val sdPtr = sdOut.get(ADDRESS, 0)
      try {
        val stringOut = arena.allocate(ADDRESS)
        val toString =
          convertSecurityDescriptorToStringSecurityDescriptorW.invokeWithArguments(
            callState,
            sdPtr,
            SddlRevision1,
            OwnerSecurityInformation,
            stringOut,
            MemorySegment.NULL,
          ) as Int
        check(toString != 0) {
          "ConvertSecurityDescriptorToStringSecurityDescriptorW failed with Win32 error " +
            "${lastError(callState)} for owner '$canonicalOwner'."
        }
        val stringPtr = stringOut.get(ADDRESS, 0)
        try {
          val roundTripped = readWideString(stringPtr).trim()
          check(roundTripped.startsWith("O:", ignoreCase = true)) {
            "Unexpected owner SDDL round-trip '$roundTripped' for '$canonicalOwner'."
          }
          canonicalizeWindowsSid(roundTripped.substring(2))
        } finally {
          localFree.invokeWithArguments(stringPtr)
        }
      } finally {
        localFree.invokeWithArguments(sdPtr)
      }
    }

  /** Returns the current process token's canonical user SID string (e.g. `S-1-5-21-...`). */
  fun currentProcessOwnerSid(): String =
    Arena.ofConfined().use { arena ->
      val callState = arena.allocate(callStateLayout)
      val processHandle = getCurrentProcess.invokeWithArguments() as MemorySegment
      val tokenOut = arena.allocate(ADDRESS)
      val opened =
        openProcessToken.invokeWithArguments(callState, processHandle, TokenQuery, tokenOut) as Int
      check(opened != 0) {
        "OpenProcessToken failed with Win32 error ${lastError(callState)}."
      }
      val token = tokenOut.get(ADDRESS, 0)
      try {
        val returnLength = arena.allocate(JAVA_INT)
        val probeOk =
          getTokenInformation.invokeWithArguments(
            callState,
            token,
            TokenUser,
            MemorySegment.NULL,
            0,
            returnLength,
          ) as Int
        val probeErr = lastError(callState)
        check(probeOk != 0 || probeErr == ErrorInsufficientBuffer) {
          "GetTokenInformation(TokenUser) size probe failed with Win32 error $probeErr."
        }
        val size = returnLength.get(JAVA_INT, 0)
        check(size > 0) { "GetTokenInformation(TokenUser) returned invalid buffer size $size." }
        val buffer = arena.allocate(size.toLong(), ADDRESS.byteAlignment())
        val ok =
          getTokenInformation.invokeWithArguments(
            callState,
            token,
            TokenUser,
            buffer,
            size,
            returnLength,
          ) as Int
        check(ok != 0) {
          "GetTokenInformation(TokenUser) failed with Win32 error ${lastError(callState)}."
        }
        // TOKEN_USER starts with SID_AND_ATTRIBUTES { PSID Sid; DWORD Attributes; }.
        val sidPtr = buffer.get(ADDRESS, 0)
        val sidStringOut = arena.allocate(ADDRESS)
        val converted =
          convertSidToStringSidW.invokeWithArguments(callState, sidPtr, sidStringOut) as Int
        check(converted != 0) {
          "ConvertSidToStringSidW failed with Win32 error ${lastError(callState)}."
        }
        val sidStringPtr = sidStringOut.get(ADDRESS, 0)
        try {
          canonicalizeWindowsSid(readWideString(sidStringPtr))
        } finally {
          localFree.invokeWithArguments(sidStringPtr)
        }
      } finally {
        closeHandle.invokeWithArguments(token)
      }
    }

  /**
   * Atomically creates [dir] with a protected DACL (`SE_DACL_PROTECTED`) granting full control only
   * to [ownerSid], `SYSTEM` (`S-1-5-18`), and `Administrators` (`S-1-5-32-544`).
   *
   * @return `true` if this call created [dir], or `false` if it already existed.
   */
  fun createProtectedDirectory(dir: Path, ownerSid: String): Boolean =
    Arena.ofConfined().use { arena ->
      val callState = arena.allocate(callStateLayout)
      val canonicalOwner = canonicalizeWindowsSid(ownerSid)
      val sddl = "D:P(A;OICI;FA;;;$canonicalOwner)(A;OICI;FA;;;S-1-5-18)(A;OICI;FA;;;S-1-5-32-544)"
      val sdOut = arena.allocate(ADDRESS)
      val converted =
        convertStringSecurityDescriptorToSecurityDescriptorW.invokeWithArguments(
          callState,
          arena.allocateWideString(sddl),
          SddlRevision1,
          sdOut,
          MemorySegment.NULL,
        ) as Int
      check(converted != 0) {
        "ConvertStringSecurityDescriptorToSecurityDescriptorW failed with Win32 error " +
          "${lastError(callState)} for SDDL '$sddl'."
      }
      val sdPtr = sdOut.get(ADDRESS, 0)
      try {
        val sa = arena.allocate(securityAttributesLayout)
        sa.set(JAVA_INT, 0L, securityAttributesLayout.byteSize().toInt())
        sa.set(ADDRESS, sdOffset, sdPtr)
        sa.set(JAVA_INT, inheritOffset, 0)

        val created =
          createDirectoryW.invokeWithArguments(
            callState,
            arena.allocateWideString(toWindowsExtendedPath(dir)),
            sa,
          ) as Int
        if (created != 0) return@use true
        val err = lastError(callState)
        if (err == ErrorAlreadyExists) return@use false
        error(
          "CreateDirectoryW failed with Win32 error $err for '${dir.toAbsolutePath()}'.",
        )
      } finally {
        localFree.invokeWithArguments(sdPtr)
      }
    }

  /** Reads the native owner + DACL SDDL string for [path] directly in memory. */
  fun readOwnerAndDaclSddl(path: Path): String =
    Arena.ofConfined().use { arena ->
      val callState = arena.allocate(callStateLayout)
      val sdOut = arena.allocate(ADDRESS)
      val info = OwnerSecurityInformation or DaclSecurityInformation
      val status =
        getNamedSecurityInfoW.invokeWithArguments(
          arena.allocateWideString(toWindowsExtendedPath(path)),
          SeFileObject,
          info,
          MemorySegment.NULL,
          MemorySegment.NULL,
          MemorySegment.NULL,
          MemorySegment.NULL,
          sdOut,
        ) as Int
      check(status == ErrorSuccess) {
        "GetNamedSecurityInfoW failed with Win32 error $status for '${path.toAbsolutePath()}'."
      }
      val sdPtr = sdOut.get(ADDRESS, 0)
      try {
        val sddlOut = arena.allocate(ADDRESS)
        val converted =
          convertSecurityDescriptorToStringSecurityDescriptorW.invokeWithArguments(
            callState,
            sdPtr,
            SddlRevision1,
            info,
            sddlOut,
            MemorySegment.NULL,
          ) as Int
        check(converted != 0) {
          "ConvertSecurityDescriptorToStringSecurityDescriptorW failed with Win32 error " +
            "${lastError(callState)} for '${path.toAbsolutePath()}'."
        }
        val sddlPtr = sddlOut.get(ADDRESS, 0)
        try {
          readWideString(sddlPtr)
        } finally {
          localFree.invokeWithArguments(sddlPtr)
        }
      } finally {
        localFree.invokeWithArguments(sdPtr)
      }
    }

  /**
   * Converts an absolute Windows [path] into an extended-length (`\\?\` / `\\?\UNC\`) Win32 path
   * after verifying that no path component has trailing dots or spaces (which standard Win32
   * normalization strips while `\\?\` paths treat literally, preventing divergence between Java NIO
   * and direct Win32 calls).
   */
  fun toWindowsExtendedPath(path: Path): String =
    toWindowsExtendedPathString(path.toAbsolutePath().normalize().toString())

  internal fun toWindowsExtendedPathString(normalizedPath: String): String {
    val windowsPath = normalizedPath.replace('/', '\\')
    validateWindowsPathComponents(windowsPath)
    return when {
      windowsPath.startsWith("\\\\?\\") || windowsPath.startsWith("\\\\.\\") -> windowsPath
      windowsPath.startsWith("\\\\") -> "\\\\?\\UNC\\" + windowsPath.removePrefix("\\\\")
      else -> "\\\\?\\$windowsPath"
    }
  }

  private fun validateWindowsPathComponents(windowsPath: String) {
    val body =
      when {
        windowsPath.startsWith("\\\\?\\UNC\\") -> windowsPath.removePrefix("\\\\?\\UNC\\")
        windowsPath.startsWith("\\\\?\\") -> windowsPath.removePrefix("\\\\?\\")
        windowsPath.startsWith("\\\\.\\") -> windowsPath.removePrefix("\\\\.\\")
        windowsPath.startsWith("\\\\") -> windowsPath.removePrefix("\\\\")
        else -> windowsPath
      }
    for (segment in body.split('\\')) {
      if (segment.isEmpty()) continue
      if (segment.length == 2 && segment[1] == ':') continue
      require(segment != "." && segment != "..") {
        "Windows path must be normalized (contains '$segment'): '$windowsPath'"
      }
      require(!segment.endsWith('.') && !segment.endsWith(' ')) {
        "Ambiguous Windows path component '$segment' (trailing dot or space): '$windowsPath'"
      }
    }
  }

  private fun downcall(
    lookup: SymbolLookup,
    symbol: String,
    descriptor: FunctionDescriptor,
    vararg options: Linker.Option,
  ): MethodHandle {
    val address =
      lookup.find(symbol).orElseThrow { IllegalStateException("Win32 symbol '$symbol' not found.") }
    return linker.downcallHandle(address, descriptor, *options)
  }

  private fun lastError(callState: MemorySegment): Int =
    getLastErrorHandle.get(callState, 0L) as Int

  private fun Arena.allocateWideString(value: String): MemorySegment {
    val segment = allocate(JAVA_CHAR, (value.length + 1).toLong())
    for (i in value.indices) {
      segment.setAtIndex(JAVA_CHAR, i.toLong(), value[i])
    }
    segment.setAtIndex(JAVA_CHAR, value.length.toLong(), '\u0000')
    return segment
  }

  private fun readWideString(ptr: MemorySegment): String {
    val view = ptr.reinterpret(Long.MAX_VALUE)
    val sb = StringBuilder()
    var i = 0L
    while (true) {
      val ch = view.getAtIndex(JAVA_CHAR, i)
      if (ch == '\u0000') break
      sb.append(ch)
      i++
    }
    return sb.toString()
  }
}
