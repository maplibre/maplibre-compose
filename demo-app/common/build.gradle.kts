import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl

plugins {
  id("module-conventions")
  id("android-library-conventions")
  id(libs.plugins.kotlin.multiplatform.get().pluginId)
  id(libs.plugins.android.library.get().pluginId)
  id(libs.plugins.kotlin.composeCompiler.get().pluginId)
  id(libs.plugins.kotlin.serialization.get().pluginId)
  id(libs.plugins.compose.get().pluginId)
  id("org.maplibre.compose")
}

maplibreCompose {
  mapPlugin {
    packageName = "org.maplibre.compose.demoapp.plugin"
    // Mise's sccache shim rejects the tool configuration inside Cargo's Git checkouts.
    cargoEnvironment.put("RUSTC_WRAPPER", "")
    android { ndkVersion = libs.versions.android.ndk }
    layers {
      generate = true
      dpProperties.addAll("ngon-radius", "ngon-stroke-width", "ngon-translate")
    }
  }
}

kotlin {
  jvmToolchain(libs.versions.java.toolchain.get().toInt())

  // Distinct from the app module's namespace, which AGP requires to be unique across modules.
  android { namespace = "org.maplibre.compose.demoapp.common" }

  listOf(iosArm64(), iosSimulatorArm64()).forEach {
    it.binaries.framework {
      baseName = "DemoApp"
      isStatic = true
    }
  }

  macosArm64()

  jvm { compilerOptions { jvmTarget = project.getDesktopJvmTarget() } }

  js {
    // MapLibre Native FFI imports its browser runtime as an ES module.
    useEsModules()
    browser { commonWebpackConfig { outputFileName = "app.js" } }
    binaries.executable()
  }

  @OptIn(ExperimentalWasmDsl::class)
  wasmJs {
    browser { commonWebpackConfig { outputFileName = "app.js" } }
    binaries.executable()
  }

  applyDefaultHierarchyTemplate()

  compilerOptions {
    freeCompilerArgs.addAll("-Xexpect-actual-classes", "-Xconsistent-data-class-copy-visibility")
  }

  sourceSets {
    listOf(webMain, jsMain, wasmJsMain, jsTest, wasmJsTest).forEach {
      it { languageSettings { optIn("kotlin.js.ExperimentalWasmJsInterop") } }
    }

    all { languageSettings { optIn("androidx.compose.material3.ExperimentalMaterial3Api") } }

    // Threaded OS platforms (Android, iOS, macOS, desktop) with filesystem offline storage.
    val nonWebMain = create("nonWebMain") { dependsOn(commonMain.get()) }
    val androidJvmMain = create("androidJvmMain") { dependsOn(nonWebMain) }
    val nonAndroidMain = create("nonAndroidMain") { dependsOn(commonMain.get()) }

    androidMain { dependsOn(androidJvmMain) }

    jvmMain {
      dependsOn(androidJvmMain)
      dependsOn(nonAndroidMain)
    }

    appleMain {
      dependsOn(nonWebMain)
      dependsOn(nonAndroidMain)
    }

    webMain { dependsOn(nonAndroidMain) }

    commonMain.dependencies {
      api(project(":benchmarks:core"))
      // The platform modules compose against these, so they are api rather than implementation.
      api(libs.jetbrains.compose.foundation)
      api(libs.jetbrains.compose.runtime)
      api(libs.jetbrains.compose.ui)

      implementation(libs.jetbrains.compose.components.resources)
      implementation(libs.jetbrains.compose.material3)
      implementation(libs.jetbrains.compose.material3.adaptive)
      implementation(libs.materialKolor)
      implementation(libs.androidx.navigation.compose)
      implementation(libs.kotlinx.serialization.json)
      implementation(libs.kermit)
      implementation(libs.ktor.client.core)
      implementation(libs.mobilityData.gtfsSchedule)
      implementation(libs.spatialk.geojson)
      implementation(libs.spatialk.turf)

      api(project(":lib:maplibre-compose"))
      api(project(":lib:location"))
      implementation(project(":lib:maplibre-compose-material3"))
    }

    androidMain {
      dependencies {
        implementation(libs.jetbrains.compose.ui.tooling)
        implementation(libs.androidx.activity.compose)
        implementation(libs.kotlinx.coroutines.android)
        implementation(libs.ktor.client.okhttp)
        implementation(project(":lib:location-runtime-gms"))
        implementation(project(":lib:location-runtime-hms"))
      }
    }

    jvmMain.dependencies {
      implementation(libs.jetbrains.compose.desktop)
      implementation(libs.kotlinx.coroutines.swing)
      implementation(libs.ktor.client.okhttp)
    }

    appleMain.dependencies { implementation(libs.ktor.client.darwin) }

    jsMain.dependencies { implementation(libs.jetbrains.compose.html.core) }

    webMain.dependencies {
      implementation(libs.kotlin.wrappers.browser)
      implementation(libs.kotlin.wrappers.js)
      implementation(libs.ktor.client.js)
      npm("fflate", libs.versions.fflate.get())
      // IANA zone rules for kotlinx-datetime TimeZone.of on Kotlin/JS.
      npm("@js-joda/timezone", libs.versions.jsJodaTimezone.get())
    }
  }
}

val benchmarkResources =
  tasks.register<Sync>("benchmarkResources") {
    from("src/commonMain/composeResources")
    from(rootProject.layout.projectDirectory.dir("benchmarks/build/fixtures")) { into("files") }
    into(layout.buildDirectory.dir("generated/combinedComposeResources"))
  }

compose.resources {
  packageOfResClass = "org.maplibre.compose.demoapp.generated"
  customDirectory(
    sourceSetName = "commonMain",
    directoryProvider = layout.dir(benchmarkResources.map { it.destinationDir }),
  )
}

if (providers.gradleProperty("composeCompilerReports").orNull == "true") {
  composeCompiler { reportsDestination = layout.buildDirectory.dir("compose/reports") }
}

tasks.register<Tar>("archiveBrowserDemo") {
  dependsOn("jsBrowserDistribution")
  from(layout.buildDirectory.dir("dist/js/productionExecutable"))
  compression = Compression.GZIP
  archiveFileName.set("MapLibreCompose-browser.tar.gz")
  destinationDirectory.set(layout.buildDirectory.dir("packages"))
}
