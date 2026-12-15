import com.android.build.api.variant.KotlinMultiplatformAndroidComponentsExtension
import kotlin.time.Duration.Companion.minutes
import org.jetbrains.kotlin.gradle.ExperimentalJsTestDsl
import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.targets.js.ir.DefaultIncrementalSyncTask

plugins {
  id("multiplatform-library-conventions")
  id("android-library-conventions")
  id(libs.plugins.kotlin.multiplatform.get().pluginId)
  id(libs.plugins.kotlin.composeCompiler.get().pluginId)
  id(libs.plugins.android.library.get().pluginId)
  id(libs.plugins.compose.get().pluginId)
  id(libs.plugins.mavenPublish.get().pluginId)
}

mavenPublishing {
  pom {
    name = "MapLibre Compose"
    description = "Add interactive vector tile maps to your Compose app"
    url = "https://github.com/maplibre/maplibre-compose"
  }
}

val styleSpec =
  configurations.create("styleSpec") {
    isCanBeConsumed = false
    isCanBeResolved = true
  }

dependencies {
  styleSpec(libs.maplibre.styleSpec) { artifact { extension = "json" } }
}

val generateStyleSpec =
  tasks.register<GenerateStyleSpecTask>("generateStyleSpec") {
    specFiles.from(styleSpec)
    outputDirectory.set(layout.buildDirectory.dir("generated/styleSpec/commonMain/kotlin"))
  }

