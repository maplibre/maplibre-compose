package org.maplibre.compose.map.internal.desktop.skiko

import java.awt.Component
import java.awt.Container
import java.awt.Window
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap
import javax.swing.SwingUtilities
import org.maplibre.compose.map.internal.BridgeUnavailableException
import org.maplibre.compose.map.internal.MapHostException

/**
 * Reaches into Compose Desktop's Skiko internals for the GPU objects it does not expose.
 *
 * Every reflective access in MapLibre Compose lives in this file.
 */
internal object SkikoReflection {
  // Cache metadata, never field values: Skiko replaces contexts during a window's lifetime.
  // ClassValue also lets a disposed class loader release its cached reflective members.
  private val fieldCache =
    object : ClassValue<ConcurrentHashMap<String, Field>>() {
      override fun computeValue(type: Class<*>) = ConcurrentHashMap<String, Field>()
    }

  const val SkiaLayerClass = "org.jetbrains.skiko.SkiaLayer"
  const val ComposeWindowClass = "androidx.compose.ui.awt.ComposeWindow"
  const val RenderApiFallbackManagerClass = "org.jetbrains.skiko.renderer.RenderApiFallbackManager"
  const val FrameDriverClass = "org.jetbrains.skiko.renderer.FrameDriver"
  const val FrameProducerClass = "org.jetbrains.skiko.renderer.FrameProducer"
  const val MetalRendererClass = "org.jetbrains.skiko.renderer.MetalRenderer"
  const val Direct3dRendererClass = "org.jetbrains.skiko.renderer.Direct3DRenderer"
  const val LinuxOpenGlRendererClass = "org.jetbrains.skiko.renderer.LinuxOpenGLRenderer"
  const val LinuxOpenGlRendererHelpersClass = "org.jetbrains.skiko.renderer.LinuxOpenGLRendererKt"
  const val AwtLinuxDrawingSurfaceHelpersClass = "org.jetbrains.skiko.AWTLinuxDrawingSurfaceKt"

  /** Finds only the Skia layer owned by [window], once that window is displayable. */
  fun findSkiaLayer(window: Window): Any? {
    if (!window.isDisplayable) return null
    return findSkiaLayerComponent(window) ?: findComposeWindowSkiaLayer(window)
  }

  /** Returns Skiko's native top-level window handle once [window] is displayable. */
  fun findNativeWindowHandle(window: Window): Long? = onEdt {
    val layer = findSkiaLayer(window) ?: return@onEdt null
    (layer.invokeNoArg("getWindowHandle") as? Long)?.takeIf { it != 0L }
  }

  fun requireRenderer(layer: Any, expectedClass: String): Any {
    val frameDriverManager =
      layer.getField("frameDriverManager")
        ?: throw MapHostException("$SkiaLayerClass.frameDriverManager was null")
    val frameDriver =
      frameDriverManager.getField("current")
        ?: throw MapHostException("$RenderApiFallbackManagerClass.current was null")
    val producer =
      frameDriver.getField("producer")
        ?: throw MapHostException("$FrameDriverClass.producer was null")
    val renderer =
      producer.getField("renderer")
        ?: throw MapHostException("$FrameProducerClass.renderer was null")
    if (!Class.forName(expectedClass).isAssignableFrom(renderer.javaClass)) {
      throw BridgeUnavailableException(
        "Skiko renderer was ${renderer.javaClass.name}, expected $expectedClass. " +
          "Compose is probably rendering with a different backend than the map host assumed.",
      )
    }
    return renderer
  }

  /**
   * The monitor Skiko holds while Metal or Direct3D replays and submits a frame, or null when Skiko
   * has no active renderer of [rendererClass] (such as before initialization or under another
   * render API).
   */
  fun findRenderLock(layer: Any, rendererClass: String): Any? {
    val renderer = findRenderer(layer) ?: return null
    if (!Class.forName(rendererClass).isAssignableFrom(renderer.javaClass)) return null
    return renderer.getField("drawLock")
      ?: throw MapHostException("$rendererClass.drawLock was null")
  }

  private fun findRenderer(layer: Any): Any? {
    val frameDriverManager = layer.getField("frameDriverManager") ?: return null
    val frameDriver = frameDriverManager.getField("current") ?: return null
    val producer = frameDriver.getField("producer") ?: return null
    return producer.getField("renderer")
  }

