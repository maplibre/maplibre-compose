package org.maplibre.compose.map.internal.desktop.bridge

import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout
import java.util.concurrent.ConcurrentHashMap
import org.maplibre.nativeffi.NativePointer

/**
 * Minimal Objective-C runtime bridge for macOS desktop hosts and haptics, built on the JDK
 * foreign-function API.
 */
internal object ObjectiveC {
  private const val SharedEventWaitTimeoutMs = 10_000L

  private val linker = Linker.nativeLinker()
  private val libobjc = SymbolLookup.libraryLookup("/usr/lib/libobjc.A.dylib", Arena.global())
  private val objcMsgSend = libobjc.find("objc_msgSend").orElseThrow()

  private val retainHandle =
    linker.downcallHandle(
      libobjc.find("objc_retain").orElseThrow(),
      FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS),
    )
  private val releaseHandle =
    linker.downcallHandle(
      libobjc.find("objc_release").orElseThrow(),
      FunctionDescriptor.ofVoid(ValueLayout.ADDRESS),
    )
  private val autoreleasePoolPushHandle =
    linker.downcallHandle(
      libobjc.find("objc_autoreleasePoolPush").orElseThrow(),
      FunctionDescriptor.of(ValueLayout.ADDRESS),
    )
  private val autoreleasePoolPopHandle =
    linker.downcallHandle(
      libobjc.find("objc_autoreleasePoolPop").orElseThrow(),
      FunctionDescriptor.ofVoid(ValueLayout.ADDRESS),
    )
  private val getClassHandle =
    linker.downcallHandle(
      libobjc.find("objc_getClass").orElseThrow(),
      FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS),
    )
  private val selRegisterNameHandle =
    linker.downcallHandle(
      libobjc.find("sel_registerName").orElseThrow(),
      FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS),
    )
  private val msgSendPointerHandle =
    linker.downcallHandle(
      objcMsgSend,
      FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS),
    )
  private val msgSendPointerArgHandle =
    linker.downcallHandle(
      objcMsgSend,
      FunctionDescriptor.of(
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
      ),
    )
  private val msgSendVoidLongLongHandle =
    linker.downcallHandle(
      objcMsgSend,
      FunctionDescriptor.ofVoid(
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_LONG,
        ValueLayout.JAVA_LONG,
      ),
    )
  private val msgSendByteLongLongHandle =
    linker.downcallHandle(
      objcMsgSend,
      FunctionDescriptor.of(
        ValueLayout.JAVA_BYTE,
        ValueLayout.ADDRESS,
        ValueLayout.ADDRESS,
        ValueLayout.JAVA_LONG,
        ValueLayout.JAVA_LONG,
      ),
    )

  private val selectors = ConcurrentHashMap<String, MemorySegment>()
  private val classes = ConcurrentHashMap<String, MemorySegment>()
  private val frameworks = ConcurrentHashMap<String, SymbolLookup>()

  fun retain(pointer: NativePointer): NativePointer {
    if (pointer.isNull) return NativePointer.NULL_POINTER
    val retained =
      retainHandle.invokeExact(MemorySegment.ofAddress(pointer.address)) as MemorySegment
    return NativePointer.ofAddress(retained.address())
  }

  fun release(pointer: NativePointer) {
    if (!pointer.isNull) release(pointer.address)
  }

  fun release(objectAddress: Long) {
    if (objectAddress != 0L) {
      releaseHandle.invokeExact(MemorySegment.ofAddress(objectAddress))
    }
  }

  /** Runs [action] inside an autorelease pool on the calling thread. */
  inline fun <T> runInAutoreleasePool(action: () -> T): T {
    val pool = pushAutoreleasePool()
    return try {
      action()
    } finally {
      popAutoreleasePool(pool)
    }
  }

  @PublishedApi
  internal fun pushAutoreleasePool(): MemorySegment =
    autoreleasePoolPushHandle.invokeExact() as MemorySegment

  @PublishedApi
  internal fun popAutoreleasePool(pool: MemorySegment) {
    autoreleasePoolPopHandle.invokeExact(pool)
  }

  fun sendPointer(receiver: Long, selectorName: String): Long {
    check(receiver != 0L) { "Objective-C receiver is null" }
    val result =
      msgSendPointerHandle.invokeExact(MemorySegment.ofAddress(receiver), selector(selectorName))
        as MemorySegment
    return result.address()
  }

  fun sendPointer(receiver: Long, selectorName: String, argument: Long): Long {
    check(receiver != 0L) { "Objective-C receiver is null" }
    val result =
      msgSendPointerArgHandle.invokeExact(
        MemorySegment.ofAddress(receiver),
        selector(selectorName),
        MemorySegment.ofAddress(argument),
      ) as MemorySegment
    return result.address()
  }

  fun sendClassPointer(className: String, selectorName: String): Long {
    val result =
      msgSendPointerHandle.invokeExact(cls(className), selector(selectorName)) as MemorySegment
    return result.address()
  }

  fun nsString(value: String): Long =
    Arena.ofConfined().use { arena ->
      val result =
        msgSendPointerArgHandle.invokeExact(
          cls("NSString"),
          selector("stringWithUTF8String:"),
          arena.allocateFrom(value),
        ) as MemorySegment
      result.address()
    }

  fun utf8String(nsString: Long): String? {
    if (nsString == 0L) return null
    val utf8 = sendPointer(nsString, "UTF8String")
    return if (utf8 == 0L) null
    else MemorySegment.ofAddress(utf8).reinterpret(Long.MAX_VALUE).getString(0)
  }

  fun sendVoid(receiver: Long, selectorName: String, first: Long, second: Long) {
    check(receiver != 0L) { "Objective-C receiver is null" }
    msgSendVoidLongLongHandle.invokeExact(
      MemorySegment.ofAddress(receiver),
      selector(selectorName),
      first,
      second,
    )
  }

  fun waitForSharedEvent(eventAddress: Long, value: Long) {
    require(eventAddress != 0L) { "Metal shared event pointer must not be null" }
    val signaled =
      msgSendByteLongLongHandle.invokeExact(
        MemorySegment.ofAddress(eventAddress),
        selector("waitUntilSignaledValue:timeoutMS:"),
        value,
        SharedEventWaitTimeoutMs,
      ) as Byte
    check(signaled != 0.toByte()) {
      "Timed out waiting for Metal shared event value $value after ${SharedEventWaitTimeoutMs}ms"
    }
  }

  private fun selector(name: String): MemorySegment =
    selectors.computeIfAbsent(name) {
      Arena.ofConfined().use { arena ->
        selRegisterNameHandle.invokeExact(arena.allocateFrom(name)) as MemorySegment
      }
    }

  private fun cls(name: String): MemorySegment =
    classes.computeIfAbsent(name) {
      loadFrameworkForClass(name)
      Arena.ofConfined().use { arena ->
        val value = getClassHandle.invokeExact(arena.allocateFrom(name)) as MemorySegment
        check(value.address() != 0L) { "Objective-C class not found: $name" }
        value
      }
    }

  private fun loadFrameworkForClass(className: String) {
    val framework =
      when {
        className.startsWith("MTL") -> "Metal"
        className == "NSHapticFeedbackManager" -> "AppKit"
        else -> "Foundation"
      }
    frameworks.computeIfAbsent(framework) {
      SymbolLookup.libraryLookup(
        "/System/Library/Frameworks/$framework.framework/$framework",
        Arena.global(),
      )
    }
  }
}