kotlin {
  android { namespace = "org.maplibre.compose" }

  iosArm64()
  iosSimulatorArm64()
  macosArm64()

  jvm { compilerOptions { jvmTarget = project.getDesktopJvmTarget() } }

  js {
    // MapLibre Native FFI imports its browser runtime as an ES module, which UMD output rejects.
    // Every consumer of this module's js target has to match.
    useEsModules()
    outputModuleName.set("maplibre-compose")
    // Compose UI browser tests need an executable binary so webpack can load the Skiko runtime
    // (CMP-4906).
    binaries.executable()
    browser {
      @OptIn(ExperimentalJsTestDsl::class)
      test {
        // This deadline covers the entire browser suite, not one test.
        timeout.set(5.minutes)
        chromium {
          launchArgs.addAll(
            "--use-gl=angle",
            "--use-angle=swiftshader",
            "--enable-unsafe-swiftshader",
            "--no-sandbox",
          )
        }
        firefox {
          // Firefox needs an Xvfb display for software WebGL on Linux.
          headless.set(!System.getProperty("os.name").startsWith("Linux"))
        }
        // Playwright's Windows WebKit lacks OffscreenCanvas, and no user runs Safari on Windows.
        if (!System.getProperty("os.name").startsWith("Windows")) webkit()
      }
    }
  }

  @OptIn(ExperimentalWasmDsl::class)
  wasmJs {
    outputModuleName.set("maplibre-compose")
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

    val jvmMain = getByName("jvmMain")

    listOf(appleMain, iosMain, iosArm64Main, iosSimulatorArm64Main, macosMain, macosArm64Main)
      .forEach {
        it { languageSettings { optIn("kotlinx.cinterop.ExperimentalForeignApi") } }
      }

    // Tests install loggers, borrow the platform map, and build desktop presentation hosts
    // without each test opting in.
    matching { it.name.endsWith("Test") }
      .configureEach {
        languageSettings {
          optIn("org.maplibre.compose.DelicateMaplibreComposeApi")
          optIn("org.maplibre.compose.ExperimentalMaplibreComposeApi")
        }
      }

    commonMain {
      kotlin.srcDir(generateStyleSpec)
    }

    commonMain.dependencies {
      // Backend-independent MapLibre Native FFI binding; each platform supplies its runtime.
      api(libs.maplibre.nativeFfi)
      api(libs.jetbrains.compose.foundation)
      implementation(libs.jetbrains.compose.components.resources)
      api(libs.lifecycle.runtime.compose)
      api(libs.kotlinx.coroutines.core)
      implementation(libs.kotlinx.atomicfu)
      implementation(libs.regionalPreferences)
      api(libs.kotlinx.io.core)
      api(libs.spatialk.geojson)
      api(libs.spatialk.units)
    }

    // Desktop, iOS, macOS, and the browser. Android implements the same expect APIs in
    // androidMain, because Compose on Android draws through the Android Canvas API instead of Skia.
    create("nonAndroidMain") {
      dependsOn(commonMain.get())
      jvmMain.dependsOn(this)
      appleMain.get().dependsOn(this)
      webMain.get().dependsOn(this)
    }

    // Threaded OS platforms (Android, iOS, macOS, desktop) with filesystem offline storage,
    // OS network monitoring, and native GPU targets. This source set stays free of java.* so a
    // Native actual can sit beside the Java one.
    val nonWebMain =
      create("nonWebMain") {
        dependsOn(commonMain.get())
        appleMain.get().dependsOn(this)
      }

    // Java implementations shared by Android and desktop, including mln-ffi actuals that the Apple
    // platforms provide separately in appleMain.
    create("androidJvmMain") {
      dependsOn(nonWebMain)
      androidMain.get().dependsOn(this)
      jvmMain.dependsOn(this)
    }

    androidMain.dependencies {
      // Android has one runtime, with the Vulkan and OpenGL ES backends, so apps don't add it.
      runtimeOnly(libs.maplibre.nativeFfi.runtime)
    }

    appleMain {
      dependencies {
        // iOS and macOS run the Metal backend, including in the iOS simulator; the runtime klib
        // carries the static MapLibre Native archive and its Apple framework linker opts.
        implementation(libs.maplibre.nativeFfi.runtime)
      }
    }

    jvmMain.apply {
      dependencies {
        implementation(libs.jetbrains.compose.desktop)

        // The Compose host needs direct Vulkan/OpenGL access; the natives come from the runtime
        // artifact the application picks.
        implementation(libs.lwjgl.core)
        implementation(libs.lwjgl.egl)
        implementation(libs.lwjgl.opengl)
        implementation(libs.lwjgl.vulkan)
      }
    }

    webMain.dependencies {
      implementation(libs.kotlin.wrappers.js)
      api(libs.kotlin.wrappers.browser)
      // Compose Multiplatform renders on WebGL2, so the browser library carries the WebGL2 runtime.
      implementation(libs.maplibre.nativeFfi.runtimeWebGl)
    }

    commonTest.dependencies {
      implementation(kotlin("test"))
      implementation(kotlin("test-common"))
      implementation(kotlin("test-annotations-common"))
      implementation(libs.kotlinx.coroutines.test)

      implementation(libs.jetbrains.compose.ui.test)
    }

    // Map, Compose composition/UI, and real-bitmap tests shared by jsTest and every platform that
    // consumes nonWebMain. androidHostTest inherits commonTest but has no Android runtime;
    // even headless Composition/Recomposer tests call Android Trace and Log there.
    val liveMapTest =
      create("liveMapTest") {
        dependsOn(commonTest.get())
        webTest.get().dependsOn(this)
      }

    // Behavioral contracts for the shared non-web engine integration. Every platform that
    // consumes nonWebMain must execute this source set except androidHostTest, which has
    // no MapLibre runtime. The platform test source supplies only runtime, render-host, storage,
    // and Compose-runner adapters.
    val nonWebTest =
      create("nonWebTest") {
        dependsOn(commonTest.get())
        dependsOn(liveMapTest)
      }

    // Java implementations of the shared test adapters. This source set also holds the handful of
    // shared-suite tests that only its runners can host: a test that composes the real map view
    // needs a Compose test runner that hosts a native interop view, which the iOS headless runner
    // cannot (LocalInteropContainer is internal to Compose UI), and one test that exercises JVM
    // thread interruption.
    create("androidJvmTest") {
      dependsOn(nonWebTest)
      getByName("androidDeviceTest").dependsOn(this)
      getByName("jvmTest").dependsOn(this)
    }

    // iOS executes the same shared non-web contract suite; its test source supplies the Native
    // platform adapters instead of the Java ones in androidJvmTest.
    getByName("appleTest").dependsOn(nonWebTest)

    // Each test process renders with one backend; `maplibre.desktop.backend` selects which, and
    // `test:desktop:all` adds a process for each other backend of the platform.
    val jvmTest = getByName("jvmTest")
    jvmTest.dependencies {
      implementation(libs.jetbrains.compose.desktop)
      // Real-runtime tests deliver engine callbacks on Dispatchers.Main, which Swing supplies.
      implementation(libs.kotlinx.coroutines.swing)
    }

    androidHostTest.dependencies { implementation(libs.jetbrains.compose.desktop) }

    androidDeviceTest.dependencies {
      implementation(libs.androidx.activity.compose)
      implementation(libs.jetbrains.compose.ui.testJunit4)
      implementation(libs.androidx.composeUi.testManifest)
      // The shared device-test render driver targets OpenGL.
      implementation(libs.maplibre.nativeFfi.runtime)
    }
  }
}