  /**
   * The `ID3D12Device` Compose renders with on Windows. Returns null before Skiko has initialized
   * its device or after disposal.
   */
  fun findDirect3DDevice(renderer: Any): Long? {
    val ptr = renderer.getField("device") as? Long ?: return null
    if (ptr == 0L) return null
    return (renderer.invokeDeclaredLong("getDirectXDevice", ptr) as? Long)?.takeIf { it != 0L }
  }

  /**
   * The `id<MTLDevice>` Compose renders with on macOS; MapLibre must allocate its texture on the
   * same device Skia samples from. Skiko's `MetalDevice` value class inlines to a `long`, but the
   * boxed shape is handled too.
   *
   * Null before Skiko has created it or after disposal, which the caller reports as a context that
   * does not exist yet rather than as a failure.
   */
  fun findMetalDevice(renderer: Any): Long? {
    val device = renderer.getField("_device") ?: return null
    val ptr =
      when (device) {
        is Long -> device
        else ->
          device.getField("ptr") as? Long
            ?: device.invokeNoArg("getPtr") as? Long
            ?: throw MapHostException(
              "${device.javaClass.name} did not expose the Skiko MetalDevice pointer",
            )
      }
    if (ptr == 0L) return null
    return (renderer.invokeDeclaredLong("getMtlDevice", ptr) as? Long)?.takeIf { it != 0L }
  }

  /** Runs [block] on the AWT event thread, where Skiko's internals are safe to touch. */
  fun <T> onEdt(block: () -> T): T {
    if (SwingUtilities.isEventDispatchThread()) return block()
    var result: Result<T>? = null
    SwingUtilities.invokeAndWait { result = runCatching(block) }
    return checkNotNull(result) { "EDT action did not execute" }.getOrThrow()
  }

  private fun findSkiaLayerComponent(window: Window): Any? =
    window.walkComponents().firstOrNull { isSkiaLayer(it) }

  private fun findComposeWindowSkiaLayer(window: Window): Any? {
    if (window.javaClass.name != ComposeWindowClass) return null
    return runCatching {
      val composePanel = window.getField("composePanel") ?: return@runCatching null
      val content =
        composePanel.invokeDeclaredNoArg("getContentComponent") ?: return@runCatching null
      if (isSkiaLayer(content)) content
      else (content as? Component)?.walkComponents()?.firstOrNull { isSkiaLayer(it) }
    }
      .getOrNull()
  }

  private fun isSkiaLayer(value: Any): Boolean = Class.forName(SkiaLayerClass).isInstance(value)

  private fun Component.walkComponents(): Sequence<Component> = sequence {
    yield(this@walkComponents)
    if (this@walkComponents is Container) {
      for (child in components) yieldAll(child.walkComponents())
    }
  }

  fun Any.invokeNoArg(name: String): Any? = javaClass.getMethod(name).invoke(this)

  fun Any.invokeDeclaredNoArg(name: String): Any? =
    javaClass.findMethod(name).let {
      it.isAccessible = true
      it.invoke(this)
    }

  fun Any.invokeDeclaredLong(name: String, arg: Long): Any? =
    javaClass.findMethod(name, Long::class.javaPrimitiveType!!).let {
      it.isAccessible = true
      it.invoke(this, arg)
    }

  fun Any.getField(name: String): Any? =
    javaClass.findField(name).let {
      it.isAccessible = true
      it.get(this)
    }

  fun Class<*>.staticInvoke(name: String, vararg args: Any?): Any? {
    val method =
      methods.firstOrNull { it.name == name && it.parameterCount == args.size }
        ?: throw NoSuchMethodException("$name/${args.size} on ${this.name}")
    return method.invoke(null, *args)
  }

  fun Class<*>.findField(name: String): Field {
    val cache = fieldCache.get(this)
    cache[name]?.let {
      return it
    }
    return cache.computeIfAbsent(name) { findUncachedField(it) }
  }

  private fun Class<*>.findUncachedField(name: String): Field {
    var current: Class<*>? = this
    while (current != null) {
      try {
        return current.getDeclaredField(name)
      } catch (_: NoSuchFieldException) {
        current = current.superclass
      }
    }
    throw NoSuchFieldException("${this.name}.$name")
  }

  fun Class<*>.findMethod(name: String, vararg parameterTypes: Class<*>): Method {
    var current: Class<*>? = this
    while (current != null) {
      try {
        return current.getDeclaredMethod(name, *parameterTypes)
      } catch (_: NoSuchMethodException) {
        current = current.superclass
      }
    }
    throw NoSuchMethodException("${this.name}.$name(${parameterTypes.joinToString { it.name }})")
  }
}
