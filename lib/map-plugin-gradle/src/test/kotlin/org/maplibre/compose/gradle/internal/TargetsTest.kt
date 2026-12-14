package org.maplibre.compose.gradle.internal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class TargetsTest {
  @Test
  fun desktop_platform_names_libraries_as_each_operating_system_does() {
    assertEquals("libexample.dylib", DesktopPlatform.MacosArm64.libraryFileName("example"))
    assertEquals("libexample.so", DesktopPlatform.LinuxX64.libraryFileName("example"))
    assertEquals("example.dll", DesktopPlatform.WindowsArm64.libraryFileName("example"))
  }

  @Test
  fun current_desktop_platform_follows_the_jvm_system_properties() {
    assertEquals(DesktopPlatform.MacosArm64, DesktopPlatform.current("Mac OS X", "aarch64"))
    assertEquals(DesktopPlatform.LinuxX64, DesktopPlatform.current("Linux", "amd64"))
    assertEquals(DesktopPlatform.WindowsX64, DesktopPlatform.current("Windows 11", "amd64"))
    assertFailsWith<IllegalStateException> { DesktopPlatform.current("Mac OS X", "x86_64") }
  }

  @Test
  fun android_abi_names_the_cargo_linker_variable_of_its_rust_target() {
    assertEquals(
      "CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER",
      AndroidAbi.of("armeabi-v7a").linkerVariable,
    )
    assertFailsWith<IllegalStateException> { AndroidAbi.of("mips") }
  }
}
