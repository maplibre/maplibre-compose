package org.maplibre.compose.map.internal.desktop.skiko

import java.lang.reflect.Modifier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.maplibre.compose.map.internal.BridgeUnavailableException
import org.maplibre.compose.map.internal.MapHostException

/**
 * Pins the Compose Desktop and Skiko internals the default host reflects into, so that a Compose
 * upgrade that moves one fails here rather than as a blank map at runtime. Only existence is
 * asserted, so this runs headlessly on any platform whichever backend that platform uses.
 *
 * A failure means Compose or Skiko moved something and `SkikoReflection` needs updating to match.
 */
class SkikoReflectionContractTest {

  @Test
  fun `field reads observe a replaced value`() {
    val target = InheritedTarget()
    with(SkikoReflection) {
      assertEquals("initial", target.getField("context"))
      target.replaceContext("replacement")
      assertEquals("replacement", target.getField("context"))
    }
  }

  @Test
  fun `a renderer of another class than the host expects makes the bridge unavailable`() {
    val renderer = StringBuilder()
    val layer = FakeLayer(FakeDriverManager(FakeDriver(FakeProducer(renderer))))

    assertSame(renderer, SkikoReflection.requireRenderer(layer, "java.lang.CharSequence"))
    assertFailsWith<BridgeUnavailableException> {
      SkikoReflection.requireRenderer(layer, "java.lang.Number")
    }
  }

  @Test
  fun `static invocation accepts the null result of a void method`() {
    StaticTarget.called = false
    assertNull(with(SkikoReflection) { StaticTarget::class.java.staticInvoke("record") })
    assertTrue(StaticTarget.called)
  }

  @Test
  fun `SkiaLayer exposes the frame driver manager and backing layer the host needs`() {
    val skiaLayer = Class.forName(SkikoReflection.SkiaLayerClass)
    assertField(skiaLayer, "frameDriverManager")
    assertMethod(skiaLayer, "getWindowHandle")
    assertField(skiaLayer, "backedLayer")
  }

  @Test
  fun `ComposeWindow exposes the panel the host walks to find the layer`() {
    assertField(Class.forName(SkikoReflection.ComposeWindowClass), "composePanel")
  }

  @Test
  fun `the frame pipeline exposes the active backend renderer`() {
    assertField(Class.forName(SkikoReflection.RenderApiFallbackManagerClass), "current")
    assertField(Class.forName(SkikoReflection.FrameDriverClass), "producer")
    assertField(Class.forName(SkikoReflection.FrameProducerClass), "renderer")
  }

  @Test
  fun `the Linux OpenGL renderer exposes its native and Skia contexts`() {
    val renderer = Class.forName(SkikoReflection.LinuxOpenGlRendererClass)
    assertField(renderer, "context")
    assertField(renderer, "glContext")
  }

  @Test
  fun `the Direct3D renderer exposes its device context render lock and native getter`() {
    val renderer = Class.forName(SkikoReflection.Direct3dRendererClass)
    assertField(renderer, "device")
    assertField(renderer, "context")
    assertField(renderer, "drawLock")
    assertLongMethod(renderer, "getDirectXDevice")
  }

  @Test
  fun `the Metal renderer exposes its device context render lock and native getter`() {
    val renderer = Class.forName(SkikoReflection.MetalRendererClass)
    assertField(renderer, "_device")
    assertField(renderer, "context")
    assertField(renderer, "drawLock")
    assertLongMethod(renderer, "getMtlDevice")
  }

  @Test
  fun `the Linux drawing surface helpers are callable`() {
    val helpers = Class.forName(SkikoReflection.AwtLinuxDrawingSurfaceHelpersClass)
    assertStaticMethod(helpers, "lockLinuxDrawingSurface", parameterCount = 1)
    assertStaticMethod(helpers, "unlockLinuxDrawingSurface", parameterCount = 1)

    // Skiko generates this synthetic accessor for an internal member; it is the only way to make
    // the window's GL context current from outside Skiko.
    assertStaticMethod(
      Class.forName(SkikoReflection.LinuxOpenGlRendererHelpersClass),
      "access\$makeCurrent",
      parameterCount = 2,
    )
  }

  private fun assertField(owner: Class<*>, name: String) {
    val found = runCatching { with(SkikoReflection) { owner.findField(name) } }.getOrNull()
    assertNotNull(found, "${owner.name} no longer declares the field '$name'")
  }

  private fun assertMethod(owner: Class<*>, name: String) {
    val found = runCatching { with(SkikoReflection) { owner.findMethod(name) } }.getOrNull()
    assertNotNull(found, "${owner.name} no longer declares the method '$name'")
  }

  private fun assertLongMethod(owner: Class<*>, name: String) {
    val found = runCatching {
      with(SkikoReflection) { owner.findMethod(name, Long::class.javaPrimitiveType!!) }
    }
      .getOrNull()
    assertNotNull(found, "${owner.name} no longer declares '$name(long)'")
    assertEquals(
      Long::class.javaPrimitiveType,
      found.returnType,
      "${owner.name}.$name(long) no longer returns long",
    )
  }

  private fun assertStaticMethod(owner: Class<*>, name: String, parameterCount: Int) {
    val found =
      owner.methods.firstOrNull {
        it.name == name && it.parameterCount == parameterCount && Modifier.isStatic(it.modifiers)
      }
    assertNotNull(
      found,
      "${owner.name} no longer declares a static '$name' taking $parameterCount argument(s)",
    )
  }

  @Test
  fun `findRenderLock returns the lock only for the expected renderer`() {
    val lock = Any()
    val matchingLayer =
      FakeSkiaLayer(
        FakeFrameDriverManager(FakeFrameDriver(FakeFrameProducer(ExpectedRenderer(lock)))),
      )
    assertSame(
      lock,
      SkikoReflection.findRenderLock(matchingLayer, ExpectedRenderer::class.java.name),
    )

    val mismatchedLayer =
      FakeSkiaLayer(FakeFrameDriverManager(FakeFrameDriver(FakeFrameProducer(OtherRenderer()))))
    assertNull(SkikoReflection.findRenderLock(mismatchedLayer, ExpectedRenderer::class.java.name))

    val missingLockLayer =
      FakeSkiaLayer(
        FakeFrameDriverManager(FakeFrameDriver(FakeFrameProducer(ExpectedRenderer(null)))),
      )
    assertFailsWith<MapHostException> {
      SkikoReflection.findRenderLock(missingLockLayer, ExpectedRenderer::class.java.name)
    }
  }

  class StaticTarget {
    companion object {
      var called = false

      @JvmStatic
      fun record() {
        called = true
      }
    }
  }

  open class FieldTarget {
    private var context = "initial"

    fun replaceContext(value: String) {
      context = value
    }
  }

  class InheritedTarget : FieldTarget()

  private class FakeSkiaLayer(private val frameDriverManager: Any?)

  private class FakeFrameDriverManager(private val current: Any?)

  private class FakeFrameDriver(private val producer: Any?)

  private class FakeFrameProducer(private val renderer: Any?)

  private class ExpectedRenderer(private val drawLock: Any?)

  private class OtherRenderer

  // The chain of fields Skiko keeps between a layer and its renderer.
  class FakeLayer(val frameDriverManager: Any)

  class FakeDriverManager(val current: Any)

  class FakeDriver(val producer: Any)

  class FakeProducer(val renderer: Any)
}
