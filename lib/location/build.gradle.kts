import kotlin.time.Duration.Companion.minutes
import org.jetbrains.kotlin.gradle.ExperimentalJsTestDsl
import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl

plugins {
  id("multiplatform-library-conventions")
  id("android-library-conventions")
  id(libs.plugins.kotlin.multiplatform.get().pluginId)
  id(libs.plugins.kotlin.composeCompiler.get().pluginId)
  id(libs.plugins.android.library.get().pluginId)
  id(libs.plugins.compose.get().pluginId)
  id(libs.plugins.mavenPublish.get().pluginId)
  id("org.maplibre.compose")
}

mavenPublishing {
  pom {
    name = "MapLibre Compose Location"
    description =
      "Multiplatform location and heading providers, Compose location state, and the location puck layer with its bundled MapLibre Native plugin."
    url = "https://github.com/maplibre/maplibre-compose"
  }
}

// Publishing packages the puck plugin for every desktop platform, from libraries that the CI
// matrix built on each of them.
val requireAllDesktopTargets =
  providers
    .gradleProperty("maplibre.locationPuck.requireAllDesktopTargets")
    .map(String::toBoolean)
    .orElse(false)
val desktopPrebuiltDirectory =
  providers
    .gradleProperty("maplibre.locationPuck.desktopPrebuiltDir")
    .orElse(providers.environmentVariable("MAPLIBRE_LOCATION_PUCK_DESKTOP_PREBUILT_DIR"))
    .map { layout.projectDirectory.dir(it) }

maplibreCompose {
  mapPlugin {
    packageName = "org.maplibre.compose.location.internal"
    propertyName = "BundledLocationPuckPlugin"
    entrySymbol = "mln_location_puck_entry"
    // Mise's sccache shim rejects the tool configuration inside Cargo's Git checkouts.
    cargoEnvironment.put("RUSTC_WRAPPER", "")
    android { ndkVersion = libs.versions.android.ndk }
    desktop {
      prebuiltDirectory = desktopPrebuiltDirectory
      if (requireAllDesktopTargets.get()) {
        targets = DesktopHostPlatform.entries.map { it.artifactSuffix }
        prebuiltDirectory =
          desktopPrebuiltDirectory.orElse(
            provider<Directory> {
              error(
                "Publishing :lib:location needs the puck plugin for every desktop platform. " +
                  "Pass -Pmaplibre.locationPuck.desktopPrebuiltDir=<dir> with each library at " +
                  "<platform>/<file>.",
              )
            },
          )
      }
    }
  }
}

kotlin {
  android { namespace = "org.maplibre.compose.location" }

  iosArm64()
  iosSimulatorArm64()
  macosArm64()

  jvm { compilerOptions { jvmTarget = project.getDesktopJvmTarget() } }

  js {
    useEsModules()
    binaries.executable()
    browser {
      @OptIn(ExperimentalJsTestDsl::class)
      test {
        timeout.set(5.minutes)
        chromium {
          launchArgs.addAll(
            "--use-gl=angle",
            "--use-angle=swiftshader",
            "--enable-unsafe-swiftshader",
            "--no-sandbox",
          )
        }
        firefox { headless.set(!System.getProperty("os.name").startsWith("Linux")) }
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

  applyDefaultHierarchyTemplate()

  sourceSets {
    listOf(webMain, jsMain, wasmJsMain, jsTest, wasmJsTest).forEach {
      it { languageSettings { optIn("kotlin.js.ExperimentalWasmJsInterop") } }
    }

    webTest.dependencies { npm("mocha", libs.versions.mocha.get()) }
    wasmJsTest { resources.srcDir(rootProject.file("ci/wasm-test-resources")) }

    listOf(appleMain, iosMain, iosArm64Main, iosSimulatorArm64Main, macosMain, macosArm64Main)
      .forEach {
        it { languageSettings { optIn("kotlinx.cinterop.ExperimentalForeignApi") } }
      }

    matching { it.name.endsWith("Test") }
      .configureEach {
        languageSettings {
          optIn("org.maplibre.compose.DelicateMaplibreComposeApi")
          optIn("org.maplibre.compose.ExperimentalMaplibreComposeApi")
        }
      }

    commonMain.dependencies {
      api(project(":lib:maplibre-compose"))
      api(libs.kotlinx.coroutines.core)
      api(libs.spatialk.geojson)
      api(libs.spatialk.units)
    }

    androidMain.dependencies {
      implementation(libs.androidx.activity)
      implementation(libs.lifecycle.runtime)
    }

    webMain.dependencies {
      implementation(libs.kotlin.wrappers.js)
      implementation(libs.kotlin.wrappers.browser)
    }

    commonTest.dependencies {
      implementation(kotlin("test"))
      implementation(kotlin("test-common"))
      implementation(kotlin("test-annotations-common"))
      implementation(libs.kotlinx.coroutines.test)
      implementation(libs.jetbrains.compose.ui.test)
    }

    // Live map tests shared by desktop, Apple, browser, and Android device tests (excluded from
    // androidHostTest, which has no MapLibre runtime).
    val liveMapTest =
      create("liveMapTest") {
        dependsOn(commonTest.get())
        webTest.get().dependsOn(this)
      }

    val nonWebLiveMapTest =
      create("nonWebLiveMapTest") {
        dependsOn(liveMapTest)
        appleTest.get().dependsOn(this)
        jvmTest.get().dependsOn(this)
        androidDeviceTest.get().dependsOn(this)
      }

    jvmMain.dependencies {
      // The Linux provider reaches the XDG Location portal over D-Bus.
      implementation(libs.dbus.java.core)
      implementation(libs.dbus.java.transport.native.unixsocket)
      // The macOS provider calls Core Location through LWJGL's Objective-C bindings.
      implementation(libs.lwjgl.core)
    }

    jvmTest.dependencies {
      implementation(libs.jetbrains.compose.desktop)
      implementation(libs.kotlinx.coroutines.swing)
    }

    androidHostTest.dependencies {
      implementation(libs.robolectric)
      implementation(libs.jetbrains.compose.desktop)
    }

    // The device test APK must package the instrumentation runner and MapLibre runtime.
    androidDeviceTest.dependencies {
      implementation(libs.androidx.test.runner)
      implementation(libs.androidx.activity.compose)
      implementation(libs.jetbrains.compose.ui.testJunit4)
      implementation(libs.androidx.composeUi.testManifest)
      implementation(libs.maplibre.nativeFfi.runtime)
    }
  }
}

// Apps can add a location runtime without a version: these constraints give it the library's
// version, and raise one that names an older version. Apps call the runtimes' APIs, so the
// constraints reach the compile classpath too.
dependencies {
  constraints {
    listOf("location-runtime-gms", "location-runtime-hms").forEach {
      add("androidMainApi", "$group:$it:$version")
    }
  }
}

configurations.named("jvmTestRuntimeOnly") {
  dependencies.addLater(
    providers.provider {
      project.dependencies.project(
        mapOf("path" to ":lib:${DesktopHostPlatform.current().runtimeArtifactId}"),
      )
    },
  )
}

tasks.withType<org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeSimulatorTest> {
  standalone.set(false)
}

dokka {
  dokkaSourceSets {
    configureEach {
      perPackageOption {
        matchingRegex.set("""org\.maplibre\.compose\.location\.internal(\..*)?""")
        suppress.set(true)
      }
    }
  }
}

configureBrowserTestBundle()
