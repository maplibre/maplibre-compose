package org.maplibre.compose.gradle.internal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SourcesTest {
  private val spec =
    PluginSourceSpec(
      packageName = "com.example.map",
      propertyName = "ExampleLayersPlugin",
      libraryName = "example_layers",
      entrySymbol = "example_entry",
    )

  @Test
  fun multiplatform_module_declares_expect_once_and_actual_for_each_platform() {
    val common = pluginSource(spec, SourceKind.Common, actual = false)
    assertTrue("internal expect val ExampleLayersPlugin: MapPlugin" in common, common)

    val android = pluginSource(spec, SourceKind.Android, actual = true)
    assertTrue("internal actual val ExampleLayersPlugin: MapPlugin" in android, android)
    assertTrue("libraryName = \"example_layers\"" in android, android)
    assertTrue("entrySymbol = \"example_entry\"" in android, android)
  }

  @Test
  fun single_platform_module_declares_the_property_without_expect() {
    val jvm = pluginSource(spec, SourceKind.Jvm, actual = false)
    assertTrue("internal val ExampleLayersPlugin: MapPlugin" in jvm, jvm)
    assertFalse("actual" in jvm, jvm)
    assertTrue("resourceDirectory = \"com/example/map/native\"" in jvm, jvm)
  }

  @Test
  fun apple_source_reads_the_entry_address_from_the_generated_bindings() {
    val apple = pluginSource(spec, SourceKind.Apple, actual = true)
    assertTrue("com.example.map.cinterop.example_entry_address()" in apple, apple)
    assertTrue("const void *example_entry_address(void)" in entryHeader(spec))
    assertEquals(
      "package = com.example.map.cinterop\n" +
        "headers = example_layers_entry.h\n" +
        "staticLibraries = libexample_layers.a\n",
      cinteropDefinition(spec),
    )
  }

  @Test
  fun web_source_declares_the_module_bytes_before_the_property_that_reads_them() {
    val base64 = "A".repeat(70_000)
    val web = pluginSource(spec, SourceKind.Web, actual = true, wasmBase64 = base64)
    val bytes = web.indexOf("private val ExampleLayersPluginWasmBase64")
    val property = web.indexOf("internal actual val ExampleLayersPlugin")
    assertTrue(bytes in 0..<property, "The bytes must initialize first")
    // Split so that no string literal exceeds a class file's constant size.
    assertEquals(3, Regex("""append\("A+"\)""").findAll(web).count())
    assertTrue("buildString(70000)" in web)
  }
}
