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
}

mavenPublishing {
  pom {
    name = "MapLibre Compose Location"
    description =
      "Multiplatform location and heading providers, Compose location state, and the location puck layer with its bundled MapLibre Native plugin."
    url = "https://github.com/maplibre/maplibre-compose"
  }
}

val pluginManifest = layout.projectDirectory.file("plugin/Cargo.toml")
val pluginLock = layout.projectDirectory.file("plugin/Cargo.lock")
val pluginToolchain = rootProject.layout.projectDirectory.file("rust-toolchain.toml")
val pluginSourceDir = layout.projectDirectory.dir("plugin/src")
val pluginCargoTargetDir = layout.buildDirectory.dir("rust-plugin")
val pluginRustupToolchain = providers.environmentVariable("RUSTUP_TOOLCHAIN")
val requireAllDesktopTargetsProvider =
  providers
    .gradleProperty("maplibre.locationPuck.requireAllDesktopTargets")
    .map(String::toBoolean)
    .orElse(false)
val desktopPrebuiltDirProvider =
  providers
    .gradleProperty("maplibre.locationPuck.desktopPrebuiltDir")
    .orElse(providers.environmentVariable("MAPLIBRE_LOCATION_PUCK_DESKTOP_PREBUILT_DIR"))
    .map { layout.projectDirectory.dir(it) }
val configuredDesktopTargetsProvider =
  providers
    .gradleProperty("maplibre.locationPuck.desktopTargets")
    .map { value -> value.split(",").map(String::trim).filter(String::isNotEmpty) }
    .orElse(listOf(DesktopHostPlatform.current().artifactSuffix))

val buildLocationPuckPluginJvm =
  tasks.register<BuildLocationPuckJvmTask>("buildLocationPuckPluginJvm") {
    manifestFile.set(pluginManifest)
    lockFile.set(pluginLock)
    toolchainFile.set(pluginToolchain)
    sourceDir.set(pluginSourceDir)
    cargoTargetDir.set(pluginCargoTargetDir)
    rustupToolchain.set(pluginRustupToolchain)
    desktopTargets.set(configuredDesktopTargetsProvider)
    prebuiltDir.set(desktopPrebuiltDirProvider)
    requireAllDesktopTargets.set(requireAllDesktopTargetsProvider)
    outputDirectory.set(layout.buildDirectory.dir("generated/locationPuckJvmResources"))
  }