// The KMP Android library plugin creates ProcessLibraryArtProfileTask and packages the merged
// profile into the AAR, but leaves sources.baselineProfiles empty by default.
extensions.configure<KotlinMultiplatformAndroidComponentsExtension> {
  onVariants {
    it.sources.baselineProfiles?.addStaticSourceDirectory("src/androidMain/baselineProfiles")
  }
}

// Apps can add a desktop runtime without a version: these constraints give it the library's
// version, and raise one that names an older version.
dependencies {
  constraints {
    DesktopHostPlatform.entries.forEach {
      add("jvmMainRuntimeOnly", "$group:${it.runtimeArtifactId}:$version")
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

compose.resources { packageOfResClass = "org.maplibre.compose.generated" }

dokka {
  dokkaSourceSets {
    configureEach {
      // Include style-spec APIs generated into build/generated/styleSpec, while keeping Compose
      // Resources' generated Res class out of the public API reference.
      suppressGeneratedFiles.set(false)
      perPackageOption {
        matchingRegex.set("""org\.maplibre\.compose\.generated(\..*)?""")
        suppress.set(true)
      }
    }
  }
}

// Kotlin/Native spawns simulator tests with `simctl spawn --standalone`, whose bootstrap context
// has no access to the GPU daemon, so MTLCreateSystemDefaultDevice returns nil there. The map
// tests render through Metal, so they run in the regular bootstrap instead.
tasks.withType<org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeSimulatorTest> {
  standalone.set(false)
}

class ShutdownTestClasspathArguments(@get:Classpath val classpath: FileCollection) :
  CommandLineArgumentProvider {
  override fun asArguments() = listOf("-Dorg.maplibre.compose.test.classpath=${classpath.asPath}")
}

tasks.named<Test>("jvmTest") {
  jvmArgumentProviders.add(ShutdownTestClasspathArguments(classpath))
  // The test fixtures render with this backend, as an application would choose it with
  // RenderOptions.renderBackend. Unset, they use the platform default.
  providers.gradleProperty("maplibre.desktop.backend").orNull?.let {
    systemProperty("org.maplibre.compose.test.renderBackend", it)
  }
  if (providers.environmentVariable("CI").orNull == "true") {
    // A hung process never writes its reports. Keep the active test and watchdog stacks in CI logs.
    testLogging { events("started", "failed", "skipped", "standardError") }
  }
}

stageIosSimulatorTestResources()

// The new browser runner bundles JavaScript but does not copy runtime resources.
val browserTestRuntime =
  tasks.named<DefaultIncrementalSyncTask>("jsTestTestDevelopmentExecutableCompileSync")
val browserTestResources =
  browserTestRuntime.flatMap { it.destinationDirectory }.map { it.resolve("composeResources") }

tasks.named("prepareWebpackBundleForKotlinJsTests") {
  val bundleDirectory = layout.buildDirectory.dir("kotlinJsTest/dist")
  doLast {
    val bundle = bundleDirectory.get().asFile
    val html = bundle.resolve("test.html")
    html.writeText(
      html
        .readText()
        .replace(
          "// KOTLIN_TEST_BROWSER_CONFIG",
          "config.mochaSetupOptions.timeout = 60000;",
        ),
    )
    browserTestResources.get().copyRecursively(bundle.resolve("composeResources"), overwrite = true)
  }
}

configureBrowserTestBundle()

dokka {
  dokkaSourceSets {
    // AGP's KMP Android target has no shared metadata compilation with jvmMain, so Dokka gets no
    // compile classpath for androidJvmMain on its own.
    named("androidJvmMain") { classpath.from(named("jvmMain").map { it.classpath }) }
  }
}
