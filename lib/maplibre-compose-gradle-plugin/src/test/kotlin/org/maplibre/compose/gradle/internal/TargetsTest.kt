package org.maplibre.compose.gradle.internal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.maplibre.compose.gradle.AndroidAbi
import org.maplibre.compose.gradle.DesktopTarget

class TargetsTest {
  @Test
  fun desktop_target_names_libraries_as_each_operating_system_does() {
    assertEquals("libexample.dylib", DesktopTarget.MacosArm64.libraryFileName("example"))
    assertEquals("libexample.so", DesktopTarget.LinuxX64.libraryFileName("example"))
    assertEquals("example.dll", DesktopTarget.WindowsArm64.libraryFileName("example"))
  }

  @Test
  fun current_desktop_target_follows_the_jvm_system_properties() {
    assertEquals(DesktopTarget.MacosArm64, DesktopTarget.current("Mac OS X", "aarch64"))
    assertEquals(DesktopTarget.LinuxX64, DesktopTarget.current("Linux", "amd64"))
    assertEquals(DesktopTarget.WindowsX64, DesktopTarget.current("Windows 11", "amd64"))
    assertFailsWith<IllegalStateException> { DesktopTarget.current("Mac OS X", "x86_64") }
  }

  @Test
  fun android_abi_names_the_cargo_linker_variable_of_its_rust_target() {
    assertEquals("CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER", AndroidAbi.ArmV7.linkerVariable)
    assertEquals("arm64-v8a", AndroidAbi.Arm64.id)
    assertEquals("armeabi-v7a", AndroidAbi.ArmV7.id)
    assertEquals("x86_64", AndroidAbi.X64.id)
    assertEquals("x86", AndroidAbi.X86.id)
  }

  @Test
  fun cargo_profile_helpers_handle_built_in_and_custom_profiles() {
    assertEquals("release", cargoProfileDirectory("release"))
    assertEquals("debug", cargoProfileDirectory("dev"))
    assertEquals("debug", cargoProfileDirectory("test"))
    assertEquals("dev-opt", cargoProfileDirectory("dev-opt"))

    assertEquals("CARGO_PROFILE_RELEASE_PANIC", cargoProfilePanicVariable("release"))
    assertEquals("CARGO_PROFILE_DEV_OPT_PANIC", cargoProfilePanicVariable("dev-opt"))
  }
}
