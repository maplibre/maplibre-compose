import org.jetbrains.kotlin.gradle.ExperimentalJsTestDsl
import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl

plugins {
  id("module-conventions")
  id("android-library-conventions")
  id(libs.plugins.kotlin.multiplatform.get().pluginId)
  id(libs.plugins.android.library.get().pluginId)
  id(libs.plugins.kotlin.serialization.get().pluginId)
}

val benchmarkBuildInfo =
  tasks.register<GenerateBenchmarkBuildInfo>("generateBenchmarkBuildInfo") {
    repository.set(rootProject.layout.projectDirectory)
    dependencyVersions.putAll(
      mapOf(
        "classic_android" to libs.versions.maplibre.android.get(),
        "classic_ios" to libs.versions.maplibre.ios.get(),
        "native_ffi" to libs.versions.maplibre.nativeFfi.get(),
        // The runtime the classic Android APK packages; the Compose app picks one at launch.
        "classic_android_backend" to
          providers.gradleProperty("maplibre.android.backend").getOrElse("opengl"),
      ),
    )
    fixtureSources.from(
      rootProject.layout.projectDirectory.file("benchmarks/fixtures/manifest.json"),
      rootProject.layout.projectDirectory.file("benchmarks/prepare_fixtures.py"),
    )
    outputDirectory.set(layout.buildDirectory.dir("generated/benchmarkBuildInfo"))
  }

kotlin {
  jvmToolchain(libs.versions.java.toolchain.get().toInt())
  android { namespace = "org.maplibre.compose.benchmark" }
  jvm { compilerOptions { jvmTarget = project.getDesktopJvmTarget() } }
  iosArm64()
  iosSimulatorArm64()
  macosArm64()
  js {
    useEsModules()
    browser {
      @OptIn(ExperimentalJsTestDsl::class)
      test {
        chromium()
        firefox()
        // Playwright's Windows WebKit lacks OffscreenCanvas, and no user runs Safari on Windows.
        if (!System.getProperty("os.name").startsWith("Windows")) webkit()
      }
    }
  }
  @OptIn(ExperimentalWasmDsl::class)
  wasmJs {
    binaries.executable()
    browser {
      testTask {
        useKarma {
          useChromeHeadlessNoSandbox()
          useConfigDirectory(rootProject.file("ci/karma"))
        }
      }
    }
  }
  sourceSets {
    commonMain { kotlin.srcDir(benchmarkBuildInfo.flatMap { it.outputDirectory }) }
    webTest.dependencies { npm("mocha", libs.versions.mocha.get()) }
    wasmJsTest { resources.srcDir(rootProject.file("ci/wasm-test-resources")) }
    androidDeviceTest.dependencies { implementation(libs.androidx.test.runner) }
    commonMain.dependencies {
      api(libs.kotlinx.coroutines.core)
      implementation(libs.kotlinx.serialization.json)
    }
    commonTest.dependencies {
      implementation(kotlin("test"))
      implementation(libs.kotlinx.coroutines.test)
    }
  }
}

configureBrowserTestBundle()
