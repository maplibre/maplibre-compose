import kotlin.time.Duration.Companion.minutes
import org.jetbrains.kotlin.gradle.ExperimentalJsTestDsl
import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.maplibre.compose.gradle.DesktopTarget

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
    name = "MapLibre Compose Extra Plugins"
    description =
      "Bundled first-party MapLibre Native plugins from mln-rs: glTF, clip, particles, ngon, debug overlays, image process, starfield, backdrop, projections, and expressions."
    url = "https://github.com/maplibre/maplibre-compose"
  }
}

// Publishing packages the extra plugins for every desktop platform, from libraries that the CI
// matrix built on each of them.
val requireAllDesktopTargets =
  providers
    .gradleProperty("maplibre.extraPlugins.requireAllDesktopTargets")
    .map(String::toBoolean)
    .orElse(false)
val desktopPrebuiltDirectory =
  providers
    .gradleProperty("maplibre.extraPlugins.desktopPrebuiltDir")
    .orElse(providers.environmentVariable("MAPLIBRE_EXTRA_PLUGINS_DESKTOP_PREBUILT_DIR"))
    .map { layout.projectDirectory.dir(it) }

maplibreCompose {
  mapPlugin {
    packageName = "org.maplibre.compose.extraplugins.internal"
    propertyName = "BundledExtraPlugins"
    entrySymbol = "mln_extra_plugins_entry"
    cargo {
      // Mise's sccache shim rejects the tool configuration inside Cargo's Git checkouts.
      environment.put("RUSTC_WRAPPER", "")
    }
    android { ndkVersion = libs.versions.android.ndk }
    desktop {
      prebuiltDirectory = desktopPrebuiltDirectory
      if (requireAllDesktopTargets.get()) {
        targets = DesktopTarget.All
        prebuiltDirectory =
          desktopPrebuiltDirectory.orElse(
            provider<Directory> {
              error(
                "Publishing :lib:maplibre-compose-extra-plugins needs the plugin for every " +
                  "desktop platform. Pass -Pmaplibre.extraPlugins.desktopPrebuiltDir=<dir> with " +
                  "each library at <platform>/<file>.",
              )
            },
          )
      }
    }
    generateLayers {
      packageName = "org.maplibre.compose.extraplugins"
      publicApi = true
      optInAnnotations.add("org.maplibre.compose.ExperimentalMaplibreComposeApi")
      dpProperties.addAll(
        "collision-boxes-width",
        "ngon-radius",
        "ngon-stroke-width",
        "ngon-translate",
        "particle-size",
        "star-size",
        "tile-boundaries-width",
      )
    }
  }
}

kotlin {
  android { namespace = "org.maplibre.compose.extraplugins" }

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
      api(libs.spatialk.geojson)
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
        matchingRegex.set("""org\.maplibre\.compose\.extraplugins\.internal(\..*)?""")
        suppress.set(true)
      }
    }
  }
}

configureBrowserTestBundle()
