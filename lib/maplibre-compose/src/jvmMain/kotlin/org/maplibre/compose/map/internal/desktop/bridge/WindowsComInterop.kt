package org.maplibre.compose.map.internal.desktop.bridge

import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemoryLayout
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout
import org.lwjgl.system.MemoryUtil.NULL

/**
 * COM and Win32 calls the Direct3D interop objects share, made through the JDK's foreign function
 * API.
 *
 * COM methods are called by vtable index. Indices are unchecked: a wrong index calls the wrong
 * method rather than failing.
 */
internal object WindowsComInterop {
  const val GENERIC_ALL = 0x10000000
  const val IUnknownQueryInterfaceIndex = 0
  const val IUnknownReleaseIndex = 2

  val linker: Linker = Linker.nativeLinker()

  // Looked up on first use, so that loading this object never touches kernel32 off Windows.
  private val closeHandle by lazy {
    linker.downcallHandle(
      SymbolLookup.libraryLookup("kernel32", Arena.global()).findOrThrow("CloseHandle"),
      FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS),
    )
  }

  /** Closes the Win32 [handle], unless it is null. */
  fun closeWin32Handle(handle: Long) {
    if (handle != NULL) closeHandle.invokeWithArguments(address(handle))
  }

  /** Calls `IUnknown::Release` on [instance], unless it is null. */
  fun releaseCom(instance: Long) {
    if (instance != NULL) invokeInt(comMethod(instance, IUnknownReleaseIndex), address(instance))
  }

  /** The [vtableIndex]th entry of [instance]'s COM vtable. */
  fun comMethod(instance: Long, vtableIndex: Int): MemorySegment {
    val vtable = address(instance).reinterpret(Long.SIZE_BYTES.toLong()).get(ValueLayout.ADDRESS, 0)
    return vtable
      .reinterpret((vtableIndex + 1L) * Long.SIZE_BYTES)
      .get(ValueLayout.ADDRESS, vtableIndex * Long.SIZE_BYTES.toLong())
  }

  /**
   * Calls the `HRESULT`-returning [function] and throws if the result is a failure code, naming
   * [operation].
   */
  fun invokeHResult(operation: String, function: MemorySegment, vararg args: Any) {
    val hr = invokeInt(function, *args)
    check(hr >= 0) { "$operation failed with HRESULT 0x${hr.toUInt().toString(16)}" }
  }

  /**
   * Calls [function], which returns a 32-bit integer. Each [Int] argument is passed as a C `int`
   * and each [MemorySegment] as a pointer; a mismatch with the native signature corrupts the call
   * rather than failing.
   */
  fun invokeInt(function: MemorySegment, vararg args: Any): Int {
    val layouts =
      args.map<Any, MemoryLayout> {
        when (it) {
          is Int -> ValueLayout.JAVA_INT
          is MemorySegment -> ValueLayout.ADDRESS
          else -> error("Unsupported native argument type: ${it::class}")
        }
      }
    val descriptor = FunctionDescriptor.of(ValueLayout.JAVA_INT, *layouts.toTypedArray())
    return linker.downcallHandle(function, descriptor).invokeWithArguments(*args) as Int
  }

  /** A pointer to [value]. */
  fun address(value: Long): MemorySegment = MemorySegment.ofAddress(value)

  /** A `GUID` allocated in [arena]. [data4] holds its eight trailing bytes. */
  fun iid(arena: Arena, data1: Int, data2: Int, data3: Int, vararg data4: Int): MemorySegment {
    val guid = arena.allocate(16)
    guid.set(ValueLayout.JAVA_INT, 0, data1)
    guid.set(ValueLayout.JAVA_SHORT, 4, data2.toShort())
    guid.set(ValueLayout.JAVA_SHORT, 6, data3.toShort())
    data4.forEachIndexed { index, value ->
      guid.set(ValueLayout.JAVA_BYTE, 8L + index, value.toByte())
    }
    return guid
  }
}