val buildLocationPuckPluginAndroid =
  tasks.register<BuildLocationPuckAndroidTask>("buildLocationPuckPluginAndroid") {
    manifestFile.set(pluginManifest)
    lockFile.set(pluginLock)
    toolchainFile.set(pluginToolchain)
    sourceDir.set(pluginSourceDir)
    cargoTargetDir.set(pluginCargoTargetDir)
    rustupToolchain.set(pluginRustupToolchain)
    rootProjectDir.set(rootProject.layout.projectDirectory)
    minSdk.set(libs.versions.android.minSdk.get().toInt())
    ndkVersion.set(libs.versions.android.ndk)
    androidAbis.set(
      providers
        .gradleProperty("maplibre.locationPuck.androidAbis")
        .map { value -> value.split(",").map(String::trim).filter(String::isNotEmpty) }
        .orElse(listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")),
    )
    outputDirectory.set(layout.buildDirectory.dir("generated/locationPuckAndroidJniLibs"))
  }

val generateLocationPuckWasmKotlin =
  tasks.register<GenerateLocationPuckWasmKotlinTask>("generateLocationPuckWasmKotlin") {
    manifestFile.set(pluginManifest)
    lockFile.set(pluginLock)
    toolchainFile.set(pluginToolchain)
    sourceDir.set(pluginSourceDir)
    cargoTargetDir.set(pluginCargoTargetDir)
    rustupToolchain.set(pluginRustupToolchain)
    outputDirectory.set(layout.buildDirectory.dir("generated/locationPuckWasm/webMain/kotlin"))
  }

fun registerAppleLocationPuckTask(
  name: String,
  rustTarget: String,
  appleSdk: String,
  applePlatform: String,
  appleMinVersion: String,
) =
  tasks.register<BuildLocationPuckAppleTask>(name) {
    manifestFile.set(pluginManifest)
    lockFile.set(pluginLock)
    toolchainFile.set(pluginToolchain)
    sourceDir.set(pluginSourceDir)
    cargoTargetDir.set(pluginCargoTargetDir)
    rustupToolchain.set(pluginRustupToolchain)
    this.rustTarget.set(rustTarget)
    this.appleSdk.set(appleSdk)
    this.applePlatform.set(applePlatform)
    this.appleMinVersion.set(appleMinVersion)
    outputDirectory.set(layout.buildDirectory.dir("generated/locationPuckApple/$rustTarget"))
  }

val buildLocationPuckPluginMacosArm64 =
  registerAppleLocationPuckTask(
    name = "buildLocationPuckPluginMacosArm64",
    rustTarget = "aarch64-apple-darwin",
    appleSdk = "macosx",
    applePlatform = "macos",
    appleMinVersion = "12.0",
  )

val buildLocationPuckPluginIosArm64 =
  registerAppleLocationPuckTask(
    name = "buildLocationPuckPluginIosArm64",
    rustTarget = "aarch64-apple-ios",
    appleSdk = "iphoneos",
    applePlatform = "ios",
    appleMinVersion = "15.0",
  )

val buildLocationPuckPluginIosSimulatorArm64 =
  registerAppleLocationPuckTask(
    name = "buildLocationPuckPluginIosSimulatorArm64",
    rustTarget = "aarch64-apple-ios-sim",
    appleSdk = "iphonesimulator",
    applePlatform = "ios-simulator",
    appleMinVersion = "15.0",
  )

kotlin {
  android { namespace = "org.maplibre.compose.location" }

  fun org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget.configureLocationPuckCinterop(
    buildTask: org.gradle.api.tasks.TaskProvider<BuildLocationPuckAppleTask>,
  ) {
    compilations.getByName("main").cinterops.create("locationPuckPlugin") {
      definitionFile.set(file("src/nativeInterop/cinterop/locationPuckPlugin.def"))
      includeDirs(file("src/nativeInterop/cinterop/headers"))
      extraOpts("-libraryPath", buildTask.get().outputDirectory.get().asFile.absolutePath)
      tasks.named(interopProcessingTaskName) { dependsOn(buildTask) }
    }
  }

  iosArm64 { configureLocationPuckCinterop(buildLocationPuckPluginIosArm64) }
  iosSimulatorArm64 { configureLocationPuckCinterop(buildLocationPuckPluginIosSimulatorArm64) }
  macosArm64 { configureLocationPuckCinterop(buildLocationPuckPluginMacosArm64) }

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

    jvmMain { resources.srcDir(buildLocationPuckPluginJvm) }

    webMain {
      kotlin.srcDir(generateLocationPuckWasmKotlin)
      dependencies {
        implementation(libs.kotlin.wrappers.js)
        implementation(libs.kotlin.wrappers.browser)
      }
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

// Apps can add a location runtime without a version: these constraints give it the library's
// version, and raise one that names an older version. Apps call the runtimes' APIs, so the
// constraints reach the compile classpath too.
dependencies {
  constraints {
    listOf("location-runtime-gms", "location-runtime-hms").forEach {
      add("androidMainApi", "$group:$it:$version")
    }
    DesktopHostPlatform.entries
      .map { it.locationRuntimeArtifactId }
      .distinct()
      .forEach { add("jvmMainApi", "$group:$it:$version") }
  }
}

androidComponents {
  onVariants { variant ->
    variant.sources.jniLibs?.addGeneratedSourceDirectory(
      buildLocationPuckPluginAndroid,
      BuildLocationPuckAndroidTask::outputDirectory,
    )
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

val verifyLocationPuckJvmJar =
  tasks.register<VerifyLocationPuckJvmJarTask>("verifyLocationPuckJvmJar") {
    jarFile.set(tasks.named<org.gradle.jvm.tasks.Jar>("jvmJar").flatMap { it.archiveFile })
    expectedDesktopTargets.set(
      requireAllDesktopTargetsProvider.zip(configuredDesktopTargetsProvider) { requireAll, targets
        ->
        if (requireAll) AllLocationPuckDesktopTargets else targets
      },
    )
  }

tasks
  .matching { it.name.startsWith("publish") && it.name.contains("JvmPublication") }
  .configureEach { dependsOn(verifyLocationPuckJvmJar) }

configureBrowserTestBundle()
